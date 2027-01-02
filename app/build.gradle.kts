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
            // R8 leaves out the code and resources that nothing uses. -PnoShrink keeps everything, which the on-phone tests need.
            isMinifyEnabled = !project.hasProperty("noShrink")
            isShrinkResources = isMinifyEnabled
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    sourceSets["main"].jniLibs.srcDir(layout.buildDirectory.dir("native/jniLibs"))
    packaging { jniLibs { useLegacyPackaging = true } }
    lint { checkReleaseBuilds = false }
}

// The Rust code in the native folder, which fits subtitles to the speech in a video.
val buildNative by tasks.registering(Exec::class) {
    val target = "aarch64-linux-android"
    val source = rootProject.file("native")
    val out = layout.buildDirectory.dir("native")
    inputs.files(fileTree(source) { include("Cargo.*", "src/**", ".cargo/**") }).withPathSensitivity(PathSensitivity.RELATIVE)
    outputs.dir(out.map { it.dir("jniLibs") })
    workingDir = source
    commandLine("cargo", "build", "--release", "--locked", "--lib", "--target", target, "--target-dir", out.get().dir("cargo").asFile.path)
    val sdk = androidComponents.sdkComponents.sdkDirectory
    doFirst {
        val ndk = System.getenv("ANDROID_NDK_HOME")?.let(::File)?.takeIf { it.isDirectory }
            ?: sdk.get().asFile.resolve("ndk").listFiles().orEmpty().filter { it.isDirectory }.maxByOrNull { it.name.substringBefore('.').toIntOrNull() ?: 0 }
            ?: error("Install the Android NDK: sdkmanager \"ndk;28.2.13676358\"")
        val windows = System.getProperty("os.name").startsWith("Windows")
        val tools = ndk.resolve("toolchains/llvm/prebuilt").listFiles()!!.first().resolve("bin")
        environment("CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER", tools.resolve("aarch64-linux-android26-clang" + if (windows) ".cmd" else "").path)
        // Newer phones load memory in 16 KB pages.
        environment("CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS", "-Clink-arg=-Wl,-z,max-page-size=16384")
    }
    doLast {
        copy { from(out.get().file("cargo/$target/release/libzsync.so")); into(out.get().dir("jniLibs/arm64-v8a")) }
    }
}
tasks.matching { it.name.startsWith("merge") && it.name.endsWith("JniLibFolders") }.configureEach { dependsOn(buildNative) }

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
    implementation("androidx.media3:media3-effect:$media3")
    implementation("androidx.media3:media3-session:$media3")
    implementation("androidx.media3:media3-ui:$media3") // SubtitleView, for picture subtitles
    implementation("org.videolan.android:libvlc-all:3.7.8")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
}
