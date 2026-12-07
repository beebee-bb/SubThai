importScripts('subthai-core.js');
const C = SubThaiCore;
// ตัวกลางระหว่าง popup / offscreen / content script
// สถานะ "แท็บที่กำลังทำงาน" เก็บใน storage.session เพราะ service worker ถูกปิดได้ทุกเมื่อ
const setRunning = tabId => chrome.storage.session.set({ runningTab: tabId == null ? null : tabId });

chrome.runtime.onMessage.addListener(m => {
  if (m.type === 'start') start(m);
  else if (m.type === 'stop') stop();
  else if (m.type === 'lyrics') lyrics(m);
  else if (m.type === 'to-tab') chrome.tabs.sendMessage(m.tabId, m.msg).catch(() => {});
});

async function start(m) {
  const tell = text => chrome.tabs.sendMessage(m.tabId, { type: 'status', text }).catch(() => {});
  try {
    await tell('เปิดส่วนจับเสียง…');
    if (!(await chrome.offscreen.hasDocument()))
      await chrome.offscreen.createDocument({ url: 'offscreen.html', reasons: ['USER_MEDIA'], justification: 'Capture tab audio for subtitles' });
    await setRunning(m.tabId);
    // ส่วนจับเสียงอาจยังโหลดไม่เสร็จ ส่งซ้ำจนกว่าจะตอบรับ (สูงสุด ~6 วินาที)
    let ok = false;
    for (let i = 0; i < 20 && !ok; i++) {
      try { const r = await chrome.runtime.sendMessage({ target: 'offscreen', type: 'begin', streamId: m.streamId, tabId: m.tabId, keys: m.keys, opts: m.opts }); ok = !!(r && r.ok); } catch (e) {}
      if (!ok) await new Promise(r => setTimeout(r, 300));
    }
    if (!ok) throw new Error('ส่วนจับเสียงไม่ตอบ ลองปิดแล้วเปิดส่วนขยายใหม่ที่ chrome://extensions');
  } catch (e) {
    await setRunning(null);
    await tell('เริ่มไม่ได้: ' + (e && e.message || e));
  }
}

async function stop() {
  await setRunning(null);
  chrome.runtime.sendMessage({ target: 'offscreen', type: 'stop' }).catch(() => {});
}

// ปิดแท็บ = หยุดจับเสียง
chrome.tabs.onRemoved.addListener(async id => {
  const { runningTab } = await chrome.storage.session.get('runningTab');
  if (runningTab === id) stop();
});

// โหมดเพลง: หาเนื้อเพลงแบบมีเวลาจาก LRCLIB -> แปลทั้งเพลงทีเดียว -> ส่งให้แท็บแสดงตามเวลาวิดีโอ (ไม่ต้องฟังเสียง ถูกและตรงกว่า)
async function lyrics(m) {
  const tell = text => chrome.tabs.sendMessage(m.tabId, { type: 'status', text }).catch(() => {});
  const keepAlive = setInterval(() => chrome.runtime.getPlatformInfo(() => {}), 20000); // กัน service worker หลับระหว่างรอ AI
  try {
    await tell('กำลังหาเนื้อเพลง…');
    const meta = await chrome.tabs.sendMessage(m.tabId, { type: 'lyrics-meta' });
    if (!meta || !meta.title) throw new Error('อ่านชื่อเพลงจากหน้านี้ไม่ได้');
    const found = await C.findLyrics(fetch.bind(globalThis), meta, { maxDiff: 15 });
    if (!found) return void await tell('ไม่พบเนื้อเพลงแบบมีเวลาของ "' + meta.title + '" ใน LRCLIB — กด "เริ่มแปล" (ฟังเสียง) แทนได้');
    if (found.tooDifferent) return void await tell('เจอเนื้อเพลงแต่ความยาวต่างจากวิดีโอเกิน 15 วินาที (อาจเป็นเวอร์ชันอื่น/คัฟเวอร์) จึงไม่ใช้ — กด "เริ่มแปล" (ฟังเสียง) แทนได้');
    const cues = found.cues, title = found.artist + ' - ' + found.track;
    const send = final => chrome.tabs.sendMessage(m.tabId, { type: 'lyrics-cues', cues, title, final }).catch(() => {});
    await send(false);
    await tell('เจอเนื้อเพลง ' + title + ' (' + cues.length + ' บรรทัด) กำลังแปล…');
    const ai = new C.AiChain({ keys: m.keys, autoFallback: (m.opts || {}).autoFallback !== false, recipe: (m.opts || {}).recipe, onStatus: tell });
    const tr = new C.Translator(ai, { contextSize: 0, glossary: C.parseGlossary((m.opts || {}).glossary) });
    const out = await tr.batch(cues.map(c => c.o), {
      size: 40,
      onProgress: (done, total, partial) => { partial.forEach((x, i) => { if (x) cues[i].th = x; }); tell('กำลังแปลเนื้อเพลง ' + done + '/' + total); send(false); },
    });
    out.forEach((x, i) => { if (x) cues[i].th = x; });
    const bad = out.filter(x => x == null).length;
    await send(true);
    await tell(bad ? 'แปลแล้ว แต่ ' + bad + ' บรรทัดแปลไม่ได้ (แสดงต้นฉบับแทน) ตรวจคีย์' : 'แปลเนื้อเพลงเสร็จแล้ว: ' + title + ' กดเล่นวิดีโอได้เลย');
    if (!bad) await stop(); // ซับเพลงมาแล้ว ไม่ต้องจับเสียงซ้ำ
  } catch (e) {
    await tell('หาเนื้อเพลงไม่ได้: ' + (e && e.message || e));
  } finally { clearInterval(keepAlive); }
}
