// :custody:local — Keystore KEK, LWLE envelope, PIN + attempt limiter, LWRP import/export, device
// capability detection (Phase B). The only module allowed to see :core:crypto besides tests.
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "com.lockwallet.custody.local"
    compileSdk = 36
    defaultConfig {
        minSdk = 31
        consumerProguardFiles("consumer-rules.pro")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.systemProperty("lockwallet.fixtures", rootProject.file("fixtures/vectors").absolutePath)
            it.inputs.dir(rootProject.file("fixtures/vectors"))
        }
    }
}

kotlin {
    jvmToolchain(17)
}

// The Default Ring SDK is Rust-only. Build the pinned JNI bridge for Android.
val privacyJniLibs = layout.buildDirectory.dir("generated/privacyJniLibs")
android.sourceSets.getByName("main").jniLibs.srcDir(privacyJniLibs)

val buildPrivacyRingNative by tasks.registering(Exec::class) {
    group = "build"
    description = "Build the pinned Solana Default Ring Rust SDK bridge for Android."
    val manifest = rootProject.file("native/privacy-ring/Cargo.toml")
    val sourceDir = rootProject.file("native/privacy-ring/src")
    inputs.file(manifest)
    inputs.file(rootProject.file("native/privacy-ring/Cargo.lock"))
    inputs.dir(sourceDir)
    inputs.file(rootProject.file("rust-toolchain.toml"))
    // L-66: the NDK version is part of the native toolchain that produces the .so;
    // track it as an input so a toolchain change invalidates the task instead of
    // silently reusing a stale binary. (The .so hash itself is attested in the SBOM.)
    inputs.property("ndkVersion", providers.environmentVariable("ANDROID_NDK_HOME").orElse("not-set"))
    outputs.dir(privacyJniLibs)
    workingDir = rootProject.file("native/privacy-ring")
    doFirst { privacyJniLibs.get().asFile.mkdirs() }
    commandLine(
        "bash", "-lc",
        // M-40: never install the toolchain from an unverified registry download.
        // Same hash-verified procedure as .github/workflows/ci.yml (keep in sync):
        // download the .crate, verify its SHA-256, install from the extracted
        // directory with --locked (the published .crate ships its own Cargo.lock).
        // A cargo-ndk of any other version is (re)installed as the pinned 4.1.2.
        "if ! cargo ndk --version 2>/dev/null | grep -q '4.1.2'; then " +
            "curl -fsSL -A 'LockWallet/1.0' 'https://crates.io/api/v1/crates/cargo-ndk/4.1.2/download' -o /tmp/cargo-ndk-4.1.2.crate && " +
            "echo '903cc87cda6ab7a2ff82a74065e1c2ae5baa869546b32eb4aacabcc6ed5a670f  /tmp/cargo-ndk-4.1.2.crate' | sha256sum -c - && " +
            "rm -rf /tmp/cargo-ndk-4.1.2 && mkdir -p /tmp/cargo-ndk-4.1.2 && " +
            "tar -xzf /tmp/cargo-ndk-4.1.2.crate -C /tmp/cargo-ndk-4.1.2 --strip-components=1 && " +
            "cargo install --path /tmp/cargo-ndk-4.1.2 --locked; " +
            "fi && " +
            "cargo ndk -t arm64-v8a -t x86_64 -o '${privacyJniLibs.get().asFile.absolutePath}' " +
            "build --release --locked --manifest-path '${manifest.absolutePath}'"
    )
    environment("CARGO_TARGET_DIR", layout.buildDirectory.dir("privacy-cargo-target").get().asFile.absolutePath)
}

tasks.named("preBuild").configure { dependsOn(buildPrivacyRingNative) }

dependencies {
    implementation(project(":core:crypto"))
    api(project(":core:solana"))
    testImplementation(libs.junit)
    testImplementation(libs.gson)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}
