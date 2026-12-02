import java.text.SimpleDateFormat
import java.util.Date

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

base.archivesName.set("GatraSearch") // hasil: GatraSearch-debug.apk / GatraSearch-release.apk

// Versi GeckoView: dari -PgeckoVersion (CI) atau berkas gecko.version (versi terkunci yang terbukti berhasil build).
val geckoVersion: String = (findProperty("geckoVersion") as String?)?.takeIf { it.isNotBlank() } ?: rootProject.file("gecko.version").readText().trim()

android {
    namespace = "com.mediaforge.app"
    compileSdk = 37 // GeckoView 161 butuh API 37 (AGP 9.1+)
    defaultConfig {
        applicationId = "com.mediaforge.app"
        minSdk = 29
        targetSdk = 35
        versionCode = (System.currentTimeMillis() / 60000).toInt() // naik otomatis tiap build -> selalu bisa update
        versionName = "3.0." + SimpleDateFormat("yyMMdd.HHmm").format(Date())
        ndk { abiFilters += "arm64-v8a" } // GeckoView: hanya arm64 agar APK lebih kecil
    }
    signingConfigs { create("gatra") { storeFile = file("gatra.keystore"); storePassword = "gatrasearch"; keyAlias = "gatra"; keyPassword = "gatrasearch" } }
    buildTypes { // kunci tetap -> semua build bisa saling memperbarui
        release { signingConfig = signingConfigs.getByName("gatra") }
        debug { signingConfig = signingConfigs.getByName("gatra") }
    }
    buildFeatures { compose = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }


dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.09.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.squareup.okhttp3:okhttp-dnsoverhttps:4.12.0")
    implementation("androidx.webkit:webkit:1.11.0")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("org.jsoup:jsoup:1.17.2")
    implementation("androidx.work:work-runtime:2.9.1")
    implementation("org.mozilla.geckoview:geckoview-omni:$geckoVersion")
}
