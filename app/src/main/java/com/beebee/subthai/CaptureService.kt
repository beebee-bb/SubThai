package com.beebee.subthai

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.*
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.util.Base64
import android.os.IBinder
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import kotlin.concurrent.thread
import kotlin.math.sqrt

object Bus {
    @Volatile var active = false
    val lines = mutableListOf<Pair<String, String>>()
    @Volatile var onChange: (() -> Unit)? = null
    @Volatile var status = "พร้อมใช้งาน"
    fun add(th: String, org: String) { synchronized(lines) { lines.add(th to org); if (lines.size > 300) lines.removeAt(0) }; onChange?.invoke() }
    fun say(s: String) { status = s; onChange?.invoke() }
}

class CaptureService : Service() {
    @Volatile private var running = false
    private val pool = java.util.concurrent.ThreadPoolExecutor(1, 1, 0L, java.util.concurrent.TimeUnit.MILLISECONDS, java.util.concurrent.ArrayBlockingQueue<Runnable>(2), java.util.concurrent.ThreadPoolExecutor.DiscardOldestPolicy())
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private var projection: MediaProjection? = null
    private var overlay: SubtitleOverlay? = null
    private val cache = object : LinkedHashMap<String,String>(64, .75f, true) { override fun removeEldestEntry(e: MutableMap.MutableEntry<String,String>?) = size > 100 }
    private val contextLines = java.util.ArrayDeque<String>()
    @Volatile private var lastText = ""
    private val tick = object : Runnable { override fun run() { if (!running) return; overlay?.update(); main.postDelayed(this, 500) } }
    override fun onDestroy() { running = false; Bus.active = false; main.removeCallbacks(tick); overlay?.close(); pool.shutdownNow(); try { projection?.stop() } catch (_: Exception) {}; Bus.say("หยุดแล้ว"); super.onDestroy() }
    override fun onBind(i: Intent?): IBinder? = null

