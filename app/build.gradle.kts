import org.gradle.internal.os.OperatingSystem

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// ---------------------------------------------------------------- the Rust sync engine
//
// rust/ wraps the sync engine shared with the desktop app (vault-stickies-sync)
// for Kotlin with UniFFI. It is built with cargo-ndk for the device ABIs, and
// once for this machine: that build feeds the binding generator and the JVM
// unit tests. Needs Rust (rustup target add aarch64-linux-android
// armv7-linux-androideabi x86_64-linux-android) and `cargo install cargo-ndk`.

val rustDir = rootProject.file("rust")
val rustAbis = (findProperty("rustAbis") as String? ?: "arm64-v8a,armeabi-v7a,x86_64").split(',').map(String::trim).filter(String::isNotEmpty)
val hostLibName = OperatingSystem.current().let {
    when {
        it.isWindows -> "vault_stickies_ffi.dll"
        it.isMacOsX -> "libvault_stickies_ffi.dylib"
        else -> "libvault_stickies_ffi.so"
    }
}
val hostLibDir = File(rustDir, "target/debug")
val bindingsDir = layout.buildDirectory.dir("generated/uniffi/kotlin")
val jniLibsDir = layout.buildDirectory.dir("rust/jniLibs")

fun Exec.rustInputs() {
    workingDir = rustDir
    inputs.dir(File(rustDir, "src"))
    inputs.files(File(rustDir, "Cargo.toml"), File(rustDir, "Cargo.lock"), File(rustDir, "uniffi-bindgen.rs"))
}

val cargoBuildHost by tasks.registering(Exec::class) {
    description = "Builds the sync engine for this machine (bindings and unit tests)."
    rustInputs()
    outputs.file(File(hostLibDir, hostLibName))
    commandLine("cargo", "build", "--lib")
}

val uniffiBindings by tasks.registering(Exec::class) {
    description = "Generates the Kotlin bindings for the sync engine."
    dependsOn(cargoBuildHost)
    rustInputs()
    outputs.dir(bindingsDir)
    doFirst { bindingsDir.get().asFile.deleteRecursively() }
    commandLine(
        "cargo", "run", "-q", "--features", "cli", "--bin", "uniffi-bindgen", "--",
        "generate", "--library", File(hostLibDir, hostLibName).path, "--language", "kotlin",
        "--no-format", "--out-dir", bindingsDir.get().asFile.path,
    )
}

android {
    namespace = "app.vaultstickies"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.vaultstickies"
        minSdk = 26
        targetSdk = 35
        versionCode = 14
        versionName = "0.6.1"
        // Only the ABIs the sync engine is built for (JNA alone ships more).
        ndk { abiFilters += rustAbis }
    }

    // Release signing comes from the environment (CI secrets); nothing is kept in the repo.
    val keystore = System.getenv("ANDROID_KEYSTORE_PATH")?.let(::file)?.takeIf { it.exists() }
    signingConfigs {
        if (keystore != null) create("release") {
            storeFile = keystore
            storePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
            keyAlias = System.getenv("ANDROID_KEY_ALIAS")
            keyPassword = System.getenv("ANDROID_KEY_PASSWORD")
        }
    }

    buildTypes {
        release {
            if (keystore != null) signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    // The widget tests run on Robolectric, which needs the app's resources.
    testOptions { unitTests.isIncludeAndroidResources = true }
    sourceSets["main"].java.srcDir(bindingsDir)
    sourceSets["main"].jniLibs.srcDir(jniLibsDir)
}

val cargoBuildAndroid by tasks.registering(Exec::class) {
    description = "Builds the sync engine for the device ABIs with cargo-ndk."
    rustInputs()
    outputs.dir(jniLibsDir)
    // cargo-ndk finds the NDK through ANDROID_NDK_HOME, or under the SDK.
    val sdk = androidComponents.sdkComponents.sdkDirectory.get().asFile
    if (System.getenv("ANDROID_HOME") == null) environment("ANDROID_HOME", sdk.path)
    commandLine(
        listOf("cargo", "ndk", "--platform", "26") + rustAbis.flatMap { listOf("-t", it) } +
            listOf("-o", jniLibsDir.get().asFile.path, "build", "--release", "--lib"),
    )
}

tasks.named("preBuild") { dependsOn(uniffiBindings, cargoBuildAndroid) }

// JVM unit tests load the engine built for this machine.
tasks.withType<Test>().configureEach {
    dependsOn(cargoBuildHost)
    systemProperty("jna.library.path", hostLibDir.path)
    // Robolectric downloads its Android jars itself; the same mirror as in settings.gradle.kts.
    systemProperty("robolectric.dependency.repo.url", "https://maven-central.storage-download.googleapis.com/maven2")
    System.getenv("VS_WEBDAV_URL")?.let { environment("VS_WEBDAV_URL", it) }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-service:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.glance:glance-appwidget:1.1.1")
    implementation("androidx.glance:glance-material3:1.1.1")
    implementation("androidx.datastore:datastore-preferences:1.1.1")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    // The Kotlin bindings call the Rust library through JNA.
    implementation("net.java.dev.jna:jna:5.14.0@aar")
    debugImplementation("androidx.compose.ui:ui-tooling")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("net.java.dev.jna:jna:5.14.0") // desktop natives for the JVM tests
}
