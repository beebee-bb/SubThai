package com.beebee.subthai;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;

/**
 * ตัดเสียงตามช่วงพูด (VAD แบบพลังงาน) — พอร์ตมาจาก Segmenter ใน subthai-core.js
 * ป้อน PCM 16-bit mono ที่ 16 kHz ได้ทีละก้อนขนาดเท่าไรก็ได้ เรียก listener เมื่อจบประโยค
 * ไม่พึ่ง Android API จึงทดสอบบน JVM ธรรมดาได้ (ดู tests/VadTest.java)
 */
public final class Vad {
    public interface Listener {
        void onSegment(byte[] pcm16le, double startSec, double endSec, int voicedMs, String reason);
    }

    private final int sampleRate, frameMs, frameSize, minSpeechMs, maxSegMs, hangMs, shortHangMs, shortHangAfterMs, preRollFrames;
    private final double minRms;
    private final Listener listener;

    private double noise = 0.004;
    private final short[] cur;
    private int curN = 0;
    private long frameNo = 0;
    private final ArrayDeque<short[]> pre = new ArrayDeque<>();
    private ArrayList<short[]> seg = null;
    private long segStartFrame = 0;
    private int segVoiced = 0, segSilence = 0;

    public Vad(int sampleRate, Listener listener) {
        this.sampleRate = sampleRate;
        this.listener = listener;
        this.frameMs = 20;
        this.frameSize = sampleRate * frameMs / 1000;
        this.minSpeechMs = 600;        // พูดสั้นกว่านี้ถือเป็นเสียงรบกวน
        this.maxSegMs = 9000;          // ตัดแน่ ๆ ทุก 9 วินาที (เพลง/เสียงพูดต่อเนื่อง)
        this.hangMs = 700;             // เงียบนานเท่านี้ = จบประโยค
        this.shortHangMs = 300;        // ประโยคยาวแล้ว ยอมตัดเร็วขึ้น
        this.shortHangAfterMs = 4500;
        this.preRollFrames = 300 / frameMs; // เก็บเสียงก่อนเริ่มพูด 300ms กันคำแรกขาด
        this.minRms = 0.012;
        this.cur = new short[frameSize];
    }

    public void push(short[] buf, int len) {
        for (int i = 0; i < len; i++) {
            cur[curN++] = buf[i];
            if (curN == frameSize) {
                frame(Arrays.copyOf(cur, frameSize));
                curN = 0;
            }
        }
    }

    public void flush() { emit("flush"); }

    private static double rms(short[] f) {
        double s = 0;
        for (short v : f) { double x = v / 32768.0; s += x * x; }
        return Math.sqrt(s / f.length);
    }

    private void frame(short[] f) {
        long idx = frameNo++;
        double r = rms(f);
        double thr = Math.max(minRms, noise * 3);
        boolean voiced = r > thr;
        if (seg == null) {
            if (!voiced) {
                noise = Math.max(0.002, noise * 0.95 + r * 0.05);
                pre.addLast(f);
                while (pre.size() > preRollFrames) pre.removeFirst();
                return;
            }
            seg = new ArrayList<>(pre);
            segStartFrame = idx - pre.size();
            seg.add(f);
            pre.clear();
            segVoiced = 1;
            segSilence = 0;
            return;
        }
        seg.add(f);
        if (voiced) { segVoiced++; segSilence = 0; } else segSilence++;
        int durMs = seg.size() * frameMs;
        int hang = durMs >= shortHangAfterMs ? shortHangMs : hangMs;
        if (durMs >= maxSegMs) emit("max");
        else if (segSilence * frameMs >= hang) emit("silence");
    }

    private void emit(String reason) {
        ArrayList<short[]> s = seg;
        seg = null;
        if (s == null) return;
        int voicedMs = segVoiced * frameMs;
        if (voicedMs < minSpeechMs) return;
        byte[] out = new byte[s.size() * frameSize * 2];
        int p = 0;
        for (short[] f : s) for (short v : f) { out[p++] = (byte) (v & 0xff); out[p++] = (byte) ((v >> 8) & 0xff); }
        double start = segStartFrame * frameMs / 1000.0;
        double end = start + (s.size() * frameSize) / (double) sampleRate;
        listener.onSegment(out, start, end, voicedMs, reason);
    }
}
