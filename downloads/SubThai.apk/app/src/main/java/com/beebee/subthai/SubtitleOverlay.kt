package com.beebee.subthai

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.TextView

class SubtitleOverlay(private val c: Context) {
    private val wm = c.getSystemService(WindowManager::class.java)
    private val prefs = c.getSharedPreferences("p", Context.MODE_PRIVATE)
    private var view: TextView? = null
    private val lp = WindowManager.LayoutParams(-2, -2, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL, PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.START; x = 24; y = 200 }
    fun update() {
        if (!prefs.getBoolean("overlay", false) || !Settings.canDrawOverlays(c)) { close(); return }
        val line = synchronized(Bus.lines) { Bus.lines.lastOrNull() } ?: return
        if (view == null) {
            val t = TextView(c).apply { setTextColor(Color.WHITE); setBackgroundColor(0xCC160810.toInt()); setPadding(20,12,20,12); maxWidth = (c.resources.displayMetrics.widthPixels * .85).toInt(); gravity = Gravity.CENTER }
            var x = 0f; var y = 0f; var ox = 0; var oy = 0
            t.setOnTouchListener { _, e -> when(e.action) { MotionEvent.ACTION_DOWN -> { x=e.rawX; y=e.rawY; ox=lp.x; oy=lp.y; true }; MotionEvent.ACTION_MOVE -> { lp.x=(ox+e.rawX-x).toInt().coerceAtLeast(0); lp.y=(oy+e.rawY-y).toInt().coerceAtLeast(0); try { wm.updateViewLayout(t,lp) } catch (_: Exception) {}; true }; else -> true } }
            try { wm.addView(t,lp); view=t } catch (_: Exception) { return }
        }
        view?.textSize = prefs.getInt("font",20).toFloat()
        view?.text = line.first + if (prefs.getBoolean("dual",true)) "\n${line.second}" else ""
    }
    fun close() { view?.let { try { wm.removeView(it) } catch (_: Exception) {} }; view=null }
}
