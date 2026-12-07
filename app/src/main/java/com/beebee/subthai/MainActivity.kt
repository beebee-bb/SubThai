package com.beebee.subthai

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.provider.Settings
import kotlin.concurrent.thread
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.*

class MainActivity : Activity() {
    private lateinit var log: TextView
    private lateinit var st: TextView
    private lateinit var updBtn: Button
    private var updUrl = "https://github.com/" + BuildConfig.REPO + "/releases/latest/download/SubThai.apk"
    /** เช็กรุ่นล่าสุดจาก GitHub Releases (แท็ก build-N เทียบกับเลขรอบบิลด์ของแอปนี้) manual = กดเช็กเอง จะบอกผลทุกกรณี */
    private fun checkUpdate(manual: Boolean) {
        Thread {
            try {
                val c = java.net.URL("https://api.github.com/repos/" + BuildConfig.REPO + "/releases/latest").openConnection() as java.net.HttpURLConnection
                c.connectTimeout = 8000; c.readTimeout = 8000; c.setRequestProperty("Accept", "application/vnd.github+json"); c.setRequestProperty("User-Agent", "SubThai-app")
                if (c.responseCode != 200) throw RuntimeException("HTTP " + c.responseCode)
                val tag = org.json.JSONObject(c.inputStream.bufferedReader().readText()).optString("tag_name")
                val n = Regex("(\\d+)$").find(tag)?.value?.toIntOrNull() ?: 0
                runOnUiThread {
                    if (BuildConfig.BUILD_NO in 1 until n) {
                        updBtn.text = "⬆ มีรุ่นใหม่ $tag (ตอนนี้ build-${BuildConfig.BUILD_NO}) แตะเพื่ออัปเดต"; updBtn.visibility = View.VISIBLE
                        petSay("มีรุ่นใหม่แล้วนะ แตะแถบด้านบนเพื่ออัปเดต ✦", "wave", 4500)
                    } else if (manual) Bus.say(if (BuildConfig.BUILD_NO == 0) "รุ่นนี้บิลด์ในเครื่อง รุ่นล่าสุดบน GitHub คือ $tag" else "เป็นรุ่นล่าสุดแล้ว (build-${BuildConfig.BUILD_NO})")
                }
            } catch (e: Exception) { if (manual) runOnUiThread { Bus.say("เช็กอัปเดตไม่ได้ (ต้องต่อเน็ต และ repo ต้องเป็น Public): " + (e.message ?: "")) } }
        }.start()
    }
    private lateinit var sv: ScrollView
    private lateinit var mascot: View          // กรอบน้องมาสคอต (รูป + กล่องคำพูด) ใช้ซ่อน/แสดง
    private lateinit var pet: ImageView
    private lateinit var bubble: TextView
    private val ui = android.os.Handler(android.os.Looper.getMainLooper())
    private var lastSay = ""
    // น้องมาสคอตจาก MangaThai: สติกเกอร์ตามอารมณ์ + กล่องคำพูด (แตะเพื่อให้พูด)
    private val talk = listOf("กด เริ่มแปล แล้วเปิด YouTube ได้เลยนะ ✦", "ใส่คีย์สำรองไว้หลายอัน โควต้าจะได้ไม่หมดกลางทาง", "ซับช้ากว่าเสียงนิดหน่อย เป็นเรื่องปกตินะ", "เป็นเพลง? ใช้ปุ่ม หาเนื้อเพลง จะตรงกว่านะ")
    private val stickers = mapOf("idle" to R.drawable.sticker_06, "happy" to R.drawable.sticker_07, "error" to R.drawable.sticker_08, "thinking" to R.drawable.sticker_10,
        "reading" to R.drawable.sticker_11, "sleep" to R.drawable.sticker_22, "loading" to R.drawable.sticker_24, "success" to R.drawable.sticker_25,
        "wave" to R.drawable.sticker_01, "shy" to R.drawable.sticker_05, "surprise" to R.drawable.sticker_04, "cheer" to R.drawable.sticker_16, "laugh" to R.drawable.sticker_26,
        "love" to R.drawable.sticker_35, "cry" to R.drawable.sticker_39, "sad" to R.drawable.sticker_29, "dizzy" to R.drawable.sticker_38, "cat" to R.drawable.sticker_20)
    private val clickStates = listOf("happy", "wave", "cheer", "laugh", "shy", "love", "cat")
    private var clicks = mutableListOf<Long>()
    private val hideBubble = Runnable { if (::bubble.isInitialized) bubble.visibility = View.GONE }
    private val backToIdle = Runnable { if (::pet.isInitialized) petState(if (Bus.active) "reading" else "idle") }
    private fun petState(state: String) {
        pet.setImageResource(stickers[state] ?: R.drawable.sticker_06)
        if (state == "happy" || state == "success") pet.animate().translationY(-dp(10).toFloat()).setDuration(180).withEndAction { pet.animate().translationY(0f).setDuration(220).start() }.start()
    }
    private fun petSay(text: String, state: String? = null, ms: Long = 3500) {
        bubble.text = text; bubble.visibility = View.VISIBLE
        ui.removeCallbacks(hideBubble); ui.postDelayed(hideBubble, ms)
        if (state != null) { petState(state); ui.removeCallbacks(backToIdle); ui.postDelayed(backToIdle, ms) }
    }
    private lateinit var headerView: TextView
    private lateinit var extras: LinearLayout
    private lateinit var controls: LinearLayout
    private lateinit var settingsPanel: ScrollView
    private var compact = false
    private fun skin(v: View, hot: Boolean = false) { v.background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TL_BR, intArrayOf(Color.parseColor(if(hot) "#A71037" else "#401423"), Color.parseColor("#170B10"))).apply { cornerRadius = dp(14).toFloat(); setStroke(dp(1), Color.parseColor("#A83B58")) } }
    private fun adapt() { if (!::mascot.isInitialized) return; val small = compact || resources.configuration.screenHeightDp < 430; mascot.visibility = if(small || !getSharedPreferences("p", MODE_PRIVATE).getBoolean("mascot", true)) View.GONE else View.VISIBLE; headerView.textSize = if(small) 17f else 30f; extras.visibility = if(small) View.GONE else View.VISIBLE; if(small) settingsPanel.visibility = View.GONE }
    override fun onConfigurationChanged(c: android.content.res.Configuration) { super.onConfigurationChanged(c); adapt() }
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val sp = getSharedPreferences("p", Context.MODE_PRIVATE)
        // เช็กอัปเดตอัตโนมัติตอนเปิดแอป (เงียบ ๆ ถ้าเป็นรุ่นล่าสุดอยู่แล้ว)
        window.decorView.post { checkUpdate(false) }
        Ai.load(this) // คีย์เก็บถาวร ใส่ครั้งเดียวหลังติดตั้ง
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.parseColor("#0B0407")); setPadding(dp(10), dp(10), dp(10), dp(10)) }
        val header = TextView(this).apply { text = "SubThai  •  LIVE"; textSize = 30f; setTextColor(Color.parseColor("#FF2D55")); gravity = android.view.Gravity.CENTER; setPadding(0, dp(12), 0, dp(8)) }
        headerView = header
        root.addView(header)
        val icon = ImageView(this).apply { setImageResource(R.drawable.sticker_06); scaleType = ImageView.ScaleType.FIT_CENTER }
        pet = icon
        val bub = TextView(this).apply {
            visibility = View.GONE; setTextColor(Color.WHITE); textSize = 13f; maxWidth = dp(240); setPadding(dp(12), dp(8), dp(12), dp(8))
            background = android.graphics.drawable.GradientDrawable().apply { setColor(Color.parseColor("#F2160D12")); cornerRadius = dp(16).toFloat(); setStroke(dp(2), Color.parseColor("#FFB3C4")) }
        }
        bubble = bub
        val frame = FrameLayout(this)
        frame.addView(icon, FrameLayout.LayoutParams(-1, -1))
        frame.addView(bub, FrameLayout.LayoutParams(-2, -2, android.view.Gravity.TOP or android.view.Gravity.END))
        icon.setOnClickListener {
            val now = System.currentTimeMillis(); clicks.removeAll { now - it > 3000 }; clicks.add(now)
            if (clicks.size >= 5) { clicks.clear(); petSay("ว้าย~ แตะรัวๆ น้องเวียนหัวแล้วนะ!", "dizzy", 2500) } else petSay(talk.random(), clickStates.random(), 3000)
        }
        mascot = frame
        updBtn = Button(this).apply {
            visibility = View.GONE; setTextColor(Color.WHITE); isAllCaps = false
            background = android.graphics.drawable.GradientDrawable().apply { setColor(Color.parseColor("#B0123A")); cornerRadius = dp(14).toFloat(); setStroke(dp(2), Color.parseColor("#FFB3C4")) }
            setOnClickListener { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(updUrl))) }
        }
        root.addView(updBtn, 0, LinearLayout.LayoutParams(-1, -2))
        root.addView(frame, LinearLayout.LayoutParams(-1, dp(180)))
        val settings = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        root.addView(Button(this).apply { text = "ตั้งค่า API และซับ"; setOnClickListener { settings.visibility = if (settings.visibility == View.VISIBLE) View.GONE else View.VISIBLE } })
        val settingsScroll = ScrollView(this).apply { addView(settings) }
        root.addView(settingsScroll, LinearLayout.LayoutParams(-1, dp(0)).apply { height = -2 })
        settingsScroll.layoutParams.height = dp(240)
        settingsPanel = settingsScroll
        settingsScroll.visibility = View.GONE
        settings.visibility = View.VISIBLE
        if (Ai.keys.isEmpty()) settingsScroll.visibility = View.VISIBLE // ครั้งแรก: เปิดหน้าใส่คีย์ให้เลย
        (root.getChildAt(2) as Button).setOnClickListener { settingsScroll.visibility = if (settingsScroll.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
        settings.addView(TextView(this).apply { text = "✦ AI Sanctuary — Multi API Key"; textSize = 19f; setTextColor(Color.parseColor("#FFB5CB")) })
        settings.addView(TextView(this).apply { text = "กรอกคีย์ตามลำดับที่ต้องการใช้"; setTextColor(Color.WHITE) })
        val keyBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }; settings.addView(keyBox)
        val drafts = Ai.keys.toMutableList().apply { while(size < 3) add("") }
        val editors = mutableListOf<EditText>()
        fun sync() { editors.forEachIndexed { i, e -> drafts[i] = e.text.toString() } }
        fun drawKeys() {
            keyBox.removeAllViews(); editors.clear()
            drafts.forEachIndexed { i, value ->
                val line = LinearLayout(this).apply { gravity = android.view.Gravity.CENTER_VERTICAL }
                line.addView(TextView(this).apply { text = "${i+1} "; setTextColor(Color.WHITE) })
                val e = EditText(this).apply { hint = "API Key ${i+1}"; setText(value); setTextColor(Color.WHITE); setHintTextColor(Color.GRAY); textSize = 13f; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD; importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO; isSaveEnabled = false }
                editors.add(e); line.addView(e, LinearLayout.LayoutParams(0,-2,1f))
                fun action(label: String, f: () -> Unit) { line.addView(Button(this).apply { text = label; minWidth = 0; minimumWidth = 0; setPadding(dp(5),0,dp(5),0); setOnClickListener { f() } }) }
                action("ดู") { e.transformationMethod = if(e.transformationMethod == null) android.text.method.PasswordTransformationMethod.getInstance() else null; e.setSelection(e.text.length) }
                action("↑") { if(i>0) { sync(); java.util.Collections.swap(drafts,i,i-1); drawKeys() } }
                action("×") { sync(); drafts.removeAt(i); if(drafts.isEmpty()) drafts.add(""); drawKeys() }
                keyBox.addView(line)
            }
        }
        drawKeys()
        settings.addView(Button(this).apply { text = "+ เพิ่มช่อง API Key"; setOnClickListener { sync(); drafts.add(""); drawKeys() } })
        settings.addView(Button(this).apply { text = "บันทึกคีย์"; setOnClickListener {
            sync(); Ai.keys = drafts.map { it.trim() }.filter { it.isNotEmpty() }; Ai.save(this@MainActivity)
            val errs = Ai.validate(Ai.keys)
            Bus.say(if (errs.isNotEmpty()) "บันทึกแล้ว แต่ " + errs.joinToString(" · ") else "บันทึกแล้ว ${Ai.keys.size} คีย์ ไม่ต้องใส่อีก")
        } })
        settings.addView(TextView(this).apply { text = "สูตร (ใครฟัง ใครแปล)"; setTextColor(Color.WHITE) })
        settings.addView(Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, Ai.RECIPES.map { it.label })
            setSelection(Ai.RECIPES.indexOfFirst { it.id == Ai.recipe }.coerceAtLeast(0))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    val r = Ai.RECIPES[pos]; if (r.id == Ai.recipe) return
                    Ai.recipe = r.id; Ai.save(this@MainActivity)
                    val miss = listOfNotNull(r.stt, r.chat).filter { pr -> Ai.keys.none { Ai.provider(it) == pr } }
                    if (miss.isNotEmpty()) Bus.say("สูตรนี้ต้องมีคีย์ " + miss.joinToString(", ") { Ai.label(it) } + " ตอนนี้ใช้ตัวสำรองแทน")
                }
                override fun onNothingSelected(p: AdapterView<*>?) {}
            }
        })
        settings.addView(TextView(this).apply { text = "สไตล์การแปล"; setTextColor(Color.WHITE) })
        settings.addView(Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, Ai.STYLES.map { it.label })
            setSelection(Ai.STYLES.indexOfFirst { it.id == Ai.style }.coerceAtLeast(0))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    val st = Ai.STYLES[pos]; if (st.id == Ai.style) return
                    Ai.style = st.id; Ai.save(this@MainActivity)
                }
                override fun onNothingSelected(p: AdapterView<*>?) {}
            }
        })
        settings.addView(TextView(this).apply { text = "คำศัพท์เฉพาะ (บรรทัดละ 1 คำ: ต้นฉบับ=คำแปล)"; setTextColor(Color.WHITE) })
        settings.addView(EditText(this).apply {
            setText(Ai.glossary); hint = "Sakura=ซากุระ"; setTextColor(Color.WHITE); setHintTextColor(Color.GRAY); minLines = 2; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            addTextChangedListener(object : android.text.TextWatcher {
                override fun afterTextChanged(e: android.text.Editable?) { Ai.glossary = e?.toString() ?: ""; Ai.save(this@MainActivity) }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        })
        settings.addView(TextView(this).apply { text = "รุ่นของแอป: " + (if (BuildConfig.BUILD_NO > 0) "build-${BuildConfig.BUILD_NO}" else "บิลด์ในเครื่อง"); setTextColor(Color.parseColor("#B49AA3")) })
        settings.addView(Button(this).apply { text = "เช็กอัปเดต"; setOnClickListener { Bus.say("กำลังเช็กรุ่นล่าสุด…"); checkUpdate(true) } })
        settings.addView(Switch(this).apply { text = "สลับคีย์อัตโนมัติ"; setTextColor(Color.WHITE); isChecked = Ai.autoFallback; setOnCheckedChangeListener { _, v -> Ai.autoFallback = v; Ai.save(this@MainActivity) } })
        settings.addView(TextView(this).apply { text = "ใส่ครั้งเดียว • เก็บในเครื่องนี้ • ใส่กี่ตัวก็ได้ ใช้ตัวฟรีก่อน • ต้องมี Groq (gsk_…) หรือ Cloudflare (cf:ACCOUNTID:TOKEN) • Typhoon ใช้ typhoon:คีย์ • DeepSeek ใช้ deepseek:คีย์"; setTextColor(Color.LTGRAY) })
        val row = LinearLayout(this)
        val go = Button(this).apply { text = "เริ่มแปล"; setOnClickListener {
            sync(); val l = drafts.map { it.trim() }.filter { it.isNotEmpty() }
            if (l != Ai.keys) { Ai.keys = l; Ai.save(this@MainActivity) }
            start()
        } }
        val stop = Button(this).apply { text = "หยุด"; setOnClickListener { startService(Intent(this@MainActivity, CaptureService::class.java).setAction("stop")) } }
        row.addView(go, LinearLayout.LayoutParams(0, -2, 1f)); row.addView(stop, LinearLayout.LayoutParams(0, -2, 1f))
        controls = row
        skin(go, true); skin(stop)
        root.addView(row)
        root.addView(Button(this).apply { text = "▥ โหมดซับอย่างเดียว"; skin(this); setOnClickListener { compact = !compact; adapt() } })
        val ca = CheckBox(this).apply { text = "ฟังเสียง"; isChecked = sp.getBoolean("audio", true); setTextColor(Color.WHITE) }
        val co = CheckBox(this).apply { text = "อ่านซับจากภาพ (ใช้โควต้า Gemini/Groq)"; isChecked = sp.getBoolean("ocr", false); setTextColor(Color.WHITE) }
        ca.setOnCheckedChangeListener { _, v -> sp.edit().putBoolean("audio", v).apply() }
        co.setOnCheckedChangeListener { _, v -> sp.edit().putBoolean("ocr", v).apply() }
        val ly = Button(this).apply { text = "หาเนื้อเพลงที่กำลังเล่น"; setOnClickListener { lyrics() } }
        extras = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; addView(ca); addView(co); addView(ly) }; skin(ly); root.addView(extras)
        fun toggle(key: String, title: String, initial: Boolean) {
            settings.addView(Switch(this).apply { text = title; setTextColor(Color.WHITE); isChecked = sp.getBoolean(key, initial); setOnCheckedChangeListener { _, v -> sp.edit().putBoolean(key, v).apply(); refresh(); adapt(); if (key == "overlay" && v && !Settings.canDrawOverlays(this@MainActivity)) startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:$packageName"))) } })
        }
        toggle("mascot", "แสดงมาสคอต", true)
        val langs = listOf("auto" to "ตรวจจับอัตโนมัติ", "en" to "English", "ja" to "日本語", "ko" to "한국어", "zh" to "中文", "es" to "Español", "fr" to "Français", "id" to "Indonesia", "vi" to "Tiếng Việt")
        settings.addView(TextView(this).apply { text = "ภาษาในเสียง"; setTextColor(Color.WHITE) })
        settings.addView(Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, langs.map { it.second })
            setSelection(langs.indexOfFirst { it.first == sp.getString("lang", "auto") }.coerceAtLeast(0))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) { sp.edit().putString("lang", langs[pos].first).apply() }
                override fun onNothingSelected(p: AdapterView<*>?) {}
            }
        })
        toggle("context", "จดจำบริบทบทสนทนา", true)
        toggle("cache", "จำคำแปลในเซสชัน", true)
        toggle("dual", "แสดงสองภาษา", true)
        toggle("overlay", "ซับลอยเหนือแอปอื่น", false)
        settings.addView(TextView(this).apply { text = "ขนาดซับ"; setTextColor(Color.WHITE) })
        settings.addView(SeekBar(this).apply { max = 24; progress = sp.getInt("font", 20)-14; setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener { override fun onProgressChanged(b: SeekBar?, v: Int, u: Boolean) { sp.edit().putInt("font", v+14).apply(); refresh() }; override fun onStartTrackingTouch(b: SeekBar?) {}; override fun onStopTrackingTouch(b: SeekBar?) {} }) })
        root.addView(TextView(this).apply { text = "เสียง/ภาพอาจถูกส่งไปยัง AI ภายนอกเมื่อเริ่มแปล • เปลี่ยนแหล่งเสียง/ภาพแล้วเริ่มใหม่"; textSize = 11f; setTextColor(Color.LTGRAY) })
        st = TextView(this).apply { setTextColor(Color.GRAY); textSize = 12f }
        root.addView(st)
        log = TextView(this).apply { setTextColor(Color.parseColor("#ffcc33")); textSize = 18f; setPadding(0, dp(8), 0, dp(8)) }
        sv = ScrollView(this).apply { addView(log) }
        root.addView(sv, LinearLayout.LayoutParams(-1, 0, 1f))
        skin(root.getChildAt(2)); skin(log)
        setContentView(root)
        adapt()
        Bus.onChange = { runOnUiThread { refresh() } }
        refresh()
    }

    override fun onDestroy() { Bus.onChange = null; super.onDestroy() }

    private fun lyrics() {
        val on = Settings.Secure.getString(contentResolver, "enabled_notification_listeners")?.contains(packageName) == true
        if (!on) { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)); Bus.say("เปิดสิทธิ์ 'การเข้าถึงการแจ้งเตือน' ให้ SubThai แล้วกลับมากดใหม่"); return }
        thread {
            try {
                val ss = getSystemService(MediaSessionManager::class.java).getActiveSessions(ComponentName(this, MediaWatcher::class.java))
                val md = (ss.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: ss.firstOrNull())?.metadata
                val title = md?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: ""
                val artist = md?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: ""
                if (title.isEmpty()) { Bus.say("ไม่พบเพลงที่กำลังเล่น"); return@thread }
                Bus.say("กำลังหาเนื้อเพลง: $title")
                val ls = Ai.lyrics(title, artist)
                if (ls == null) { Bus.say("ไม่พบเนื้อเพลงใน LRCLIB"); return@thread }
                Bus.add("♪ $title", artist)
                ls.chunked(40).forEachIndexed { i, part ->
                    Bus.say("กำลังแปลเนื้อเพลง ${minOf(i * 40 + 40, ls.size)}/${ls.size}")
                    val th = Ai.lines(this, part)
                    part.indices.forEach { Bus.add(th[it], part[it]) }
                }
                Bus.say("แปลเนื้อเพลงเสร็จแล้ว")
            } catch (e: Exception) { Bus.say("ผิดพลาด: " + e.message) }
        }
    }

    private fun refresh() {
        val atEnd = sv.scrollY + sv.height >= log.height - dp(80)
        st.text = Bus.status
        if (::pet.isInitialized && Bus.status != lastSay) { // น้องพูดตามสถานะ + เปลี่ยนท่า
            lastSay = Bus.status; val t = Bus.status
            val state = when {
                Regex("ผิดพลาด|ไม่ได้|ไม่พบ|ตรวจคีย์").containsMatchIn(t) -> listOf("error", "cry", "sad").random()
                Regex("เสร็จ|บันทึก|สำเร็จ").containsMatchIn(t) -> "success"
                t.startsWith("กำลัง") -> "thinking"
                else -> null
            }
            if (t != "พร้อมใช้งาน") petSay(t.take(60), state)
        }
        val prefs = getSharedPreferences("p", MODE_PRIVATE); log.textSize = prefs.getInt("font",20).toFloat()
        synchronized(Bus.lines) { log.text = (if(compact || resources.configuration.screenHeightDp < 430) Bus.lines.takeLast(1) else Bus.lines).joinToString("\n\n") { it.first + if (prefs.getBoolean("dual", true)) "\n  (${it.second})" else "" } }
        if (atEnd) sv.post { sv.fullScroll(View.FOCUS_DOWN) }
    }

    private fun start() {
        if (Bus.active) { Bus.say("กำลังแปลอยู่ กรุณาหยุดก่อน"); return }
        if (Ai.candidates(*Ai.STT_ORDER).isEmpty()) { Bus.say("ใส่คีย์ Groq (gsk_…) หรือ Cloudflare (cf:ACCOUNTID:TOKEN) ก่อน เพื่อใช้ถอดเสียง"); settingsPanel.visibility = View.VISIBLE; return }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS), 1); return
        }
        startActivityForResult(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent(), 9)
    }

    override fun onRequestPermissionsResult(c: Int, p: Array<out String>, r: IntArray) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) start()
        else Bus.say("ต้องอนุญาตไมโครโฟน/เสียง")
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(c: Int, r: Int, d: Intent?) {
        if (c == 9 && r == RESULT_OK && d != null)
            startForegroundService(Intent(this, CaptureService::class.java).putExtra("code", r).putExtra("data", d))
        else Bus.say("ไม่ได้รับอนุญาตจับเสียง")
    }
}
