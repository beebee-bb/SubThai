package com.beebee.subthai

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

object Ai {
    private const val GROQ = "https://api.groq.com/openai/v1/chat/completions"
    private const val OR = "https://openrouter.ai/api/v1/chat/completions"
    private const val TYPHOON = "https://api.opentyphoon.ai/v1/chat/completions"
    private const val DEEPSEEK = "https://api.deepseek.com/chat/completions"
    // ลำดับใช้: ฟรีก่อน เสียเงินท้ายสุด (คีย์ค่ายเดียวกันใช้ตามลำดับที่ใส่)
    val CHAT_ORDER = arrayOf("typhoon", "gem", "groq", "or", "deepseek")
    val STT_ORDER = arrayOf("groq", "cf")
    // สูตร = ตัวไหนฟังเสียง (stt) ตัวไหนแปล (chat) ตัวที่เลือกใช้ก่อน ที่เหลือเป็นตัวสำรองตามลำดับเดิม (ตรงกับ core JS)
    class Recipe(val id: String, val label: String, val stt: String?, val chat: String?)
    val RECIPES = listOf(
        Recipe("auto", "อัตโนมัติ (ฟรีก่อน เสียเงินทีหลัง)", null, null),
        Recipe("free", "ฟรีทั้งสาย: Groq ฟัง + Typhoon แปล", "groq", "typhoon"),
        Recipe("groq", "Groq ทั้งสาย", "groq", "groq"),
        Recipe("gem", "Groq ฟัง + Gemini แปล", "groq", "gem"),
        Recipe("deepseek", "Groq ฟัง + DeepSeek แปล", "groq", "deepseek"),
        Recipe("cf", "Cloudflare ฟัง + Typhoon แปล", "cf", "typhoon"),
    )
    @Volatile var recipe = "auto"
    // สไตล์การแปล + คำศัพท์เฉพาะ (ตรงกับเว็บ/ส่วนขยาย)
    class Style(val id: String, val label: String, val hint: String)
    val STYLES = listOf(
        Style("sub", "ซับหนังทั่วไป", ""),
        Style("formal", "ทางการ สุภาพ", "ใช้ภาษาทางการ สุภาพ ใช้สรรพนามกลางๆ เช่น ฉัน/คุณ และลงท้ายด้วยคำสุภาพเมื่อเหมาะสม"),
        Style("casual", "ภาษาพูด เป็นกันเอง", "ใช้ภาษาพูดของคนไทยในชีวิตประจำวัน เป็นกันเอง กระชับ ไม่แข็งเป็นภาษาเขียน"),
        Style("meaning", "เอาใจความ (เนื้อเพลง)", "เน้นถ่ายทอดความหมายและอารมณ์ ไม่ต้องแปลตรงตัวทีละคำ ใช้ภาษาที่ฟังเป็นเนื้อเพลงไทยลื่นๆ"),
    )
    @Volatile var style = "sub"
    @Volatile var glossary = ""   // บรรทัดละคู่: ต้นฉบับ=คำแปล
    /** ข้อความต่อท้าย prompt จากสไตล์และคำศัพท์ (ว่างได้) */
    fun promptExtras(): String {
        val h = STYLES.firstOrNull { it.id == style }?.hint ?: ""
        val g = glossary.lines().mapNotNull { l -> val i = l.indexOf('='); if (i > 0) { val a = l.substring(0, i).trim(); val b = l.substring(i + 1).trim(); if (a.isNotEmpty() && b.isNotEmpty()) "$a = $b" else null } else null }
        return (if (g.isNotEmpty()) "\nใช้คำแปลชื่อ/คำเฉพาะตามนี้เสมอ: " + g.joinToString(", ") else "") + (if (h.isNotEmpty()) "\nสไตล์การแปล: $h" else "")
    }
    /** ลำดับค่ายตามสูตร: kind = "stt" หรือ "chat" */
    fun order(kind: String, id: String = recipe): Array<String> {
        val base = if (kind == "stt") STT_ORDER else CHAT_ORDER
        val r = RECIPES.firstOrNull { it.id == id } ?: RECIPES[0]
        val first = if (kind == "stt") r.stt else r.chat
        return if (first == null) base else arrayOf(first) + base.filter { it != first }
    }
    // คีย์เก็บถาวรใน SharedPreferences "p" (ใส่ครั้งเดียวหลังติดตั้ง) เรียก load() ตอนเปิดแอป/เริ่ม service
    @Volatile var keys: List<String> = emptyList()
    @Volatile var autoFallback = true

