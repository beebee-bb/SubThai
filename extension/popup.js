const C = SubThaiCore, $ = id => document.getElementById(id);
const SETTINGS = ['language', 'mode', 'h', 'glossary', 'recipe', 'style'];
const CHECKS = ['dual', 'context', 'fallback'];
const DEFAULTS = { style: 'sub', recipe: 'auto', language: 'auto', mode: 'both', h: '35', glossary: '', dual: true, context: true, fallback: true };
let keys = ['', '', ''], shown = new Set();

// สูตร: เติมตัวเลือกจากแกนกลาง (แหล่งเดียว) และอธิบายว่าสูตรนี้ใครทำอะไร
Object.keys(C.STYLES).forEach(k => { const o = document.createElement('option'); o.value = k; o.textContent = C.STYLES[k].label; $('style').append(o); });
const recipeBox = $('recipe');
Object.keys(C.RECIPES).forEach(id => { const o = document.createElement('option'); o.value = id; o.textContent = C.RECIPES[id].label; recipeBox.append(o); });
function recipeHint() {
  const r = C.RECIPES[recipeBox.value] || C.RECIPES.auto;
  $('recipehint').textContent = r.stt
    ? 'ฟังเสียง: ' + C.labelOf(r.stt) + ' · แปล: ' + C.labelOf(r.chat) + ' · ตัวอื่นเป็นสำรองถ้าตัวนี้พัง'
    : 'แปล: Typhoon → Gemini → Groq → OpenRouter → DeepSeek · ฟังเสียง: Groq → Cloudflare';
}
recipeBox.onchange = recipeHint;

const msg = t => { $('msg').textContent = t || ''; };

function drawKeys() {
  const box = $('keys'); box.textContent = '';
  keys.forEach((v, i) => {
    const row = document.createElement('div'); row.className = 'keyrow';
    const n = document.createElement('span'); n.textContent = i + 1;
    const inp = document.createElement('input'); inp.type = shown.has(i) ? 'text' : 'password'; inp.value = v;
    inp.placeholder = 'gsk_… · AIza… · typhoon:… · deepseek:… · cf:ACCOUNTID:TOKEN'; inp.autocomplete = 'off'; inp.spellcheck = false;
    const tag = document.createElement('span'); tag.className = 'tag';
    const paint = () => { const p = C.providerOf(inp.value); tag.textContent = inp.value.trim() ? C.labelOf(p) : ''; tag.style.color = p === 'unknown' ? '#ff7a95' : '#b49aa3'; };
    inp.oninput = () => { keys[i] = inp.value; paint(); };
    paint();
    const mk = (label, fn) => { const b = document.createElement('button'); b.textContent = label; b.onclick = fn; return b; };
    row.append(n, inp, tag,
      mk(shown.has(i) ? 'ซ่อน' : 'ดู', () => { shown.has(i) ? shown.delete(i) : shown.add(i); drawKeys(); }),
      mk('↑', () => { if (i > 0) { [keys[i - 1], keys[i]] = [keys[i], keys[i - 1]]; drawKeys(); } }),
      mk('×', () => { keys.splice(i, 1); if (!keys.length) keys.push(''); shown.clear(); drawKeys(); }));
    box.append(row);
  });
}
$('add').onclick = () => { keys.push(''); drawKeys(); };

async function load() {
  const [local, session] = await Promise.all([
    chrome.storage.local.get(['settings', 'keys']), chrome.storage.session.get(['runningTab']),
  ]);
  const s = { ...DEFAULTS, ...(local.settings || {}) };
  SETTINGS.forEach(k => { $(k).value = s[k]; });
  if (!C.RECIPES[$('recipe').value]) $('recipe').value = 'auto';
  if (!C.STYLES[$('style').value]) $('style').value = 'sub';
  recipeHint();
  CHECKS.forEach(k => { $(k).checked = !!s[k]; });
  const saved = local.keys || [];
  keys = saved.length ? saved.slice() : ['', '', ''];
  drawKeys();
  showKeys(!saved.length); // มีคีย์แล้ว = พับส่วนคีย์ ไม่ต้องใส่อีก
  const [tab] = await chrome.tabs.query({ active: true, currentWindow: true });
  $('run').textContent = session.runningTab != null ? (session.runningTab === (tab && tab.id) ? '● กำลังทำงานในแท็บนี้' : '● ทำงานอยู่ในอีกแท็บ') : '';
}

