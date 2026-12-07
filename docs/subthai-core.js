/*
 * SubThai core — logic ที่ไม่ผูกกับ UI ใช้ร่วมกันระหว่าง extension และเว็บแอป
 * (UI แค่เรียก API ด้านล่างนี้ ไม่ต้องรู้เรื่อง provider/คีย์/VAD)
 *
 *   AiChain      สลับ Gemini -> Groq -> OpenRouter ตามลำดับคีย์ พร้อม cooldown เมื่อโควต้าหมด
 *   Translator   แปลทีละประโยค (มี context + cache) และแปลเป็นชุด (batch) พร้อมตรวจจำนวนบรรทัด
 *   Segmenter    ตัดเสียงตามช่วงพูด (VAD แบบพลังงาน) แทนการตัดทุก 8 วินาที
 *   filterTranscript  กรองข้อความหลอนของ Whisper
 *   parse/toSrt/toVtt/parseLrc  อ่าน-เขียนไฟล์ซับ
 */
(function (root, factory) {
  if (typeof module === 'object' && module.exports) module.exports = factory();
  else root.SubThaiCore = factory();
})(typeof self !== 'undefined' ? self : this, function () {
  'use strict';

  const MODELS = {
    gem: 'gemini-3.5-flash-lite', // 2.5 Flash ถูกเลิกใช้ (ธ.ค. 2026) ตัวนี้คือตัวแทนอย่างเป็นทางการ
    groq: 'llama-3.3-70b-versatile',
    or: 'meta-llama/llama-3.3-70b-instruct:free',
    whisper: 'whisper-large-v3-turbo',
    typhoon: 'typhoon-v2.5-30b-a3b-instruct', // โมเดลภาษาไทยของ SCB 10X (ฟรี)
    deepseek: 'deepseek-flash',               // เสียเงิน ถูกมาก ใช้เป็นตัวสุดท้าย
    cf: '@cf/openai/whisper-large-v3-turbo',  // Cloudflare Workers AI (ถอดเสียง)
  };
  const URLS = {
    gem: 'https://generativelanguage.googleapis.com/v1beta/models/' + MODELS.gem + ':generateContent',
    groq: 'https://api.groq.com/openai/v1/chat/completions',
    or: 'https://openrouter.ai/api/v1/chat/completions',
    stt: 'https://api.groq.com/openai/v1/audio/transcriptions',
    typhoon: 'https://api.opentyphoon.ai/v1/chat/completions',
    deepseek: 'https://api.deepseek.com/chat/completions',
    cfRun: (account, model) => 'https://api.cloudflare.com/client/v4/accounts/' + account + '/ai/run/' + model,
  };
  // ลำดับการใช้เมื่อมีหลายค่าย: ฟรีก่อน เสียเงินทีหลัง (คีย์ค่ายเดียวกันใช้ตามลำดับที่ใส่)
  const CHAT_ORDER = ['typhoon', 'gem', 'groq', 'or', 'deepseek'];
  const STT_ORDER = ['groq', 'cf'];
  // สูตร = กำหนดว่าตัวไหนฟังเสียง (stt) ตัวไหนแปล (chat) ตัวที่เลือกใช้ก่อน ที่เหลือเรียงตามค่าเริ่มต้นเป็นตัวสำรอง
  const RECIPES = {
    auto:     { label: 'อัตโนมัติ (ฟรีก่อน เสียเงินทีหลัง)', stt: null, chat: null },
    free:     { label: 'ฟรีทั้งสาย: Groq ฟัง + Typhoon แปล', stt: 'groq', chat: 'typhoon' },
    groq:     { label: 'Groq ทั้งสาย', stt: 'groq', chat: 'groq' },
    gem:      { label: 'Groq ฟัง + Gemini แปล', stt: 'groq', chat: 'gem' },
    deepseek: { label: 'Groq ฟัง + DeepSeek แปล', stt: 'groq', chat: 'deepseek' },
    cf:       { label: 'Cloudflare ฟัง + Typhoon แปล', stt: 'cf', chat: 'typhoon' },
  };
  function recipeOrder(recipe, kind) {
    const base = kind === 'stt' ? STT_ORDER : CHAT_ORDER;
    const r = RECIPES[recipe] || RECIPES.auto;
    const first = r[kind];
    return first ? [first].concat(base.filter(p => p !== first)) : base.slice();
  }
  const LABELS = { groq: 'Groq', gem: 'Gemini', or: 'OpenRouter', typhoon: 'Typhoon', deepseek: 'DeepSeek', cf: 'Cloudflare', unknown: '?' };

  // ---------------------------------------------------------------- keys
  // รูปแบบคีย์:
  //   gsk_...  = Groq   AIza... = Gemini   sk-or-... = OpenRouter   (รู้ค่ายจากหน้าคีย์เอง)
  //   typhoon:คีย์   deepseek:คีย์   cf:ACCOUNTID:TOKEN   (3 ค่ายนี้ต้องใส่ชื่อนำหน้า เพราะหน้าคีย์ไม่เฉพาะ)
  function parseKey(key) {
    const k = String(key || '').trim();
    let m = /^(typhoon|deepseek):(\S+)$/i.exec(k);
    if (m) return { provider: m[1].toLowerCase(), secret: m[2] };
    m = /^cf:([0-9a-f]{32}):(\S+)$/i.exec(k);
    if (m) return { provider: 'cf', secret: m[2], account: m[1] };
    if (k.startsWith('gsk_')) return { provider: 'groq', secret: k };
    if (k.startsWith('AIza')) return { provider: 'gem', secret: k };
    if (k.startsWith('sk-or-')) return { provider: 'or', secret: k };
    return { provider: 'unknown', secret: k };
  }
  function providerOf(key) { return parseKey(key).provider; }
  function labelOf(provider) { return LABELS[provider] || LABELS.unknown; }
  /** ตรวจรายการคีย์ที่ผู้ใช้ใส่ -> {errors:[ข้อความ], unknown:[คีย์], canTranscribe, canTranslate} */
  function validateKeys(list, recipe) {
    const keys = (list || []).map(k => String(k || '').trim()).filter(Boolean);
    const ps = keys.map(providerOf);
    const unknown = keys.filter((k, i) => ps[i] === 'unknown');
    const canTranscribe = ps.some(p => STT_ORDER.includes(p));
    const canTranslate = ps.some(p => CHAT_ORDER.includes(p));
    const errors = [];
    if (!canTranscribe) errors.push('ต้องมีคีย์ Groq (gsk_...) หรือ Cloudflare (cf:ACCOUNTID:TOKEN) อย่างน้อย 1 ตัวสำหรับถอดเสียง');
    if (unknown.length) errors.push('มี ' + unknown.length + ' คีย์ที่ไม่รู้จักค่าย ตรวจรูปแบบคีย์ (Typhoon ใช้ typhoon:คีย์ / DeepSeek ใช้ deepseek:คีย์ / Cloudflare ใช้ cf:ACCOUNTID:TOKEN โดย ACCOUNTID ยาว 32 ตัว)');
    // สูตรที่เลือกแต่ยังไม่มีคีย์ของตัวนั้น = เตือน (ไม่ใช่ error) แอปจะใช้ตัวสำรองแทน
    const warnings = [];
    const r = RECIPES[recipe];
    if (r) for (const kind of ['stt', 'chat']) if (r[kind] && !ps.includes(r[kind]))
      warnings.push('สูตร "' + r.label + '" ต้องมีคีย์ ' + labelOf(r[kind]) + ' แต่ยังไม่ได้ใส่ ตอนนี้แอปจะใช้ตัวสำรองแทน');
    return { errors, warnings, unknown, canTranscribe, canTranslate, ok: errors.length === 0 };
  }
  function toBase64(bytes) {
    let bin = '';
    for (let i = 0; i < bytes.length; i += 0x8000) bin += String.fromCharCode.apply(null, bytes.subarray(i, i + 0x8000));
    return btoa(bin);
  }

  class HttpError extends Error {
    constructor(status, retryAfterSec) {
      super('HTTP ' + status);
      this.status = status;
      this.retryAfter = retryAfterSec || 0;
    }
  }
  class InvalidResponse extends Error {
    constructor(msg) { super(msg || 'AI response invalid'); this.invalid = true; }
  }

  function isRetryable(e) {
    if (!e) return false;
    if (e.invalid) return true;
    if (e instanceof HttpError) return [401, 403, 408, 429].includes(e.status) || e.status >= 500;
    // network failure (TypeError from fetch) / timeout (AbortError)
    return e.name === 'TypeError' || e.name === 'AbortError' || e.name === 'TimeoutError';
  }

  // ---------------------------------------------------------------- AI chain
  class AiChain {
    /**
     * @param {object} o
     * @param {string[]} o.keys        ลำดับตามที่ผู้ใช้เรียง (ตัวแรกใช้ก่อน)
     * @param {boolean}  o.autoFallback  false = ใช้คีย์แรกที่ใช้ได้ตัวเดียว
     * @param {function} o.onStatus    (text) => void
     */
    constructor(o) {
      o = o || {};
      this.autoFallback = o.autoFallback !== false;
      this.recipe = RECIPES[o.recipe] ? o.recipe : 'auto';
      this.onStatus = o.onStatus || function () {};
      this.fetch = o.fetch || (typeof fetch !== 'undefined' ? fetch.bind(globalThis) : null);
      this.now = o.now || Date.now;
      this.timeoutMs = o.timeoutMs || 30000;
      this.setKeys(o.keys || []);
    }

    setKeys(keys) {
      const seen = new Set();
      this.keys = (keys || []).map(k => String(k || '').trim()).filter(k => k && !seen.has(k) && seen.add(k));
      this.cool = new Map(); // "key|kind" -> until (ms epoch, Infinity = invalid key)
    }

    hasProvider(...providers) { return this.keys.some(k => providers.includes(providerOf(k))); }

    _coolKey(k, kind) { return k + '|' + kind; }
    _available(k, kind) { return (this.cool.get(this._coolKey(k, kind)) || 0) <= this.now(); }

    candidates(providers, kind) {
      const rank = k => providers.indexOf(providerOf(k));
      const all = this.keys.filter(k => rank(k) >= 0);
      const ok = all.map((k, i) => ({ k, i })).filter(x => this._available(x.k, kind))
        .sort((a, b) => rank(a.k) - rank(b.k) || a.i - b.i).map(x => x.k); // เรียงตามค่ายก่อน แล้วตามลำดับที่ใส่
      return this.autoFallback ? ok : ok.slice(0, 1);
    }

    _penalize(k, kind, e) {
      let ms = 15000;
      if (e instanceof HttpError) {
        if (e.status === 401 || e.status === 403) ms = Infinity;
        else if (e.status === 429) ms = Math.max(e.retryAfter * 1000, 60000);
      } else if (e.invalid) ms = 0;
      if (ms > 0) this.cool.set(this._coolKey(k, kind), ms === Infinity ? Infinity : this.now() + ms);
    }

    async _fetch(url, init, timeoutMs) {
      const ctl = typeof AbortController !== 'undefined' ? new AbortController() : null;
      const t = ctl ? setTimeout(() => ctl.abort(), timeoutMs || this.timeoutMs) : null;
      try {
        const r = await this.fetch(url, Object.assign({}, init, ctl ? { signal: ctl.signal } : {}));
        if (!r.ok) {
          const ra = Number(r.headers && r.headers.get && r.headers.get('retry-after')) || 0;
          throw new HttpError(r.status, ra);
        }
        return r;
      } finally { if (t) clearTimeout(t); }
    }

    async _callChat(k, prompt, temperature) {
      const p = providerOf(k);
      if (p === 'gem') {
        let r;
        try {
          r = await this._fetch(URLS.gem, {
            method: 'POST',
            headers: { 'Content-Type': 'application/json', 'x-goog-api-key': k },
            body: JSON.stringify({ contents: [{ parts: [{ text: prompt }] }] }), // Gemini 3.x: ห้ามส่ง temperature/top_p/top_k (เลิกใช้ รุ่นถัดไปจะตอบ 400)
          });
        } catch (e) {
          // Gemini ตอบ 400 (API_KEY_INVALID) เมื่อคีย์ผิด -> ถือเป็นคีย์ใช้ไม่ได้ แล้วสลับตัวถัดไป
          if (e instanceof HttpError && e.status === 400) throw new HttpError(401);
          throw e;
        }
        const j = await r.json();
        const t = j && j.candidates && j.candidates[0] && j.candidates[0].content && j.candidates[0].content.parts &&
          j.candidates[0].content.parts[0] && j.candidates[0].content.parts[0].text;
        if (!t) throw new InvalidResponse('Gemini empty (blocked?)');
        return String(t).trim();
      }
      const sec = parseKey(k).secret;
      const body = { model: MODELS[p], temperature, messages: [{ role: 'user', content: prompt }] };
      if (p === 'deepseek') body.thinking = { type: 'disabled' }; // ไม่ต้องคิดยาว ประหยัดโทเคน
      const r = await this._fetch(URLS[p], {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + sec },
        body: JSON.stringify(body),
      });
      const j = await r.json();
      const t = j && j.choices && j.choices[0] && j.choices[0].message && j.choices[0].message.content;
      if (!t) throw new InvalidResponse('empty completion');
      return String(t).trim();
    }

    /** ถามข้อความ ลองคีย์ตามลำดับ ผ่าน validate ถึงจะรับ */
    async ask(prompt, o) {
      o = o || {};
      const validate = o.validate || (() => true);
      const providers = o.providers || recipeOrder(this.recipe, 'chat');
      const list = this.candidates(providers, 'chat');
      if (!list.length) throw new Error(this.keys.length ? 'ทุกคีย์ใช้ไม่ได้ชั่วคราว (โควต้าหมด/คีย์ผิด)' : 'ยังไม่ได้ใส่คีย์ AI');
      let last;
      for (const k of list) {
        try {
          const s = await this._callChat(k, prompt, o.temperature == null ? 0.3 : o.temperature);
          if (!validate(s)) throw new InvalidResponse();
          return s;
        } catch (e) {
          last = e;
          if (!isRetryable(e)) throw e;
          this._penalize(k, 'chat', e);
          this.onStatus('คีย์ ' + labelOf(providerOf(k)) + ' ใช้ไม่ได้ (' + (e.message || e) + ') สลับตัวถัดไป');
        }
      }
      throw last || new Error('ไม่มี AI ที่ใช้ได้');
    }

    /** ถอดเสียง: Groq Whisper ก่อน แล้ว Cloudflare Whisper เป็นตัวสำรอง; wav = Uint8Array | Blob  คืนรูปแบบ verbose_json */
    async transcribe(wav, o) {
      o = o || {};
      const list = this.candidates(recipeOrder(this.recipe, 'stt'), 'stt');
      if (!list.length) throw new Error(this.keys.length ? 'คีย์ถอดเสียง (Groq/Cloudflare) ใช้ไม่ได้ชั่วคราว' : 'ต้องใส่คีย์ Groq (gsk_...) หรือ Cloudflare (cf:...) เพื่อถอดเสียง');
      let last;
      for (const k of list) {
        try {
          return providerOf(k) === 'cf' ? await this._sttCloudflare(k, wav, o) : await this._sttGroq(k, wav, o);
        } catch (e) {
          last = e;
          if (!isRetryable(e)) throw e;
          this._penalize(k, 'stt', e);
          this.onStatus('ถอดเสียงด้วย ' + labelOf(providerOf(k)) + ' ไม่ได้ (' + (e.message || e) + ') สลับตัวถัดไป');
        }
      }
      throw last || new Error('ถอดเสียงไม่ได้');
    }

    async _sttGroq(k, wav, o) {
      const blob = wav instanceof Blob ? wav : new Blob([wav], { type: o.mime || 'audio/wav' });
      const fd = new FormData();
      fd.append('file', blob, o.filename || 'a.wav');
      fd.append('model', MODELS.whisper);
      fd.append('response_format', 'verbose_json');
      fd.append('temperature', '0');
      if (o.language && o.language !== 'auto') fd.append('language', o.language);
      if (o.prompt) fd.append('prompt', String(o.prompt).slice(-200));
      const r = await this._fetch(URLS.stt, { method: 'POST', headers: { Authorization: 'Bearer ' + k }, body: fd }, 60000);
      return await r.json();
    }

    async _sttCloudflare(k, wav, o) {
      const pk = parseKey(k);
      const bytes = wav instanceof Blob ? new Uint8Array(await wav.arrayBuffer()) : wav;
      const body = { audio: toBase64(bytes) }; // รุ่น large-v3-turbo รับเสียงเป็น base64 ใน JSON
      if (o.language && o.language !== 'auto') body.language = o.language; // ไม่ระบุ = ให้โมเดลเดาภาษาเอง
      if (o.prompt) body.initial_prompt = String(o.prompt).slice(-200);
      const r = await this._fetch(URLS.cfRun(pk.account, MODELS.cf), {
        method: 'POST',
        headers: { Authorization: 'Bearer ' + pk.secret, 'Content-Type': 'application/json' },
        body: JSON.stringify(body),
      }, 60000);
      const j = await r.json();
      if (j && j.success === false) throw new InvalidResponse('Cloudflare: ' + JSON.stringify(j.errors || '').slice(0, 120));
      const res = (j && j.result) || {};
      const out = { text: String(res.text || ''), language: (res.transcription_info && res.transcription_info.language) || '' };
      if (Array.isArray(res.segments) && res.segments.length) {
        out.segments = res.segments.map(s => ({ text: s.text, no_speech_prob: s.no_speech_prob, avg_logprob: s.avg_logprob, compression_ratio: s.compression_ratio }));
      }
      return out;
    }
  }

  // ---------------------------------------------------------------- Whisper filtering
  const HALLUCINATIONS = [
    /thank(s| you)( so much)?( very much)? for (watching|listening)/i,
    /please (like|subscribe)|subscribe to (my|the|our) channel|don'?t forget to subscribe/i,
    /^\W*(you|bye|bye\.?bye|thanks|thank you|okay|ok|hmm+|uh+|um+)\W*$/i,
    /amara\.org|subtitles? (by|made by)|captions? by/i,
    /ขอบคุณ(ที่|ค่ะ|ครับ)?\s*(รับชม|ติดตาม)|ซับไตเติ้ลโดย|แปลโดย|สนับสนุนโดย/,
    /^[\s♪♫\[\(]*(music|applause|laughter|silence|เพลง|ดนตรี)[\s\]\)♪♫]*$/i,
    /^[\s♪♫.\-–—]*$/,
  ];

  /** รับผล verbose_json คืน {text, language, dropped} (text ว่าง = ทิ้ง) */
  function filterTranscript(res, o) {
    o = o || {};
    const lastText = o.lastText || '';
    let parts;
    if (res && Array.isArray(res.segments) && res.segments.length) {
      parts = res.segments.filter(s => {
        const ns = s.no_speech_prob, lp = s.avg_logprob, cr = s.compression_ratio;
        if (ns != null && lp != null && ns > 0.6 && lp < -1.0) return false;
        if (cr != null && cr > 2.4) return false; // ประโยคซ้ำวนของ Whisper
        if (lp != null && lp < -1.8) return false;
        return true;
      }).map(s => String(s.text || '').trim());
    } else parts = [String((res && res.text) || '').trim()];
    const text = parts.join(' ').replace(/\s+/g, ' ').trim();
    const bad = text.length < 2 || HALLUCINATIONS.some(re => re.test(text)) || (lastText && text === lastText);
    return { text: bad ? '' : text, language: (res && res.language) || '', dropped: bad };
  }

  // ---------------------------------------------------------------- translation
  function isMostlyThai(s) {
    const letters = (String(s).match(/\p{L}/gu) || []).length;
    if (!letters) return false;
    return (String(s).match(/[฀-๿]/g) || []).length / letters > 0.6;
  }

  function cleanTranslation(s) {
    const q = /^["'“”‘’「」\s]+|["'“”‘’「」\s]+$/g;
    return String(s || '')
      .replace(/^```[a-z]*\n?|```$/gim, '')
      .trim().replace(q, '')
      .replace(/^\s*(คำแปล|แปล|translation|thai)\s*[:：]\s*/i, '')
      .replace(q, '');
  }

  function parseJsonArray(txt) {
    const a = txt.indexOf('['), b = txt.lastIndexOf(']');
    if (a < 0 || b <= a) return null;
    try {
      const arr = JSON.parse(txt.slice(a, b + 1));
      return Array.isArray(arr) && arr.every(x => typeof x === 'string') ? arr : null;
    } catch (e) { return null; }
  }

  /** สไตล์การแปล: ข้อความที่ต่อท้าย prompt (ค่าเริ่มต้น 'sub' = เหมือนเดิม ไม่เพิ่มอะไร) */
  const STYLES = {
    sub: { label: 'ซับหนังทั่วไป', hint: '' },
    formal: { label: 'ทางการ สุภาพ', hint: 'ใช้ภาษาทางการ สุภาพ ใช้สรรพนามกลางๆ เช่น ฉัน/คุณ และลงท้ายด้วยคำสุภาพเมื่อเหมาะสม' },
    casual: { label: 'ภาษาพูด เป็นกันเอง', hint: 'ใช้ภาษาพูดของคนไทยในชีวิตประจำวัน เป็นกันเอง กระชับ ไม่แข็งเป็นภาษาเขียน' },
    meaning: { label: 'เอาใจความ (เนื้อเพลง)', hint: 'เน้นถ่ายทอดความหมายและอารมณ์ ไม่ต้องแปลตรงตัวทีละคำ ใช้ภาษาที่ฟังเป็นเนื้อเพลงไทยลื่นๆ' },
  };

  class Translator {
    constructor(ai, o) {
      o = o || {};
      this.ai = ai;
      this.contextSize = o.contextSize == null ? 4 : o.contextSize;
      this.cacheSize = o.cacheSize || 200;
      this.glossary = o.glossary || {}; // {"Sakura":"ซากุระ"} ให้ชื่อตัวละครคงที่
      this.style = STYLES[o.style] ? o.style : 'sub';
      this.cache = new Map();
      this.ctx = [];
    }
    reset() { this.ctx = []; this.cache.clear(); }

    setStyle(k) { this.style = STYLES[k] ? k : 'sub'; }
    _styleText() { const h = STYLES[this.style].hint; return h ? '\nสไตล์การแปล: ' + h : ''; }
    _glossaryText() {
      const e = Object.entries(this.glossary);
      return e.length ? '\nใช้คำแปลชื่อ/คำเฉพาะตามนี้เสมอ: ' + e.map(([a, b]) => a + ' = ' + b).join(', ') : '';
    }

    /** แปลประโยคเดียว (live). คืนสตริงไทย */
    async line(text) {
      text = String(text || '').trim();
      if (!text) return '';
      if (isMostlyThai(text)) return text;
      const useCtx = this.contextSize > 0;
      if (!useCtx && this.cache.has(text)) return this.cache.get(text);
      const ctxTxt = useCtx && this.ctx.length ? '\nบริบทก่อนหน้า (ห้ามแปลซ้ำ): ' + this.ctx.join(' | ') : '';
      const p = 'แปลประโยคต่อไปนี้เป็นภาษาไทยแบบซับไตเติ้ลหนัง กระชับ เป็นธรรมชาติ รักษาชื่อและสรรพนามให้ตรงกับบริบท ตอบเฉพาะคำแปล ไม่ต้องอธิบาย' +
        this._glossaryText() + this._styleText() + ctxTxt + '\nประโยค: ' + text;
      const out = cleanTranslation(await this.ai.ask(p, { validate: s => cleanTranslation(s).length > 0 }));
      if (useCtx) { this.ctx.push(text + ' => ' + out); while (this.ctx.length > this.contextSize) this.ctx.shift(); }
      else { this.cache.set(text, out); if (this.cache.size > this.cacheSize) this.cache.delete(this.cache.keys().next().value); }
      return out;
    }

    /** แปลเป็นชุด คืน array ยาวเท่าต้นฉบับ (แปลไม่ได้ = null) ไม่ throw เมื่อชุดใดชุดหนึ่งพัง */
    async batch(arr, o) {
      o = o || {};
      const size = o.size || 40;
      const out = new Array(arr.length).fill(null);
      let done = 0;
      const self = this;
      async function run(from, to) {
        const part = arr.slice(from, to);
        const p = 'แปลเนื้อเพลง/บทพูดต่อไปนี้เป็นภาษาไทยให้เป็นธรรมชาติ ได้ใจความ เหมือนซับไตเติ้ลหนัง' + self._glossaryText() + self._styleText() +
          ' ตอบกลับเป็น JSON array ของสตริงเท่านั้น จำนวน ' + part.length + ' รายการเท่ากับต้นฉบับ ห้ามมีข้อความอื่น\n' + JSON.stringify(part);
        try {
          const txt = await self.ai.ask(p, { validate: s => { const a = parseJsonArray(s); return !!a && a.length === part.length; } });
          const a = parseJsonArray(txt);
          for (let i = 0; i < part.length; i++) out[from + i] = a[i].trim();
        } catch (e) {
          if (part.length > 1 && e && e.invalid) {
            const mid = from + Math.ceil(part.length / 2); // จำนวนไม่ตรง -> แบ่งครึ่งแล้วลองใหม่ (ไม่แบ่งเมื่อเป็นปัญหาโควต้า)
            await run(from, mid); await run(mid, to);
            return;
          }
          if (o.onError) o.onError(e);
        }
      }
      for (let i = 0; i < arr.length; i += size) {
        if (o.signal && o.signal.aborted) break;
        await run(i, Math.min(i + size, arr.length));
        done = Math.min(i + size, arr.length);
        if (o.onProgress) o.onProgress(done, arr.length, out);
      }
      return out;
    }
  }

  // ---------------------------------------------------------------- subtitle files
  function pad(n, w) { return String(n).padStart(w, '0'); }
  function fmtTime(sec, sep) {
    sec = Math.max(0, sec);
    const ms = Math.round(sec * 1000);
    return pad(Math.floor(ms / 3600000), 2) + ':' + pad(Math.floor(ms / 60000) % 60, 2) + ':' + pad(Math.floor(ms / 1000) % 60, 2) + sep + pad(ms % 1000, 3);
  }
  function tcToSec(tc) {
    const m = String(tc).trim().match(/^(?:(\d+):)?(\d{1,2}):(\d{2})[.,](\d{1,3})$/);
    if (!m) return NaN;
    return (+(m[1] || 0)) * 3600 + (+m[2]) * 60 + (+m[3]) + (+m[4].padEnd(3, '0')) / 1000;
  }
  function stripTags(t) { return t.replace(/<[^>]+>/g, '').replace(/\{\\[^}]*\}/g, '').trim(); }

  /** อ่าน SRT หรือ VTT -> [{start,end,o,th:''}] */
  function parseSubtitles(text) {
    const blocks = String(text || '').replace(/^﻿/, '').replace(/\r\n?/g, '\n').split(/\n{2,}/);
    const cues = [];
    for (const b of blocks) {
      const lines = b.split('\n').filter(l => l.length);
      const i = lines.findIndex(l => l.includes('-->'));
      if (i < 0) continue;
      const m = lines[i].match(/^\s*(\S+)\s*-->\s*(\S+)/);
      if (!m) continue;
      const start = tcToSec(m[1]), end = tcToSec(m[2]);
      const body = stripTags(lines.slice(i + 1).join('\n'));
      if (isNaN(start) || isNaN(end) || !body) continue;
      cues.push({ start, end, o: body, th: '' });
    }
    return cues;
  }

  /** LRC ที่มีเวลา -> cues (end = เวลาของบรรทัดถัดไป) */
  function parseLrc(text) {
    const out = [];
    String(text || '').split('\n').forEach(x => {
      const m = x.match(/^\[(\d+):(\d+(?:\.\d+)?)\](.*)/);
      if (m && m[3].trim()) out.push({ start: +m[1] * 60 + +m[2], end: 0, o: m[3].trim(), th: '' });
    });
    out.forEach((c, i) => { c.end = out[i + 1] ? out[i + 1].start : c.start + 4; });
    return out;
  }

  /** "คำเดิม=คำแปล" บรรทัดละคู่ -> {คำเดิม: คำแปล} */
  function parseGlossary(text) {
    const g = {};
    String(text || '').split('\n').forEach(l => {
      const i = l.indexOf('=');
      if (i > 0) { const a = l.slice(0, i).trim(), b = l.slice(i + 1).trim(); if (a && b) g[a] = b; }
    });
    return g;
  }

  // ---------------------------------------------------------------- lyrics (LRCLIB ฟรี ไม่ต้องใช้คีย์)
  function cleanTitle(t) { return String(t || '').replace(/\(.*?\)|\[.*?\]|official|music video|\bmv\b|lyrics?|audio|\bhd\b|4k/gi, '').replace(/\s+/g, ' ').trim(); }
  /** แยกศิลปิน/ชื่อเพลงจากชื่อวิดีโอ + ชื่อช่อง ("ศิลปิน - ชื่อเพลง" ใช้ได้ทั้งสองแบบ) */
  function guessTrack(title, author) {
    let a = String(author || '').replace(/ - Topic|VEVO/gi, '').trim(), t = cleanTitle(title);
    if (t.includes(' - ')) { const p = t.split(' - '); a = p[0].trim(); t = p.slice(1).join(' - ').trim(); }
    return { artist: a, track: t };
  }
  /**
   * หาเนื้อเพลงแบบมีเวลา (.lrc) จาก LRCLIB
   * @param {function} fetchFn  fetch (ส่งเข้ามาเพื่อทดสอบได้)
   * @param {{title:string, author?:string, duration?:number}} meta  duration = ความยาววิดีโอ (วินาที)
   * @param {{maxDiff?:number}} o  maxDiff = ยอมให้ความยาวเพลงต่างจากวิดีโอได้กี่วินาที (ไม่ใส่ = ไม่เช็ก)
   * @returns {Promise<{cues:Array, artist:string, track:string, diff:number}|{tooDifferent:true}|null>}
   */
  async function findLyrics(fetchFn, meta, o) {
    o = o || {};
    const { artist, track } = guessTrack(meta && meta.title, meta && meta.author);
    if (!track) return null;
    const e = encodeURIComponent, duration = Number(meta.duration) || 0;
    let sawTooDifferent = false;
    for (const q of ['track_name=' + e(track) + '&artist_name=' + e(artist), 'q=' + e(artist + ' ' + track), 'q=' + e(track)]) {
      let r;
      try { const resp = await fetchFn('https://lrclib.net/api/search?' + q); if (resp && resp.ok === false) continue; r = await resp.json(); } catch (x) { continue; }
      const hits = (Array.isArray(r) ? r : []).filter(x => x && x.syncedLyrics);
      if (!hits.length) continue;
      // เลือกเวอร์ชันที่ความยาวเพลงใกล้กับวิดีโอที่สุด (กันได้เพลงคนละเวอร์ชัน/คัฟเวอร์)
      if (duration > 0) hits.sort((x, y) => Math.abs((x.duration || 1e9) - duration) - Math.abs((y.duration || 1e9) - duration));
      const best = hits[0], diff = duration > 0 && best.duration ? Math.abs(best.duration - duration) : 0;
      if (o.maxDiff && duration > 0 && best.duration && diff > o.maxDiff) { sawTooDifferent = true; continue; }
      const cues = parseLrc(best.syncedLyrics);
      if (cues.length) return { cues, artist: best.artistName || artist, track: best.trackName || track, diff };
    }
    return sawTooDifferent ? { tooDifferent: true } : null;
  }

  function cueText(c, o) {
    const th = c.th || c.o;
    return o && o.bilingual && c.th && c.o ? th + '\n' + c.o : th;
  }
  function toSrt(cues, o) {
    return cues.map((c, i) => (i + 1) + '\n' + fmtTime(c.start, ',') + ' --> ' + fmtTime(c.end, ',') + '\n' + cueText(c, o) + '\n').join('\n');
  }
  function toVtt(cues, o) {
    return 'WEBVTT\n\n' + cues.map(c => fmtTime(c.start, '.') + ' --> ' + fmtTime(c.end, '.') + '\n' + cueText(c, o) + '\n').join('\n');
  }

  // ---------------------------------------------------------------- audio: VAD segmenter + WAV
  class Segmenter {
    /**
     * ป้อน Float32 mono (ค่า -1..1) ที่ sampleRate ใดก็ได้ (แนะนำ 16000)
     * เรียก onSegment({samples, startSec, endSec, voicedMs, reason}) เมื่อจบประโยค
     */
    constructor(o) {
      o = o || {};
      this.sr = o.sampleRate || 16000;
      this.frameMs = o.frameMs || 20;
      this.frameSize = Math.round(this.sr * this.frameMs / 1000);
      this.minSpeechMs = o.minSpeechMs == null ? 600 : o.minSpeechMs;
      this.maxSegMs = o.maxSegMs || 9000;
      this.hangMs = o.hangMs || 700;           // เงียบนานเท่านี้ = จบประโยค
      this.shortHangMs = o.shortHangMs || 300; // ถ้าประโยคยาวแล้ว ยอมตัดเร็วขึ้น
      this.shortHangAfterMs = o.shortHangAfterMs || 4500;
      this.preRollFrames = Math.round((o.preRollMs == null ? 300 : o.preRollMs) / this.frameMs);
      this.minRms = o.minRms || 0.012;
      this.onSegment = o.onSegment || function () {};
      this.noise = 0.004;
      this.carry = new Float32Array(0);
      this.frameNo = 0;
      this.pre = [];
      this.seg = null;
    }

    static rms(f) { let s = 0; for (let i = 0; i < f.length; i++) s += f[i] * f[i]; return Math.sqrt(s / (f.length || 1)); }

    push(chunk) {
      let buf = chunk;
      if (this.carry.length) { buf = new Float32Array(this.carry.length + chunk.length); buf.set(this.carry); buf.set(chunk, this.carry.length); }
      let off = 0;
      while (off + this.frameSize <= buf.length) { this._frame(buf.slice(off, off + this.frameSize)); off += this.frameSize; }
      this.carry = buf.slice(off);
    }

    _frame(f) {
      const idx = this.frameNo++;
      const r = Segmenter.rms(f);
      const thr = Math.max(this.minRms, this.noise * 3);
      const voiced = r > thr;
      if (!this.seg) {
        if (!voiced) {
          this.noise = Math.max(0.002, this.noise * 0.95 + r * 0.05);
          this.pre.push(f); if (this.pre.length > this.preRollFrames) this.pre.shift();
          return;
        }
        this.seg = { frames: this.pre.concat([f]), startFrame: idx - this.pre.length, voiced: 1, silence: 0 };
        this.pre = [];
        return;
      }
      const s = this.seg;
      s.frames.push(f);
      if (voiced) { s.voiced++; s.silence = 0; } else s.silence++;
      const durMs = s.frames.length * this.frameMs;
      const hang = durMs >= this.shortHangAfterMs ? this.shortHangMs : this.hangMs;
      if (durMs >= this.maxSegMs) this._emit('max');
      else if (s.silence * this.frameMs >= hang) this._emit('silence');
    }

    _emit(reason) {
      const s = this.seg; this.seg = null;
      if (!s) return;
      const voicedMs = s.voiced * this.frameMs;
      if (voicedMs < this.minSpeechMs) return; // คลิก/เสียงรบกวนสั้น ๆ
      const samples = new Float32Array(s.frames.length * this.frameSize);
      s.frames.forEach((f, i) => samples.set(f, i * this.frameSize));
      const startSec = s.startFrame * this.frameMs / 1000;
      this.onSegment({ samples, startSec, endSec: startSec + samples.length / this.sr, voicedMs, reason });
    }

    flush() { this._emit('flush'); }
  }

  function encodeWav(samples, sampleRate) {
    const n = samples.length, buf = new ArrayBuffer(44 + n * 2), v = new DataView(buf);
    const w = (o, s) => { for (let i = 0; i < s.length; i++) v.setUint8(o + i, s.charCodeAt(i)); };
    w(0, 'RIFF'); v.setUint32(4, 36 + n * 2, true); w(8, 'WAVE'); w(12, 'fmt ');
    v.setUint32(16, 16, true); v.setUint16(20, 1, true); v.setUint16(22, 1, true);
    v.setUint32(24, sampleRate, true); v.setUint32(28, sampleRate * 2, true);
    v.setUint16(32, 2, true); v.setUint16(34, 16, true); w(36, 'data'); v.setUint32(40, n * 2, true);
    for (let i = 0; i < n; i++) { const x = Math.max(-1, Math.min(1, samples[i])); v.setInt16(44 + i * 2, x < 0 ? x * 0x8000 : x * 0x7fff, true); }
    return new Uint8Array(buf);
  }

  return {
    MODELS, URLS, RECIPES, recipeOrder, providerOf, parseKey, labelOf, validateKeys, HttpError, InvalidResponse, isRetryable,
    AiChain, filterTranscript, Translator, isMostlyThai, cleanTranslation, parseJsonArray,
    parseSubtitles, parseLrc, cleanTitle, guessTrack, findLyrics, parseGlossary, STYLES, toSrt, toVtt, fmtTime, Segmenter, encodeWav,
  };
});
