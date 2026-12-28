import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
android {
    namespace = "app.myplayer"
    compileSdk = 36
    testBuildType = "release"
    defaultConfig {
        applicationId = "app.myplayer"
        minSdk = 26
        targetSdk = 35
        // Releases pass their tag, for example -PappVersion=1.2.3, which becomes version code 10203.
        val version = (project.findProperty("appVersion") as String?)?.removePrefix("v") ?: "1.0.0"
        versionCode = version.split('.').map { it.toInt() }.let { (a, b, c) -> a * 10_000 + b * 100 + c }
        versionName = version
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // The subtitle keys live in local.properties. A normal build carries your own OpenSubtitles key. A build to
        // share (-PpublicBuild) carries only the release key, or none, and never your own.
        val shared = project.hasProperty("publicBuild")
        val local = Properties().apply { rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) } }
        buildConfigField("String", "OPENSUBTITLES_KEY", "\"${local.getProperty(if (shared) "opensubtitles.releaseKey" else "opensubtitles.key", "")}\"")
        buildConfigField("String", "SUBSOURCE_KEY", "\"${local.getProperty("subsource.key", "")}\"")
        ndk { abiFilters += "arm64-v8a" }
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildTypes {
        // Signed with the local debug key, so anyone can build it. Use your own key for builds you share.
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    packaging { jniLibs { useLegacyPackaging = true } }
    lint { checkReleaseBuilds = false }
}
kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        optIn.addAll(
            "androidx.media3.common.util.UnstableApi",
            "androidx.compose.material3.ExperimentalMaterial3Api",
            "androidx.compose.foundation.ExperimentalFoundationApi",
        )
    }
}
dependencies {
    val media3 = "1.8.0"
    implementation(platform("androidx.compose:compose-bom:2025.08.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")
    implementation("androidx.media3:media3-exoplayer-dash:$media3")
    implementation("androidx.media3:media3-exoplayer-rtsp:$media3")
    implementation("androidx.media3:media3-session:$media3")
    implementation("androidx.media3:media3-ui:$media3") // SubtitleView, for picture subtitles
    implementation("org.videolan.android:libvlc-all:3.7.8")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
}
