import java.util.Properties

// :app — Compose UI, flows, state, explanatory text, confirmation (spec §5).
// Must never handle raw secrets nor build signable bytes directly; it cannot depend on :core:crypto.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// Screen capture may be allowed only in the isolated inspection build: debug variant, separate package
// (com.lockwallet.app.test) and both properties set explicitly. Every release variant keeps FLAG_SECURE whatever
// properties are passed (pinned by ReleaseScreenPolicyTest).
val testBuild = providers.gradleProperty("lockwallet.testBuild").orNull == "true"
val inspectionBuild = testBuild && providers.gradleProperty("lockwallet.inspectionBuild").orNull == "true"

android {
    namespace = "com.lockwallet.app"
    compileSdk = 36 // Gate 0, see docs/verification-log.md (G0-*)

    defaultConfig {
        // Application id fixed since 2.0.0 (Mainnet); never changes, so updates install in place. Spec §2.3 still holds:
        // the network is never switched by a hidden flag / remote config / dev build.
        // Production keeps its permanent package ID; the temporary test APK is isolated.
        applicationId = if (testBuild) {
            "com.lockwallet.app.test"
        } else {
            "com.lockwallet.app"
        }
        minSdk = 31
        targetSdk = 36
        // Optional cloud backup (ADR 0026): public OAuth client ids only (never a secret). Blank = registration
        // pending; the app then shows the provider as not configured instead of attempting a sign-in.
        val clientIdPattern = Regex("^[A-Za-z0-9._-]{0,100}$")
        fun clientId(key: String): String {
            val v = providers.gradleProperty(key).orElse("").get().trim()
            if (!clientIdPattern.matches(v)) throw GradleException("$key must be a public OAuth client id")
            return v
        }
        buildConfigField("String", "ONEDRIVE_CLIENT_ID", "\"${clientId("lockwallet.onedriveClientId")}\"")
        buildConfigField("String", "GITHUB_CLIENT_ID", "\"${clientId("lockwallet.githubClientId")}\"")
        // Google matches the app by package + signing certificate; this id only marks a build whose Android OAuth
        // client was registered, so an unconfigured build never offers a Google sign-in that cannot succeed.
        buildConfigField("String", "GOOGLE_CLIENT_ID", "\"${clientId("lockwallet.googleClientId")}\"")
        versionCode = 42
        versionName = "5.XXI"
    }

    // Release signing is opt-in: pass -Plockwallet.signingProps=/path/outside/repo/signing.properties.
    // The keystore and its passwords never live in the repository (see docs/RELEASE-CHECKLIST.md).
    val signingProps = (project.findProperty("lockwallet.signingProps") as String?)?.let { file(it) }?.takeIf { it.isFile }
    if (signingProps != null) {
        // LW-23: the signing properties and the keystore must live outside the repository tree.
        val root = rootDir.canonicalFile
        fun insideRepo(f: File) = f.canonicalFile.toPath().startsWith(root.toPath())
        if (insideRepo(signingProps)) throw GradleException("lockwallet.signingProps must point outside the repository")
        val p = Properties().apply { signingProps.inputStream().use { load(it) } }
        if (insideRepo(file(p.getProperty("storeFile")))) throw GradleException("storeFile must point outside the repository")
        signingConfigs {
            create("lockRelease") {
                storeFile = file(p.getProperty("storeFile"))
                storePassword = p.getProperty("storePassword")
                keyAlias = p.getProperty("keyAlias")
                keyPassword = p.getProperty("keyPassword")
                storeType = p.getProperty("storeType", "PKCS12")
                enableV1Signing = false
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        debug {
            buildConfigField("boolean", "SCREENSHOT_CAPTURE_ALLOWED", inspectionBuild.toString())
        }
        release {
            // Never relaxed in a release variant.
            buildConfigField("boolean", "SCREENSHOT_CAPTURE_ALLOWED", "false")
            if (signingProps != null) signingConfig = signingConfigs.getByName("lockRelease")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Without -Plockwallet.signingProps the release artifact is UNSIGNED (CI inspection only).
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // Do not embed the Google-encrypted dependency metadata blob (supply-chain transparency, ADR 0013).
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    lint {
        abortOnError = true
        warningsAsErrors = false
        checkReleaseBuilds = true
        // Security-relevant checks escalated to errors.
        error += setOf("AllowBackup", "DataExtractionRules", "InsecureBaseConfiguration", "UnprotectedSMSBroadcastReceiver",
            "ExportedService", "ExportedReceiver", "ExportedContentProvider", "SetWorldReadable", "SetWorldWritable",
            "TrustAllX509TrustManager", "BadHostnameVerifier", "LogConditional")
        disable += setOf("OldTargetApi", "GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion")
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        // Optional: LW_SHOTS=/dir writes RenderSmokeTest screenshots for manual design review (off in CI).
        unitTests.all {
            // Robolectric keeps per-SDK sandboxes alive for the whole run and the custody tests allocate 64 MiB Argon2id
            // buffers. With Gradle's 512 MiB default test heap, late tests in a full run slowed down under GC pressure
            // until polling waits expired on shared CI runners.
            it.maxHeapSize = "2g"
            it.jvmArgs("-Duser.language=pt", "-Duser.country=BR")
            it.systemProperty("user.language", "pt")
            it.systemProperty("user.country", "BR")
            it.systemProperty("lockwallet.testLocale", "pt-BR")
            it.systemProperty("lockwallet.shots", System.getenv("LW_SHOTS") ?: "")
            it.systemProperty("lockwallet.iconPreview", System.getenv("LW_ICON_PREVIEW") ?: "")
            it.systemProperty("lockwallet.resDir", project.file("src/main/res").absolutePath)
        }
    }

    packaging {
        resources.excludes += setOf("META-INF/versions/9/OSGI-INF/MANIFEST.MF", "META-INF/*.kotlin_module")
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(project(":custody:local"))
    implementation(project(":data:rpc"))
    implementation(project(":data:price"))
    implementation(project(":data:backup"))
    implementation(project(":core:solana"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.androidx.biometric)
    implementation(libs.androidx.fragment)
    implementation(libs.zxing.core)
    implementation(libs.camerax.camera2)
    implementation(libs.camerax.lifecycle)
    implementation(libs.camerax.view)
    implementation(libs.play.services.auth)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
}