    fun load(c: Context) {
        val sp = c.getSharedPreferences("p", Context.MODE_PRIVATE)
        var list: List<String> = try {
            val a = JSONArray(sp.getString("keys", "[]"))
            List(a.length()) { a.getString(it) }.map { it.trim() }.filter { it.isNotEmpty() }
        } catch (e: Exception) { emptyList() }
        if (list.isEmpty()) { // ย้ายคีย์จากเวอร์ชันเก่า (ช่อง groq/gem/or) ครั้งเดียว
            val old = listOf("gem", "groq", "or").map { sp.getString(it, "")!!.trim() }.filter { it.isNotEmpty() }
            if (old.isNotEmpty()) { list = old; sp.edit().putString("keys", JSONArray(old).toString()).remove("gem").remove("groq").remove("or").apply() }
        }
        keys = list
        autoFallback = sp.getBoolean("fallback", true)
        recipe = sp.getString("recipe", "auto")!!.let { id -> if (RECIPES.any { it.id == id }) id else "auto" }
        style = sp.getString("style", "sub")!!.let { id -> if (STYLES.any { it.id == id }) id else "sub" }
        glossary = sp.getString("glossary", "")!!
    }

    fun save(c: Context) {
        c.getSharedPreferences("p", Context.MODE_PRIVATE).edit()
            .putString("keys", JSONArray(keys).toString()).putBoolean("fallback", autoFallback).putString("recipe", recipe).putString("style", style).putString("glossary", glossary).apply()
    }
    // รูปแบบคีย์: gsk_/AIza/sk-or- รู้ค่ายเอง · typhoon:คีย์ · deepseek:คีย์ · cf:ACCOUNTID(32 ตัว):TOKEN
    class ParsedKey(val provider: String, val secret: String, val account: String = "")
    private val TAGGED = Regex("^(typhoon|deepseek):(\\S+)$", RegexOption.IGNORE_CASE)
    private val CFKEY = Regex("^cf:([0-9a-fA-F]{32}):(\\S+)$", RegexOption.IGNORE_CASE)
    fun parse(raw: String): ParsedKey {
        val k = raw.trim()
        TAGGED.find(k)?.let { return ParsedKey(it.groupValues[1].lowercase(), it.groupValues[2]) }
        CFKEY.find(k)?.let { return ParsedKey("cf", it.groupValues[2], it.groupValues[1]) }
        return when { k.startsWith("gsk_") -> ParsedKey("groq", k); k.startsWith("AIza") -> ParsedKey("gem", k); k.startsWith("sk-or-") -> ParsedKey("or", k); else -> ParsedKey("unknown", k) }
    }
    fun provider(k: String) = parse(k).provider
    fun label(p: String) = when (p) { "groq" -> "Groq"; "gem" -> "Gemini"; "or" -> "OpenRouter"; "typhoon" -> "Typhoon"; "deepseek" -> "DeepSeek"; "cf" -> "Cloudflare"; else -> "?" }
    /** คืนข้อความผิดพลาดของรายการคีย์ (ว่าง = ใช้ได้) */
    fun validate(list: List<String>): List<String> {
        val ps = list.map { provider(it) }; val errs = mutableListOf<String>()
        if (ps.none { it in STT_ORDER }) errs.add("ต้องมีคีย์ Groq (gsk_…) หรือ Cloudflare (cf:ACCOUNTID:TOKEN) อย่างน้อย 1 ตัวสำหรับถอดเสียง")
        val bad = ps.count { it == "unknown" }
        if (bad > 0) errs.add("มี $bad คีย์ที่ไม่รู้จักค่าย (Typhoon ใช้ typhoon:คีย์ · DeepSeek ใช้ deepseek:คีย์ · Cloudflare ใช้ cf:ACCOUNTID:TOKEN โดย ACCOUNTID ยาว 32 ตัว)")
        return errs
    }
    fun candidates(vararg providers: String): List<String> {
        val ordered = keys.withIndex().filter { provider(it.value) in providers }
            .sortedWith(compareBy({ providers.indexOf(provider(it.value)) }, { it.index })).map { it.value }
        return if (autoFallback) ordered else ordered.take(1)
    }
    fun key(c: Context, k: String) = candidates(k).firstOrNull() ?: ""
    fun retryable(e: Exception): Boolean = e is java.net.SocketTimeoutException || e is java.net.ConnectException || e.message?.matches(Regex("HTTP (400|401|403|408|429|5[0-9][0-9])")) == true

