import java.util.Properties

// Secrets from .env are only baked into the APK with -PembedEnv=true (personal builds).
// Distributed builds stay clean and are configured via the setup page / config.env.
val embedEnv = (project.findProperty("embedEnv") as String?)?.toBoolean() ?: false
val env = Properties().apply {
    if (embedEnv) rootProject.file(".env").takeIf { it.exists() }?.reader()?.use { load(it) }
}
val signing = Properties().apply {
    rootProject.file("keystore.properties").takeIf { it.exists() }?.reader()?.use { load(it) }
}
fun envStr(key: String, def: String = "") = "\"" + (env.getProperty(key) ?: def).trim() + "\""
fun envInt(key: String, def: Int) = (env.getProperty(key)?.trim()?.toIntOrNull() ?: def).toString()

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "l11.hamenu.tv"
    compileSdk = 34
    defaultConfig {
        applicationId = "l11.hamenu.tv"
        minSdk = 25
        targetSdk = 34
        // CI passes -PappVersion=<tag without v>; versionCode is derived (1.2.3 → 10203)
        val appVersion = (project.findProperty("appVersion") as String?) ?: "0.11.0"
        versionName = appVersion
        versionCode = appVersion.split('.').map { it.toIntOrNull() ?: 0 }.let { p ->
            p.getOrElse(0) { 0 } * 10000 + p.getOrElse(1) { 0 } * 100 + p.getOrElse(2) { 0 }
        }
        buildConfigField("String", "HA_URL", envStr("HA_URL"))
        buildConfigField("String", "HA_TOKEN", envStr("HA_TOKEN"))
        buildConfigField("String", "HA_LABEL", envStr("HA_LABEL", "tv_menu"))
        // Doorbell popup
        buildConfigField("String", "DOORBELL_ENTITY", envStr("DOORBELL_ENTITY"))
        buildConfigField("String", "DOORBELL_LOCK_ENTITY", envStr("DOORBELL_LOCK_ENTITY"))
        buildConfigField("String", "FRIGATE_URL", envStr("FRIGATE_URL"))
        buildConfigField("String", "DOORBELL_CAMERA", envStr("DOORBELL_CAMERA"))
        buildConfigField("int", "DOORBELL_TIMEOUT_SEC", envInt("DOORBELL_TIMEOUT_SEC", 60))
        buildConfigField("int", "DOORBELL_HOLD_MS", envInt("DOORBELL_HOLD_MS", 2000))
        // MQTT (Home Assistant discovery / runtime settings)
        buildConfigField("String", "MQTT_HOST", envStr("MQTT_HOST"))
        buildConfigField("int", "MQTT_PORT", envInt("MQTT_PORT", 1883))
        buildConfigField("String", "MQTT_USER", envStr("MQTT_USER"))
        buildConfigField("String", "MQTT_PASSWORD", envStr("MQTT_PASSWORD", env.getProperty("MQTT_PASS") ?: ""))
    }
    buildFeatures { buildConfig = true }
    signingConfigs {
        create("release") {
            // local: keystore.properties · CI: environment variables from GitHub secrets
            storeFile = rootProject.file(System.getenv("KEYSTORE_FILE") ?: signing.getProperty("storeFile", "release.jks"))
            storePassword = System.getenv("KEYSTORE_PASSWORD") ?: signing.getProperty("storePassword")
            keyAlias = System.getenv("KEY_ALIAS") ?: signing.getProperty("keyAlias")
            keyPassword = System.getenv("KEY_PASSWORD") ?: signing.getProperty("keyPassword")
        }
    }
    buildTypes {
        debug {
            applicationIdSuffix = ".compat"
            versionNameSuffix = "-compat-test"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.eclipse.paho:org.eclipse.paho.client.mqttv3:1.2.5")
    implementation("com.google.zxing:core:3.5.3")
}