function collect() {
  const s = {};
  SETTINGS.forEach(k => { s[k] = $(k).value; });
  CHECKS.forEach(k => { s[k] = $(k).checked; });
  return s;
}

// คีย์เก็บถาวรใน chrome.storage.local (ใส่ครั้งเดียวหลังติดตั้ง) — เก็บเฉพาะในเครื่อง ไม่ sync ขึ้นบัญชี Google
async function persist(s, list) {
  await chrome.storage.local.set({ settings: s, keys: list });
}

function showKeys(edit) {
  const have = keys.some(k => k.trim());
  $('keysec').hidden = !edit;
  $('keysum').hidden = edit || !have;
  const n = keys.filter(k => k.trim()).length;
  $('keycount').textContent = '✓ ตั้งค่าแล้ว ' + n + ' คีย์';
}
$('editkeys').onclick = () => showKeys(true);

// ตรวจและบันทึกคีย์ แล้วคืนรายการคีย์ที่ใช้ได้ (null = ไม่ผ่าน และแสดงข้อความแล้ว)
async function saveKeys() {
  const list = keys.map(k => k.trim()).filter(Boolean);
  const v = C.validateKeys(list, $('recipe').value);
  if (!v.ok) { msg(v.errors.join(' · ')); return null; }
  msg(v.warnings.join(' · '));
  keys = list.length ? list : ['', '', ''];
  await persist(collect(), list);
  return list;
}
$('savekeys').onclick = async () => { const l = await saveKeys(); if (l) { drawKeys(); showKeys(false); msg('บันทึกคีย์แล้ว ไม่ต้องใส่อีก' + (C.validateKeys(l, $('recipe').value).warnings.length ? ' · ' + C.validateKeys(l, $('recipe').value).warnings.join(' · ') : '')); } };

$('go').onclick = async () => {
  const s = collect();
  const list = await saveKeys();
  if (!list) { showKeys(true); return; }
  try {
    const [tab] = await chrome.tabs.query({ active: true, currentWindow: true });
    if (!tab || !/^https?:/.test(tab.url || '')) return msg('เปิดได้เฉพาะแท็บเว็บ (http/https)');
    const streamId = await chrome.tabCapture.getMediaStreamId({ targetTabId: tab.id });
    await chrome.scripting.executeScript({ target: { tabId: tab.id }, files: ['subthai-core.js', 'content.js'] });
    const opts = { language: s.language, mode: s.mode, h: s.h, dual: s.dual, context: s.context, recipe: s.recipe, autoFallback: s.fallback, glossary: s.glossary, style: s.style };
    await chrome.tabs.sendMessage(tab.id, { type: 'init', opts });
    chrome.runtime.sendMessage({ type: 'start', streamId, tabId: tab.id, keys: list, opts });
    window.close();
  } catch (e) {
    msg('เริ่มไม่ได้: ' + (e && e.message || e));
  }
};
// โหมดเพลง: ไม่ต้องถอดเสียง จึงขอแค่คีย์ที่แปลได้ (ไม่บังคับ Groq/Cloudflare)
$('lyr').onclick = async () => {
  const s = collect();
  const list = keys.map(k => k.trim()).filter(Boolean);
  const v = C.validateKeys(list, s.recipe);
  if (v.unknown.length || !v.canTranslate) { showKeys(true); return msg(v.unknown.length ? v.errors.filter(e => e.startsWith('มี ')).join(' ') : 'ต้องมีคีย์สำหรับแปลอย่างน้อย 1 ตัว (เช่น Gemini AIza… หรือ Groq gsk_…)'); }
  keys = list; await persist(s, list);
  try {
    const [tab] = await chrome.tabs.query({ active: true, currentWindow: true });
    if (!tab || !/^https?:/.test(tab.url || '')) return msg('เปิดได้เฉพาะแท็บเว็บ (http/https)');
    await chrome.scripting.executeScript({ target: { tabId: tab.id }, files: ['subthai-core.js', 'content.js'] });
    const opts = { language: s.language, mode: s.mode, h: s.h, dual: s.dual, context: s.context, recipe: s.recipe, autoFallback: s.fallback, glossary: s.glossary, style: s.style };
    await chrome.tabs.sendMessage(tab.id, { type: 'init', opts });
    chrome.runtime.sendMessage({ type: 'lyrics', tabId: tab.id, keys: list, opts });
    window.close();
  } catch (e) { msg('เริ่มไม่ได้: ' + (e && e.message || e)); }
};
$('stop').onclick = () => { chrome.runtime.sendMessage({ type: 'stop' }); window.close(); };

load();