    private fun http(url: String, hdr: Map<String, String>, body: ByteArray?): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15000; c.readTimeout = 60000
        c.setRequestProperty("User-Agent", "SubThai/1.0"); hdr.forEach { (k, v) -> c.setRequestProperty(k, v) }
        if (body != null) { c.requestMethod = "POST"; c.doOutput = true; c.setRequestProperty("Content-Type", "application/json"); c.outputStream.use { it.write(body) } }
        if (c.responseCode != 200) throw IOException("HTTP " + c.responseCode)
        return c.inputStream.bufferedReader().readText()
    }

    private fun gem(k: String, body: JSONObject): String =
        JSONObject(http("https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash-lite:generateContent", mapOf("x-goog-api-key" to k), body.toString().toByteArray()))
            .getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts").getJSONObject(0).getString("text").trim()

    private fun chatBody(url: String, k: String, body: JSONObject): String =
        JSONObject(http(url, mapOf("Authorization" to "Bearer $k"), body.toString().toByteArray()))
            .getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content").trim()

    private fun chat(url: String, k: String, model: String, p: String, noThink: Boolean = false): String {
        val body = JSONObject().put("model", model).put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", p)))
        if (noThink) body.put("thinking", JSONObject().put("type", "disabled")) // DeepSeek: ไม่ต้องคิดยาว ประหยัดโทเคน
        return chatBody(url, k, body)
    }

    // Groq ปิด llama-3.3-70b-versatile ของบัญชีฟรี/Developer ไปแล้ว (16 ส.ค. 2026) -> ใช้ gpt-oss ก่อน ตัวเก่าไว้ท้ายสุดเผื่อบัญชี Enterprise
    private val GROQ_MODELS = arrayOf("openai/gpt-oss-120b", "openai/gpt-oss-20b", "llama-3.3-70b-versatile")
    private fun groqChat(k: String, p: String): String {
        var last: Exception? = null
        for (m in GROQ_MODELS) try {
            val body = JSONObject().put("model", m).put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", p)))
            if (m.startsWith("openai/gpt-oss")) body.put("reasoning_effort", "low") // ไม่ต้องคิดยาว ตอบไวและประหยัดโควต้า
            return chatBody(GROQ, k, body)
        } catch (e: Exception) { last = e }
        throw last ?: IOException("Groq ไม่ตอบ")
    }

    // ตัวแปลสำรองที่ไม่ต้องใช้คีย์ (Google Translate แบบสาธารณะ) ใช้เมื่อทุกค่าย AI แปลไม่ได้ ให้ยังเห็นไทยเสมอ
    fun free(t: String): String {
        val j = JSONArray(http("https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=th&dt=t&q=" + URLEncoder.encode(t, "UTF-8"), emptyMap(), null))
        val segs = j.getJSONArray(0); val sb = StringBuilder()
        for (i in 0 until segs.length()) sb.append(segs.getJSONArray(i).optString(0, ""))
        val r = sb.toString().trim()
        if (r.isEmpty()) throw IOException("ตัวแปลสำรองตอบว่าง")
        return r
    }

    // ลำดับ: Typhoon -> Gemini -> Groq -> OpenRouter -> DeepSeek (ฟรีก่อน เสียเงินท้ายสุด); ข้ามตัวที่พังหรือคำตอบใช้ไม่ได้
    fun ask(c: Context, p: String, ok: (String) -> Boolean = { true }): String {
        val errs = mutableListOf<String>()
        for (k in candidates(*order("chat"))) try {
            val pk = parse(k)
            val s = when(pk.provider) {
                "gem" -> gem(pk.secret, JSONObject().put("contents", JSONArray().put(JSONObject().put("parts", JSONArray().put(JSONObject().put("text", p))))))
                "groq" -> groqChat(pk.secret, p)
                "typhoon" -> chat(TYPHOON, pk.secret, "typhoon-v2.5-30b-a3b-instruct", p)
                "deepseek" -> chat(DEEPSEEK, pk.secret, "deepseek-flash", p, noThink = true)
                else -> chat(OR, pk.secret, "meta-llama/llama-3.3-70b-instruct:free", p)
            }
            if(ok(s)) return s
            throw IOException("คำตอบใช้ไม่ได้")
        } catch(e: Exception) {
            // ทุกข้อผิดพลาดของค่ายหนึ่ง (คีย์ผิด/โมเดลไม่รู้จัก/โควต้า/ตอบแปลก) ให้ลองค่ายถัดไป และจดสาเหตุไว้บอกผู้ใช้
            val why = label(provider(k)) + ": " + (e.message ?: e.javaClass.simpleName)
            errs.add(why); Bus.say("ค่ายแปลใช้ไม่ได้ ($why) สลับตัวถัดไป")
        }
        throw IOException(if (errs.isEmpty()) "ไม่มีคีย์สำหรับแปล ใส่คีย์ Gemini / Groq / Typhoon อย่างน้อย 1 ตัว" else errs.joinToString(" · "))
    }

    fun lines(c: Context, src: List<String>): List<String> {
        val p = "แปลเนื้อเพลงต่อไปนี้เป็นภาษาไทยให้เป็นธรรมชาติ ได้ใจความ ตอบเป็น JSON array ของสตริงเท่านั้น จำนวน ${src.size} รายการเท่ากับต้นฉบับ\n" + JSONArray(src)
        var out: JSONArray? = null
        try {
            ask(c, p) {
                try { val a = JSONArray(it.substring(it.indexOf('['), it.lastIndexOf(']') + 1)); if (a.length() == src.size) { out = a; true } else false }
                catch (e: Exception) { false }
            }
        } catch (e: Exception) {
            Bus.say("AI แปลเพลงไม่ได้ (${(e.message ?: "").take(60)}) ใช้ตัวแปลสำรอง")
            return src.map { l -> if (l.isBlank()) l else try { free(l) } catch (_: Exception) { l } }
        }
        return List(src.size) { out!!.getString(it) }
    }

    // Subtitle burned into a screenshot: returns (original, thai) or null
    fun shot(c: Context, b64: String): Pair<String, String>? {
        val p = "ภาพนี้คือหน้าจอที่กำลังเล่นวิดีโอ หาซับไตเติ้ลที่ฝังอยู่ในวิดีโอ (ไม่ใช่ภาษาไทย) แล้วแปลเป็นไทย ตอบเป็น JSON เท่านั้น {\"o\":\"ข้อความต้นฉบับ\",\"t\":\"คำแปลไทย\"} ถ้าไม่มีซับภาษาต่างประเทศให้ตอบ {\"o\":\"\",\"t\":\"\"} ห้ามอ่านข้อความภาษาไทยหรือปุ่มของแอป"
        var txt: String? = null
        val g = key(c, "gem"); val q = key(c, "groq")
        if (g.isNotEmpty()) try {
            val parts = JSONArray().put(JSONObject().put("text", p)).put(JSONObject().put("inline_data", JSONObject().put("mime_type", "image/jpeg").put("data", b64)))
            txt = gem(g, JSONObject().put("contents", JSONArray().put(JSONObject().put("parts", parts))))
        } catch (e: Exception) { Bus.say("Gemini อ่านภาพไม่ได้ ลอง Groq") }
        if (txt == null && q.isNotEmpty()) try {
            val content = JSONArray().put(JSONObject().put("type", "text").put("text", p))
                .put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$b64")))
            txt = chatBody(GROQ, q, JSONObject().put("model", "meta-llama/llama-4-scout-17b-16e-instruct").put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", content))))
        } catch (e: Exception) { Bus.say("Groq อ่านภาพไม่ได้") }
        val t = txt ?: return null
        val j = JSONObject(t.substring(t.indexOf('{'), t.lastIndexOf('}') + 1))
        return j.optString("o").trim() to j.optString("t").trim()
    }

    // Lyrics from LRCLIB (free, no key)
    fun lyrics(title: String, artist: String): List<String>? {
        var t = title.replace(Regex("\\(.*?\\)|\\[.*?\\]|official|music video|\\bmv\\b|lyrics?|audio|\\bhd\\b|4k", RegexOption.IGNORE_CASE), "").replace(Regex("\\s+"), " ").trim()
        var a = artist.replace(Regex(" - Topic|VEVO", RegexOption.IGNORE_CASE), "").trim()
        if (t.contains(" - ")) { a = t.substringBefore(" - ").trim(); t = t.substringAfter(" - ").trim() }
        fun e(s: String) = URLEncoder.encode(s, "UTF-8")
        for (q in listOf("track_name=${e(t)}&artist_name=${e(a)}", "q=${e("$a $t")}", "q=${e(t)}")) {
            val arr = JSONArray(http("https://lrclib.net/api/search?$q", emptyMap(), null))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                var s = o.optString("plainLyrics", "")
                if (s.isBlank() || s == "null") s = o.optString("syncedLyrics", "").replace(Regex("(?m)^\\[.*?\\]\\s*"), "")
                if (s.isNotBlank() && s != "null") return s.lines().map { it.trim() }.filter { it.isNotEmpty() }
            }
        }
        return null
    }
}
