package com.beebee.subthai;

import java.util.regex.Pattern;

/** กรองข้อความหลอนของ Whisper (พอร์ตจาก filterTranscript ใน subthai-core.js) */
public final class TranscriptFilter {
    private TranscriptFilter() {}

    private static final int F = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
    private static final Pattern[] BAD = {
        Pattern.compile("thank(s| you)( so much)?( very much)? for (watching|listening)", F),
        Pattern.compile("please (like|subscribe)|subscribe to (my|the|our) channel|don'?t forget to subscribe", F),
        Pattern.compile("^\\W*(you|bye|bye\\.?bye|thanks|thank you|okay|ok|hmm+|uh+|um+)\\W*$", F),
        Pattern.compile("amara\\.org|subtitles? (by|made by)|captions? by", F),
        Pattern.compile("ขอบคุณ(ที่|ค่ะ|ครับ)?\\s*(รับชม|ติดตาม)|ซับไตเติ้ลโดย|แปลโดย|สนับสนุนโดย"),
        Pattern.compile("^[\\s♪♫\\[\\(]*(music|applause|laughter|silence|เพลง|ดนตรี)[\\s\\]\\)♪♫]*$", F),
        Pattern.compile("^[\\s♪♫.\\-–—]*$"),
    };

    /** true = ทิ้งทั้งประโยค (ใช้กับ text ที่ trim แล้ว) */
    public static boolean hallucination(String t) {
        if (t == null || t.trim().length() < 2) return true;
        for (Pattern p : BAD) if (p.matcher(t).find()) return true;
        return false;
    }

    /** true = segment นี้น่าจะเป็นความเงียบ/เสียงซ้ำวน ให้ทิ้ง (ค่าที่ไม่มีให้ส่ง Double.NaN) */
    public static boolean badSegment(double noSpeechProb, double avgLogprob, double compressionRatio) {
        if (!Double.isNaN(noSpeechProb) && !Double.isNaN(avgLogprob) && noSpeechProb > 0.6 && avgLogprob < -1.0) return true;
        if (!Double.isNaN(compressionRatio) && compressionRatio > 2.4) return true;
        return !Double.isNaN(avgLogprob) && avgLogprob < -1.8;
    }
}
