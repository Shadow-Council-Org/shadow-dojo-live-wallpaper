import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) {
        keystorePropsFile.inputStream().use { load(it) }
    }
}

fun signingProp(propKey: String, envKey: String): String? =
    System.getenv(envKey)?.takeIf { it.isNotBlank() }
        ?: keystoreProps.getProperty(propKey)?.takeIf { it.isNotBlank() }

val releaseStoreFilePath = signingProp("storeFile", "RELEASE_STORE_FILE")
val releaseStorePassword = signingProp("storePassword", "RELEASE_STORE_PASSWORD")
val releaseKeyAlias = signingProp("keyAlias", "RELEASE_KEY_ALIAS")
val releaseKeyPassword = signingProp("keyPassword", "RELEASE_KEY_PASSWORD")
val hasReleaseSigning = !releaseStoreFilePath.isNullOrBlank()
    && !releaseStorePassword.isNullOrBlank()
    && !releaseKeyAlias.isNullOrBlank()
    && !releaseKeyPassword.isNullOrBlank()

android {
    namespace = "com.shadowcouncildojo.livewallpaper"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.shadowcouncildojo.livewallpaper"
        minSdk = 26
        targetSdk = 36
        versionCode = 4
        versionName = "1.3.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    lint {
        abortOnError = true
        warningsAsErrors = true
        checkReleaseBuilds = true
        disable += "GradleDependency"
    }

    // Reproducible & privacy-hardened release packaging: no Play dependency block or VCS leak
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(releaseStoreFilePath!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
                // minSdk=26 natively supports APK Signature Scheme v2+v3; disable legacy v1 JAR signing
                enableV1Signing = false
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            vcsInfo {
                include = false
            }
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    androidResources {
        noCompress += listOf("glsl", "webp")
    }

    packaging {
        resources {
            excludes += setOf(
                "META-INF/*.kotlin_module",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "kotlin/**",
                "DebugProbesKt.bin"
            )
        }
    }
}

dependencies {
    // Zero third-party runtime dependencies: pure Android SDK + OpenGL ES 3.0
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test:core:1.7.0")
}

val benchmarkPython: String = System.getenv("DOJO_BENCH_PYTHON")
    ?: if (System.getProperty("os.name").lowercase().contains("win")) "python" else "python3"

tasks.register<Exec>("provisionBenchmarkEmulators") {
    group = "verification"
    description = "Provisions Android Emulator system images and AVDs across all supported API levels (26..36) and hardware classes."
    workingDir = rootProject.projectDir
    val deviceFilter = (project.findProperty("benchmarkDevices") as String?)?.trim().orEmpty()
    val suiteFilter = (project.findProperty("benchmarkSuite") as String?)?.trim().orEmpty()
    val cmd = mutableListOf(benchmarkPython, "tools/emulator_benchmark_matrix.py", "--provision-only")
    if (suiteFilter.isNotEmpty()) {
        cmd += listOf("--suite", suiteFilter)
    }
    if (deviceFilter.isNotEmpty()) {
        cmd += listOf("--devices", deviceFilter)
    }
    commandLine(cmd)
}

tasks.register<Exec>("benchmarkEmulatorMatrix") {
    group = "verification"
    description = "Runs the full hardware, multi-GPU, live virtual-sensor, and breaking-point stress benchmark suite across supported Android emulators."
    dependsOn("assembleDebug", "assembleDebugAndroidTest")
    workingDir = rootProject.projectDir
    val deviceFilter = (project.findProperty("benchmarkDevices") as String?)?.trim().orEmpty()
    val suiteFilter = (project.findProperty("benchmarkSuite") as String?)?.trim().orEmpty()
    val provision = (project.findProperty("benchmarkProvision") as String?)?.equals("true", ignoreCase = true) == true
    val forceBreaking = (project.findProperty("benchmarkBreakingPoint") as String?)?.equals("true", ignoreCase = true) == true
    val mergePrev = (project.findProperty("benchmarkMerge") as String?)?.equals("true", ignoreCase = true) == true
    val cmd = mutableListOf(benchmarkPython, "tools/emulator_benchmark_matrix.py")
    if (provision) cmd += "--provision"
    if (forceBreaking) cmd += "--breaking-point"
    if (mergePrev) cmd += "--merge-previous"
    if (suiteFilter.isNotEmpty()) cmd += listOf("--suite", suiteFilter)
    if (deviceFilter.isNotEmpty()) cmd += listOf("--devices", deviceFilter)
    commandLine(cmd)
}

tasks.register<Exec>("benchmarkHardwareExpansion") {
    group = "verification"
    description = "Runs the expanded hardware form-factor, 16KB page-size, multi-GPU (swangle/swiftshader/lavapipe), live virtual hardware injection, and breaking-point stress suite."
    dependsOn("assembleDebug", "assembleDebugAndroidTest")
    workingDir = rootProject.projectDir
    commandLine(
        benchmarkPython,
        "tools/emulator_benchmark_matrix.py",
        "--suite", "hardware_expansion,gpu_backends",
        "--merge-previous"
    )
}

tasks.register<Exec>("verifyProductionRelease") {
    group = "verification"
    description = "Full production release gate: R8 signed APK + AAB artifact audit, interactive UI/a11y/rotation tests, ac-off Battery Saver, Thermal, Direct Boot DE storage, and screen-off zero-burn verification."
    dependsOn("testDebugUnitTest", "lintDebug", "lintVitalRelease", "assembleDebug", "assembleDebugAndroidTest", "assembleRelease", "bundleRelease")
    workingDir = rootProject.projectDir
    val deviceFilter = (project.findProperty("benchmarkDevices") as String?)?.trim().orEmpty()
        .ifEmpty { "api26_pixel2,hw_small_phone_lowram,hw_ps16k_flagship,api36_pixel9proxl" }
    commandLine(
        benchmarkPython,
        "tools/emulator_benchmark_matrix.py",
        "--devices", deviceFilter,
        "--release-smoke"
    )
}