    @Suppress("DEPRECATION")
    override fun onStartCommand(i: Intent?, f: Int, s: Int): Int {
        if (i == null || i.action == "stop") { running = false; stopSelf(); return START_NOT_STICKY }
        if (running) return START_NOT_STICKY
        if (Ai.keys.isEmpty()) Ai.load(this)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("st", "SubThai", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, "st").setContentTitle("SubThai กำลังฟังเสียง").setSmallIcon(android.R.drawable.ic_btn_speak_now).build()
        startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val mp = mpm.getMediaProjection(i.getIntExtra("code", 0), i.getParcelableExtra<Intent>("data")!!)
        projection = mp
        mp.registerCallback(object : MediaProjection.Callback() { override fun onStop() { stopSelf() } }, main)
        val cfg = AudioPlaybackCaptureConfiguration.Builder(mp)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA).addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN).build()
        val fmt = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(16000).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()
        val rec = AudioRecord.Builder().setAudioPlaybackCaptureConfig(cfg).setAudioFormat(fmt).setBufferSizeInBytes(64000).build()
        running = true
        Bus.active = true
        overlay = SubtitleOverlay(this); main.post(tick)
        val pr = getSharedPreferences("p", Context.MODE_PRIVATE)
        val useAudio = pr.getBoolean("audio", true); val useOcr = pr.getBoolean("ocr", false)
        Bus.say("กำลังทำงาน… เปิดวิดีโอในแอปอื่นได้เลย")
        if (useOcr) thread { screenLoop(mp) }
        thread {
            if (useAudio) rec.startRecording()
            
            // ตัดเสียงตามช่วงพูด (Vad.java) แทนการตัดทุก 4/8 วินาที: ซับเร็วขึ้น ไม่ตัดกลางประโยค ไม่ส่งช่วงเงียบไปกินโควต้า
            val vad = Vad(16000, Vad.Listener { pcm, _, _, _, _ ->
                if (running) pool.execute { try { handle(pcm) } catch (e: Exception) { Bus.say("ผิดพลาด: " + e.message) } }
            })
            val buf = ShortArray(1600)
            while (running) {
                if (!useAudio) { Thread.sleep(500); continue }
                val n = rec.read(buf, 0, buf.size)
                if (n <= 0) { Thread.sleep(50); continue }
                vad.push(buf, n)
            }
            if (useAudio) rec.stop(); rec.release(); try { mp.stop() } catch (e: Exception) {}; Bus.say("หยุดแล้ว")
        }
        return START_NOT_STICKY
    }

    // Every ~3s: screenshot -> skip if nothing changed -> vision AI reads the burned-in subtitle and translates
    private fun screenLoop(mp: MediaProjection) {
        val dm = resources.displayMetrics
        val w = dm.widthPixels / 2; val h = dm.heightPixels / 2
        val reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        val vd = mp.createVirtualDisplay("st", w, h, dm.densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.surface, null, null)
        var last: IntArray? = null; var lastOrg = ""
        while (running) {
            Thread.sleep(3000)
            try {
                val img = reader.acquireLatestImage() ?: continue
                val pl = img.planes[0]; val pad = pl.rowStride - pl.pixelStride * w
                val full = Bitmap.createBitmap(w + pad / pl.pixelStride, h, Bitmap.Config.ARGB_8888)
                full.copyPixelsFromBuffer(pl.buffer); img.close()
                val bmp = Bitmap.createBitmap(full, 0, 0, w, h)
                val px = IntArray(4096); Bitmap.createScaledBitmap(bmp, 64, 64, true).getPixels(px, 0, 64, 0, 0, 64, 64)
                val l = last
                if (l != null && px.indices.count { Math.abs((px[it] and 255) - (l[it] and 255)) > 30 } < 12) continue
                last = px
                val bo = ByteArrayOutputStream(); bmp.compress(Bitmap.CompressFormat.JPEG, 70, bo)
                val r = Ai.shot(this, Base64.encodeToString(bo.toByteArray(), Base64.NO_WRAP)) ?: continue
                if (r.first.isNotBlank() && r.first != lastOrg) { lastOrg = r.first; if (running) Bus.add(r.second, r.first) }
            } catch (e: Exception) { Bus.say("อ่านภาพไม่ได้: " + e.message) }
        }
        try { vd.release(); reader.close() } catch (e: Exception) {}
    }

    private fun key(k: String) = getSharedPreferences("p", Context.MODE_PRIVATE).getString(k, "")!!.trim()

    private fun handle(pcm: ByteArray) {
        val keys = Ai.candidates(*Ai.order("stt")) // ตามสูตรที่เลือก (ค่าเริ่มต้น Groq ก่อน แล้ว Cloudflare เป็นตัวสำรอง)
        if(keys.isEmpty()) { Bus.say("ไม่มีคีย์ที่รองรับการถอดเสียง (ต้องมี Groq หรือ Cloudflare)"); return }
        val lang = getSharedPreferences("p", Context.MODE_PRIVATE).getString("lang", "auto") ?: "auto"
        var res: JSONObject? = null
        for(k in keys) try { res = if (Ai.provider(k) == "cf") cfWhisper(pcm, Ai.parse(k), lang, lastText) else whisper(pcm, k, lang, lastText); break } catch(e: Exception) { if(!Ai.retryable(e)) throw e; Bus.say("ถอดเสียงด้วย " + Ai.label(Ai.provider(k)) + " ไม่ได้ สลับตัวถัดไป") }
        val txt = cleanTranscript(res ?: return) ?: return
        if (txt == lastText) return
        lastText = txt
        val prefs = getSharedPreferences("p", MODE_PRIVATE)
        val useContext = prefs.getBoolean("context", true)
        val cached = if (prefs.getBoolean("cache", true) && !useContext) cache[txt] else null
        val translated = cached ?: if (useContext) {
            try { Ai.ask(this, "แปลเฉพาะประโยคสุดท้ายเป็นซับไทย ใช้บริบทก่อนหน้าเพื่อรักษาชื่อและสรรพนาม ไม่ต้องอธิบาย\nบริบท: ${contextLines.joinToString(" | ")}\nประโยค: $txt") } catch (_: Exception) { translate(txt) }
        } else translate(txt)
        if (!running) return
        if (prefs.getBoolean("cache", true) && !useContext && !translated.startsWith("(แปลไม่ได้")) cache[txt] = translated
        if (useContext) { contextLines.addLast("$txt => $translated"); while (contextLines.size > 4) contextLines.removeFirst() } else contextLines.clear()
        Bus.add(translated, txt)
    }

    // กรองช่วงเงียบ/เสียงซ้ำวน/ประโยคหลอนของ Whisper (เช่น "Thank you for watching")
    private fun cleanTranscript(res: JSONObject): String? {
        val segs = res.optJSONArray("segments")
        val parts = ArrayList<String>()
        if (segs != null && segs.length() > 0) {
            for (i in 0 until segs.length()) {
                val g = segs.getJSONObject(i)
                if (TranscriptFilter.badSegment(g.optDouble("no_speech_prob", Double.NaN), g.optDouble("avg_logprob", Double.NaN), g.optDouble("compression_ratio", Double.NaN))) continue
                parts.add(g.optString("text", "").trim())
            }
        } else parts.add(res.optString("text", "").trim())
        val t = parts.joinToString(" ").replace(Regex("\\s+"), " ").trim()
        return if (TranscriptFilter.hallucination(t)) null else t
    }

    private fun http(url: String, hdr: Map<String, String>, ct: String, body: ByteArray): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 15000; c.readTimeout = 60000
        c.setRequestProperty("Content-Type", ct); hdr.forEach { (k, v) -> c.setRequestProperty(k, v) }
        c.outputStream.use { it.write(body) }
        if (c.responseCode != 200) throw IOException("HTTP " + c.responseCode)
        return c.inputStream.bufferedReader().readText()
    }

    private fun wavHeader(pcm: ByteArray): ByteArray {
        val h = ByteArrayOutputStream()
        fun le(v: Int, n: Int) { for (x in 0 until n) h.write((v shr (8 * x)) and 255) }
        h.write("RIFF".toByteArray()); le(36 + pcm.size, 4); h.write("WAVEfmt ".toByteArray()); le(16, 4); le(1, 2); le(1, 2)
        le(16000, 4); le(32000, 4); le(2, 2); le(16, 2); h.write("data".toByteArray()); le(pcm.size, 4)
        return h.toByteArray()
    }

    // Cloudflare Workers AI Whisper: ส่งเสียง WAV เป็น base64 ใน JSON แล้วแปลงผลให้หน้าตาเหมือน verbose_json ของ Groq
    private fun cfWhisper(pcm: ByteArray, pk: Ai.ParsedKey, lang: String, prompt: String): JSONObject {
        val body = JSONObject().put("audio", Base64.encodeToString(wavHeader(pcm) + pcm, Base64.NO_WRAP))
        if (lang.isNotEmpty() && lang != "auto") body.put("language", lang)
        if (prompt.isNotEmpty()) body.put("initial_prompt", prompt.takeLast(200).replace("\r", " ").replace("\n", " "))
        val j = JSONObject(http("https://api.cloudflare.com/client/v4/accounts/${pk.account}/ai/run/@cf/openai/whisper-large-v3-turbo",
            mapOf("Authorization" to "Bearer ${pk.secret}"), "application/json", body.toString().toByteArray()))
        if (!j.optBoolean("success", true)) throw IOException("HTTP 502") // คำตอบเสีย -> ลองตัวถัดไป
        val r = j.optJSONObject("result") ?: JSONObject()
        val out = JSONObject().put("text", r.optString("text", "")).put("language", r.optJSONObject("transcription_info")?.optString("language", "") ?: "")
        r.optJSONArray("segments")?.let { out.put("segments", it) }
        return out
    }

    private fun whisper(pcm: ByteArray, k: String, lang: String, prompt: String): JSONObject {
        val h = ByteArrayOutputStream(); h.write(wavHeader(pcm))
        val b = "----ST" + System.nanoTime(); val o = ByteArrayOutputStream()
        fun f(n: String, v: String) { o.write("--$b\r\nContent-Disposition: form-data; name=\"$n\"\r\n\r\n$v\r\n".toByteArray()) }
        f("model", "whisper-large-v3-turbo"); f("response_format", "verbose_json"); f("temperature", "0")
        if (lang.isNotEmpty() && lang != "auto") f("language", lang)
        if (prompt.isNotEmpty()) f("prompt", prompt.takeLast(200).replace("\r", " ").replace("\n", " "))
        o.write("--$b\r\nContent-Disposition: form-data; name=\"file\"; filename=\"a.wav\"\r\nContent-Type: audio/wav\r\n\r\n".toByteArray())
        o.write(h.toByteArray()); o.write(pcm); o.write("\r\n--$b--\r\n".toByteArray())
        return JSONObject(http("https://api.groq.com/openai/v1/audio/transcriptions", mapOf("Authorization" to "Bearer $k"), "multipart/form-data; boundary=$b", o.toByteArray()))
    }

    private fun chat(url: String, k: String, m: String, p: String): String {
        val body = JSONObject().put("model", m).put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", p)))
        return JSONObject(http(url, mapOf("Authorization" to "Bearer $k"), "application/json", body.toString().toByteArray()))
            .getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content").trim()
    }

    private fun translate(t: String): String {
        val p = "แปลข้อความต่อไปนี้เป็นภาษาไทยแบบซับไตเติ้ลหนัง เป็นธรรมชาติ ตอบเฉพาะคำแปล ไม่ต้องอธิบาย:" + Ai.promptExtras() + "\n$t"
        return try { Ai.ask(this,p) } catch(e: Exception) {
            val why = (e.message ?: "ไม่ทราบสาเหตุ").take(90)
            try {
                val r = Ai.free(t) // สำรอง: ไม่ใช้คีย์ ให้เห็นไทยไว้ก่อน
                Bus.say("AI แปลไม่ได้ ($why) ใช้ตัวแปลสำรองแทน")
                r
            } catch (e2: Exception) {
                Bus.say("แปลไม่ได้: $why")
                "(แปลไม่ได้: $why) $t"
            }
        }
    }
}
