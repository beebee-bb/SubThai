# SubThai 1.4-dev (รวม UI V1.3 + ระบบใหม่)
ดู CHANGES.md ที่โฟลเดอร์บนสุด. ต้อง build + ทดสอบบนเครื่องจริงก่อนปล่อย (ยังไม่เคย compile เป็น APK)

---- บันทึกเดิมของ V1.3 ----
# SubThai 1.3-dev
Native UI refresh, optional 4-second audio chunks (not VAD), session cache, four-line translation context, bilingual toggle, font size, draggable overlay. Existing audio/OCR/lyrics providers retained. Audio/OCR source switches require restarting capture. Overlay requires Android permission. No V3 mascot animation. No player timeline or exact subtitle timestamps yet. Source only: Android SDK/Gradle unavailable in authoring environment; build and device tests required. Test permission denial, start/stop, rotation, audio-only/OCR-only, overlay permission and API failure before release. Existing API keys remain in SharedPreferences. Overlay may appear in captured screenshots; disable overlay if OCR misreads it. 
