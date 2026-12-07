import com.beebee.subthai.TranscriptFilter;
import com.beebee.subthai.Vad;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/** รัน: javac -encoding UTF-8 -d out app/src/main/java/com/beebee/subthai/{Vad,TranscriptFilter}.java tests/VadTest.java && java -cp out VadTest */
public class VadTest {
    static int fails = 0;
    static void check(boolean ok, String msg) { if (!ok) { fails++; System.out.println("FAIL: " + msg); } else System.out.println("ok:   " + msg); }

    static short[] tone(double sec, double amp, Random r) {
        short[] a = new short[(int) (16000 * sec)];
        for (int i = 0; i < a.length; i++) a[i] = (short) ((amp * Math.sin(i * 0.3) + (r.nextDouble() - 0.5) * 0.002) * 32767);
        return a;
    }

    public static void main(String[] x) {
        Random r = new Random(1);
        List<double[]> segs = new ArrayList<>();
        List<String> why = new ArrayList<>();
        Vad v = new Vad(16000, (pcm, s, e, ms, reason) -> { segs.add(new double[]{s, e, ms, pcm.length}); why.add(reason); });
        Object[] script = { tone(1, 0, r), tone(2, .3, r), tone(1.2, 0, r), tone(.2, .3, r), tone(1, 0, r), tone(12, .3, r), tone(1, 0, r) };
        for (Object o : script) { short[] a = (short[]) o; for (int i = 0; i < a.length; i += 777) v.push(java.util.Arrays.copyOfRange(a, i, Math.min(a.length, i + 777)), Math.min(777, a.length - i)); }
        v.flush();
        check(segs.size() == 3, "3 segments (speech, 9s cut, remainder), got " + segs.size());
        check(why.get(0).equals("silence") && Math.abs(segs.get(0)[0] - 0.7) < 0.1, "first segment start ~0.7s incl. preroll: " + segs.get(0)[0]);
        double d0 = segs.get(0)[1] - segs.get(0)[0];
        check(d0 > 2.2 && d0 < 3.2, "first duration 2.2-3.2s: " + d0);
        check(why.get(1).equals("max") && segs.get(1)[1] - segs.get(1)[0] <= 9.05, "second cut by max <=9s");
        check(segs.get(2)[0] >= segs.get(1)[1] - 0.05, "third starts after second ends");
        check(segs.get(0)[3] == (int) Math.round((segs.get(0)[1] - segs.get(0)[0]) * 16000) * 2, "byte length = samples*2");

        check(TranscriptFilter.hallucination("Thank you for watching!"), "hallucination: thanks for watching");
        check(TranscriptFilter.hallucination("ขอบคุณที่รับชม"), "hallucination: thai thanks");
        check(TranscriptFilter.hallucination("[Music]"), "hallucination: [Music]");
        check(TranscriptFilter.hallucination("♪"), "hallucination: note only");
        check(!TranscriptFilter.hallucination("I will always be with you."), "real sentence kept");
        check(TranscriptFilter.badSegment(.9, -1.4, 1.0), "silent segment dropped");
        check(TranscriptFilter.badSegment(.1, -.5, 3.1), "repetitive segment dropped");
        check(!TranscriptFilter.badSegment(.01, -.2, 1.1), "good segment kept");
        check(!TranscriptFilter.badSegment(Double.NaN, Double.NaN, Double.NaN), "missing fields kept");
        System.out.println(fails == 0 ? "ALL PASSED" : fails + " FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }
}
