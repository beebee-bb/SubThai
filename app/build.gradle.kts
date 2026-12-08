plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "com.beebee.subthai"
    compileSdk = 34
    // เลขรุ่นมาจากเลขรอบบิลด์ของ GitHub Actions (build-N) ให้แอปเช็กอัปเดตจากแท็ก Release ได้ · บิลด์ในเครื่องเลขรุ่นเป็น 0
    val runNo = (System.getenv("GITHUB_RUN_NUMBER") ?: "0").toIntOrNull() ?: 0
    val repoName = System.getenv("GITHUB_REPOSITORY") ?: "beebee-bb/SubThai"
    defaultConfig {
        applicationId = "com.beebee.subthai"; minSdk = 29; targetSdk = 34
        versionCode = 100 + runNo; versionName = if (runNo > 0) "build-$runNo" else "dev"
        buildConfigField("int", "BUILD_NO", "$runNo"); buildConfigField("String", "REPO", "\"$repoName\"")
    }
    buildFeatures { buildConfig = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    // ลายเซ็นคงที่ ให้ APK ทุกรอบที่ GitHub สร้างอัปทับของเดิมได้ (ไม่ต้องถอนแอป คีย์ที่บันทึกไว้ไม่หาย)
    // ใช้ส่วนตัวเท่านั้น: เก็บ repo เป็น Private
    signingConfigs { create("personal") { storeFile = file("subthai-personal.keystore"); storePassword = "subthai-personal"; keyAlias = "subthai"; keyPassword = "subthai-personal" } }
    buildTypes {
        getByName("debug") { signingConfig = signingConfigs.getByName("personal") }
        // APK ที่แจกใช้แบบ release (ไม่ใช่ debug) ลายเซ็นเดิม จึงอัปทับของเดิมได้
        getByName("release") { isMinifyEnabled = false; signingConfig = signingConfigs.getByName("personal") }
    }
    lint { abortOnError = false; checkReleaseBuilds = false }
}
