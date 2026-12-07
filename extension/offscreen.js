/* ส่วนจับเสียงแท็บ -> ตัดตามช่วงพูด (VAD) -> Whisper -> แปล -> ส่งไปแสดงที่แท็บ */
const C = SubThaiCore;
const MAX_QUEUE = 3;
let S = null; // session ปัจจุบัน

const send = msg => chrome.runtime.sendMessage({ type: 'to-tab', tabId: S && S.tabId, msg }).catch(() => {});
const say = text => S && send({ type: 'status', text });

chrome.runtime.onMessage.addListener((m, _sender, reply) => {
  if (m.target !== 'offscreen') return;
  if (m.type === 'begin') { reply({ ok: true }); begin(m).catch(e => { say('เริ่มไม่ได้: ' + (e && e.message || e)); stop(); }); }
  else if (m.type === 'stop') { const had = S; const tab = had && had.tabId; stop(); if (tab != null) chrome.runtime.sendMessage({ type: 'to-tab', tabId: tab, msg: { type: 'status', text: 'หยุดแล้ว' } }).catch(() => {}); }
});

function parseGlossary(text) {
  const g = {};
  String(text || '').split('\n').forEach(l => {
    const i = l.indexOf('=');
    if (i > 0) { const a = l.slice(0, i).trim(), b = l.slice(i + 1).trim(); if (a && b) g[a] = b; }
  });
  return g;
}

// รอไม่เกิน ms แล้วเลิกรอ (คืน undefined) / withLimit = เกินเวลาให้ error บอกชื่อขั้นตอน
const soft = (p, ms) => Promise.race([Promise.resolve(p).catch(() => {}), new Promise(r => setTimeout(r, ms))]);
const withLimit = (p, ms, label) => Promise.race([p, new Promise((_, rej) => setTimeout(() => rej(new Error(label + ' ค้างเกิน ' + ms / 1000 + ' วินาที')), ms))]);

async function begin(m) {
  stop();
  const o = m.opts || {};
  const s = S = {
    tabId: m.tabId, opts: o, queue: [], busy: false, lastText: '', dropped: 0,
    ai: null, tr: null, stream: null, playCtx: null, anaCtx: null, node: null,
  };
  s.ai = new C.AiChain({ keys: m.keys, autoFallback: o.autoFallback !== false, recipe: o.recipe, onStatus: say });
  s.tr = new C.Translator(s.ai, { contextSize: o.context === false ? 0 : 4, glossary: parseGlossary(o.glossary), style: o.style });
  if (!s.ai.hasProvider('groq', 'cf')) { say('ต้องใส่คีย์ Groq (gsk_...) หรือ Cloudflare (cf:...) เพื่อถอดเสียง'); stop(); return; }

  say('ขอจับเสียงแท็บ…');
  s.stream = await withLimit(navigator.mediaDevices.getUserMedia({
    audio: { mandatory: { chromeMediaSource: 'tab', chromeMediaSourceId: m.streamId } },
  }), 10000, 'ขอจับเสียงแท็บ');
  say('ได้เสียงแท็บแล้ว เตรียมถอดเสียง…');
  s.stream.getAudioTracks().forEach(t => t.addEventListener('ended', () => { if (S === s) { say('แท็บปิดหรือหยุดส่งเสียงแล้ว'); stop(); } }));

  // เส้นทางที่ 1: เล่นเสียงต่อให้ผู้ใช้ยังได้ยิน (คุณภาพเต็ม)
  s.playCtx = new AudioContext();
  await soft(s.playCtx.resume(), 1500); // resume() อาจค้างไม่จบถ้าเบราว์เซอร์ห้ามเล่นเสียงอัตโนมัติ จึงไม่รอ
  s.playCtx.createMediaStreamSource(s.stream).connect(s.playCtx.destination);

  // เส้นทางที่ 2: วิเคราะห์ที่ 16kHz mono -> Segmenter
  s.anaCtx = new AudioContext({ sampleRate: 16000 });
  await soft(s.anaCtx.resume(), 1500);
  await withLimit(s.anaCtx.audioWorklet.addModule('pcm-worklet.js'), 8000, 'โหลดตัวดึงเสียง');
  const seg = new C.Segmenter({
    sampleRate: 16000,
    onSegment: x => enqueue(s, x),
  });
  s.node = new AudioWorkletNode(s.anaCtx, 'pcm-tap');
  s.node.port.onmessage = e => { if (S === s) seg.push(e.data); };
  const mute = s.anaCtx.createGain(); mute.gain.value = 0;
  s.anaCtx.createMediaStreamSource(s.stream).connect(s.node);
  s.node.connect(mute); mute.connect(s.anaCtx.destination); // ต้องต่อปลายทางไม่งั้น worklet ไม่ทำงาน

  send({ type: 'ready' });
  say('กำลังฟัง… (ctx: ' + s.playCtx.state + '/' + s.anaCtx.state + ') เปิดวิดีโอให้มีเสียงพูด');
}

function enqueue(s, seg) {
  if (S !== s) return;
  s.queue.push(seg);
  while (s.queue.length > MAX_QUEUE) { s.queue.shift(); s.dropped++; say('ตามไม่ทัน ข้ามบางประโยค (' + s.dropped + ')'); }
  pump(s);
}

async function pump(s) {
  if (s.busy) return;
  s.busy = true;
  try {
    while (S === s && s.queue.length) {
      const seg = s.queue.shift();
      try { await handle(s, seg); }
      catch (e) { say('ผิดพลาด: ' + (e && e.message || e)); }
    }
  } finally { s.busy = false; }
}

async function handle(s, seg) {
  const wav = C.encodeWav(seg.samples, 16000);
  const res = await s.ai.transcribe(wav, { language: s.opts.language, prompt: s.lastText });
  if (S !== s) return;
  const f = C.filterTranscript(res, { lastText: s.lastText });
  if (!f.text) return;
  s.lastText = f.text;
  let th;
  try { th = await s.tr.line(f.text); }
  catch (e) { th = '(แปลไม่ได้)'; say('แปลไม่ได้: ' + (e && e.message || e)); }
  if (S !== s) return;
  send({ type: 'line', th, org: f.text, startSec: seg.startSec, endSec: seg.endSec });
}

function stop() {
  const s = S; S = null;
  if (!s) return;
  try { s.node && (s.node.port.onmessage = null); } catch (e) {}
  s.queue.length = 0;
  s.stream && s.stream.getTracks().forEach(t => t.stop());
  s.playCtx && s.playCtx.close().catch(() => {});
  s.anaCtx && s.anaCtx.close().catch(() => {});
}
