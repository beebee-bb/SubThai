/* ส่วนที่แสดงบนหน้าเว็บ: แผงซับด้านล่าง + ซับทับวิดีโอ + บันทึกเป็น SRT */
(() => {
  if (window.__subthai) return; window.__subthai = 1;
  const C = SubThaiCore;
  let box, bar, list, stat, cap, opts = {}, cues = [], lyr = [], lyrIdx = -2, lyrTimer, track = [], t0 = 0, trackTimer, capTimer, hideTimer;

  const el = (tag, css, txt) => { const e = document.createElement(tag); if (css) e.style.cssText = css; if (txt != null) e.textContent = txt; return e; };
  const btn = (label, fn) => { const b = el('button', 'background:#2a0f1a;border:1px solid #6b1c34;border-radius:6px;color:#ffb5cb;cursor:pointer;font-size:12px;padding:2px 8px;margin-left:6px', label); b.onclick = fn; return b; };
  const video = () => {
    const vs = [...document.querySelectorAll('video')].filter(v => v.readyState > 0 || !v.paused);
    return vs.sort((a, b) => (b.clientWidth * b.clientHeight) - (a.clientWidth * a.clientHeight))[0] || null;
  };
  const host = () => document.fullscreenElement || document.documentElement; // เต็มจอแล้ว element นอก fullscreen จะมองไม่เห็น

  function ui() {
    const showList = opts.mode !== 'overlay';
    if (!box) {
      box = el('div', 'position:fixed;left:0;right:0;bottom:0;z-index:2147483647;background:rgba(11,4,7,.96);color:#ffcc33;font:18px/1.5 system-ui,"Noto Sans Thai",sans-serif;display:flex;flex-direction:column;border-top:2px solid #ff2d55');
      bar = el('div', 'display:flex;align-items:center;padding:3px 10px;font-size:12px;color:#b49aa3');
      stat = el('span', 'flex:1');
      bar.append(stat,
        btn('รูปแบบ', () => {
          const order = ['panel', 'both', 'overlay'];
          opts.mode = order[(order.indexOf(opts.mode) + 1) % 3];
          ui(); stat.textContent = { panel: 'แสดงแผงล่าง', both: 'แสดงแผง + ทับวิดีโอ', overlay: 'แสดงทับวิดีโอ' }[opts.mode];
        }),
        btn('บันทึก SRT', exportSrt),
        btn('ล้าง', () => { cues = []; list.textContent = ''; }),
        btn('✕', () => { box.style.display = 'none'; if (cap) cap.style.display = 'none'; }));
      list = el('div', 'flex:1;overflow-y:auto;padding:4px 14px');
      box.append(bar, list);
      document.documentElement.appendChild(box);
      document.addEventListener('fullscreenchange', () => { if (cap) host().appendChild(cap); });
    }
    box.style.display = 'flex';
    box.style.height = showList ? (opts.h || 35) + 'vh' : 'auto';
    list.style.display = showList ? 'block' : 'none';
    const wantCap = opts.mode === 'overlay' || opts.mode === 'both';
    if (wantCap && !cap) {
      cap = el('div', 'position:fixed;z-index:2147483646;pointer-events:none;text-align:center;max-width:90vw;display:none');
      host().appendChild(cap);
      capTimer = setInterval(place, 400);
    }
    if (cap) { cap.dataset.on = wantCap ? '1' : ''; if (!wantCap) cap.style.display = 'none'; }
  }

  // วางซับทับล่างของ <video> ที่ใหญ่ที่สุด
  function place() {
    if (!cap || !cap.dataset.on) return;
    const v = video();
    if (!v) return;
    if (cap.parentNode !== host()) host().appendChild(cap);
    const r = v.getBoundingClientRect();
    cap.style.left = (r.left + r.width / 2) + 'px';
    cap.style.transform = 'translateX(-50%)';
    cap.style.bottom = Math.max(8, window.innerHeight - r.bottom + r.height * 0.08) + 'px';
    cap.style.fontSize = Math.max(16, Math.min(34, r.width / 28)) + 'px';
  }

  function showCaption(th, org) {
    if (!cap || !cap.dataset.on) return;
    cap.textContent = '';
    const a = el('div', 'color:#ffcc33;font-weight:700;text-shadow:0 0 4px #000,0 0 8px #000,2px 2px 2px #000;background:rgba(0,0,0,.45);padding:2px 10px;border-radius:8px;display:inline-block', th);
    cap.append(a);
    if (opts.dual && org) cap.append(el('div', 'font-size:.6em;color:#e8e0e3;text-shadow:0 0 4px #000,1px 1px 2px #000', org));
    cap.style.display = 'block'; place();
    clearTimeout(hideTimer); hideTimer = setTimeout(() => { cap.style.display = 'none'; }, 7000);
  }

  // ---- จับคู่เวลาเสียง (วินาทีนับจาก ready) กับ video.currentTime เพื่อให้ SRT ตรงเวลา
  function startTrack() {
    t0 = performance.now(); track = [];
    clearInterval(trackTimer);
    trackTimer = setInterval(() => {
      const v = video(); if (!v) return;
      track.push([(performance.now() - t0) / 1000, v.currentTime, v.paused ? 0 : v.playbackRate]);
      if (track.length > 40000) track.splice(0, 5000);
    }, 250);
  }
  function videoTimeAt(x) {
    if (!track.length) return x;
    let lo = 0, hi = track.length - 1;
    while (lo < hi) { const mid = (lo + hi + 1) >> 1; if (track[mid][0] <= x) lo = mid; else hi = mid - 1; }
    const [e, vt, rate] = track[lo];
    return Math.max(0, vt + (x - e) * rate);
  }

  function exportSrt() {
    if (!cues.length) { stat.textContent = 'ยังไม่มีซับให้บันทึก'; return; }
    const sorted = cues.map(c => ({ ...c })).sort((a, b) => a.start - b.start);
    sorted.forEach((c, i) => { // ไม่ให้เวลาซ้อนกับบรรทัดถัดไป
      const n = sorted[i + 1];
      if (n && c.end > n.start - 0.02) c.end = Math.max(c.start + 0.3, n.start - 0.02);
    });
    const text = C.toSrt(sorted, { bilingual: !!opts.dual });
    const a = el('a'); a.href = URL.createObjectURL(new Blob(['﻿' + text], { type: 'text/plain;charset=utf-8' }));
    a.download = (document.title.replace(/[^\p{L}\p{N} _-]/gu, '').trim().slice(0, 60) || 'subthai') + '.th.srt';
    document.body.appendChild(a); a.click(); a.remove(); setTimeout(() => URL.revokeObjectURL(a.href), 5000);
    stat.textContent = 'บันทึก ' + sorted.length + ' บรรทัดแล้ว';
  }

  // ---- โหมดเพลง: แสดงเนื้อเพลงที่แปลไว้ตามเวลาวิดีโอ
  function pageMeta() {
    const v = video();
    const title = document.title.replace(/^\(\d+\)\s*/, '').replace(/\s*-\s*YouTube$/, '').trim();
    const ch = document.querySelector('ytd-watch-metadata ytd-channel-name a, #owner ytd-channel-name a');
    return { title, author: ch ? ch.textContent.trim() : '', duration: v && isFinite(v.duration) ? v.duration : 0 };
  }
  function drawLyrics() {
    list.textContent = '';
    lyr.forEach((c, i) => {
      const d = el('div', 'margin-bottom:10px;opacity:.55'); d.dataset.i = i;
      d.append(el('div', '', c.th || c.o));
      if (c.th && opts.dual !== false) d.append(el('div', 'font-size:13px;color:#9a8a90', c.o));
      list.append(d);
    });
    lyrIdx = -2;
  }
  function tickLyrics() {
    const v = video(); if (!v || !lyr.length) return;
    const t = v.currentTime; let i = -1;
    for (let k = 0; k < lyr.length; k++) { if (lyr[k].start <= t) i = k; else break; }
    if (i >= 0 && t >= lyr[i].end && i === lyr.length - 1) i = -1;
    if (i === lyrIdx) return;
    lyrIdx = i;
    [...list.children].forEach(d => { d.style.opacity = +d.dataset.i === i ? '1' : '.55'; });
    const cur = i >= 0 && list.children[i];
    if (cur) list.scrollTop = Math.max(0, cur.offsetTop - list.clientHeight / 2);
    if (i >= 0) showCaption(lyr[i].th || lyr[i].o, lyr[i].th ? lyr[i].o : ''); else if (cap) cap.style.display = 'none';
  }

  chrome.runtime.onMessage.addListener((m, _sender, reply) => {
    if (m.type === 'lyrics-meta') { reply(pageMeta()); return; }
    if (m.type === 'lyrics-cues' && list) {
      lyr = m.cues; cues = lyr; drawLyrics();
      clearInterval(lyrTimer); lyrTimer = setInterval(tickLyrics, 250);
      return;
    }
    if (m.type === 'init') { opts = { mode: 'panel', h: 35, dual: true, ...m.opts }; ui(); stat.textContent = 'กำลังเริ่ม…'; }
    else if (m.type === 'ready') startTrack();
    else if (m.type === 'status' && stat) stat.textContent = m.text;
    else if (m.type === 'line' && list) {
      const s = videoTimeAt(m.startSec), e = Math.max(videoTimeAt(m.endSec), s + 1);
      cues.push({ start: Math.max(0, s - 0.1), end: e, o: m.org, th: m.th });
      const near = list.scrollTop + list.clientHeight >= list.scrollHeight - 60;
      const d = el('div', 'margin-bottom:10px');
      d.append(el('div', '', m.th));
      if (opts.dual !== false) d.append(el('div', 'font-size:13px;color:#9a8a90', m.org));
      list.append(d); if (near) list.scrollTop = list.scrollHeight;
      showCaption(m.th, m.org);
    }
  });
})();
