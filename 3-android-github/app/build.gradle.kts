plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "com.beebee.subthai"
    compileSdk = 34
    defaultConfig { applicationId = "com.beebee.subthai"; minSdk = 29; targetSdk = 34; versionCode = 5; versionName = "1.4-dev" }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    // ลายเซ็นคงที่ ให้ APK ทุกรอบที่ GitHub สร้างอัปทับของเดิมได้ (ไม่ต้องถอนแอป คีย์ที่บันทึกไว้ไม่หาย)
    // ใช้ส่วนตัวเท่านั้น: เก็บ repo เป็น Private
    signingConfigs { create("personal") { storeFile = file("subthai-personal.keystore"); storePassword = "subthai-personal"; keyAlias = "subthai"; keyPassword = "subthai-personal" } }
    buildTypes { getByName("debug") { signingConfig = signingConfigs.getByName("personal") } }
}
