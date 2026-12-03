import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val rustDir = rootDir.resolve("../rust")
val jniLibsDir = projectDir.resolve("src/main/jniLibs")

// Compila la libreria Rust per arm64-v8a con cargo-ndk prima di ogni build.
val cargoBuild by tasks.registering(Exec::class) {
    group = "rust"
    workingDir = rustDir
    commandLine(
        "cargo", "ndk",
        "-t", "arm64-v8a",
        "--platform", "29",
        "-o", jniLibsDir.absolutePath,
        "build", "--release", "--lib",
    )
    inputs.dir(rustDir.resolve("src"))
    inputs.file(rustDir.resolve("Cargo.toml"))
    outputs.dir(jniLibsDir)
}

tasks.named("preBuild") { dependsOn(cargoBuild) }

// Firma di release opzionale: crea android/keystore.properties (vedi README).
val signing = Properties().apply {
    val f = rootDir.resolve("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "org.privatedialer"
    compileSdk = 35

    defaultConfig {
        applicationId = "org.privatedialer"
        minSdk = 29 // Android 10: ruolo dialer (RoleManager) e preset AAudio
        targetSdk = 35
        // Numero di build crescente (GitHub Actions) così Obtainium riconosce gli aggiornamenti.
        val build = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
        versionCode = build
        versionName = "0.6.6"
        ndk { abiFilters += "arm64-v8a" }
    }

    signingConfigs {
        if (signing.isNotEmpty()) {
            create("release") {
                storeFile = rootDir.resolve(signing.getProperty("storeFile"))
                storePassword = signing.getProperty("storePassword")
                keyAlias = signing.getProperty("keyAlias")
                keyPassword = signing.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    // Niente blob di metadati delle dipendenze cifrato per Google Play.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    // Il database delle attività resta non compresso nell'APK: si legge a pezzi, senza copiarlo.
    androidResources { noCompress += "bin" }

    // Solo i controlli di sicurezza, trattati come errori: un problema blocca la release.
    lint {
        val security = setOf(
            "ExportedService", "ExportedReceiver", "ExportedContentProvider", "ExportedPreferenceActivity",
            "SetJavaScriptEnabled", "AllowBackup", "HardcodedDebugMode", "SecureRandom", "TrustAllX509TrustManager",
            "BadHostnameVerifier", "UnsafeProtectedBroadcastReceiver", "WorldReadableFiles", "WorldWriteableFiles",
            "GetInstance", "PackageManagerGetSignatures", "UnsafeDynamicallyLoadedCode", "UnsafeIntentLaunch",
            "UnspecifiedImmutableFlag", "InsecureBaseConfiguration", "UnprotectedSMSBroadcastReceiver",
            "AddJavascriptInterface", "EasterEgg", "UseCheckPermission", "SignatureOrSystemPermissions",
        )
        if (project.hasProperty("lintCompleto")) {
            // tutte le regole, solo rapporto (passo separato della CI): non ferma la build
            abortOnError = false
            textReport = true
            textOutput = file("build/reports/lint-completo.txt")
            htmlOutput = file("build/reports/lint-completo.html")
            error += security
        } else {
            checkOnly += security
            error += security
            abortOnError = true
        }
        checkReleaseBuilds = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

// Nessuna dipendenza oltre alla libreria standard Kotlin: niente AndroidX,
// niente Google Play Services, niente Firebase, niente analytics.
dependencies {}
