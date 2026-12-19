package com.shadowcouncildojo.livewallpaper

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DojoShaderContractTest {

    private fun readRaw(name: String): String {
        val candidates = listOf(
            File("src/main/res/raw/$name"),
            File("app/src/main/res/raw/$name")
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate shader file $name from cwd=${File(".").absolutePath}")
        return file.readText(Charsets.UTF_8)
    }

    @Test
    fun shadersDeclareGlslEs300AndRequiredUniforms() {
        val vert = readRaw("dojo_vert.glsl")
        val atmos = readRaw("dojo_atmos_frag.glsl")
        val frag = readRaw("dojo_frag.glsl")
        val spVert = readRaw("dojo_sprite_vert.glsl")
        val spFrag = readRaw("dojo_sprite_frag.glsl")

        assertTrue(vert.trimStart().startsWith("#version 300 es"))
        assertTrue("Vertex shader must use explicit aPos attribute (SwiftShader/ANGLE/PowerVR compatibility)", vert.contains("layout(location = 0) in vec2 aPos"))
        assertTrue(atmos.trimStart().startsWith("#version 300 es"))
        assertTrue(frag.trimStart().startsWith("#version 300 es"))
        assertTrue(spVert.trimStart().startsWith("#version 300 es"))
        assertTrue(spFrag.trimStart().startsWith("#version 300 es"))
        assertTrue("Pass 1 must default to mediump float for 2x ARM Mali Valhall FP16 throughput", atmos.contains("precision mediump float;"))
        assertTrue("Pass 2 must default to mediump float for 2x ARM Mali Valhall FP16 throughput", frag.contains("precision mediump float;"))
        assertTrue("Pass 3 must default to mediump float", spFrag.contains("precision mediump float;"))
        assertTrue("Pass 1 must declare 3 MRT outputs", atmos.contains("layout(location = 0) out") && atmos.contains("layout(location = 1) out") && atmos.contains("layout(location = 2) out"))

        val requiredUniforms = listOf(
            "uAspect", "uTime", "uZoom",
            "uSatsui", "uAurora", "uAuroraTeal", "uSmoke",
            "uMaskDarken", "uEyeGlow",
            "uSurge", "uSurgeOrigin", "uStarPhase", "uAmoled", "uSkipMaskNoise",
            "uBgXform", "uMaskXform", "uFrameAux",
            "uBackdrop", "uMask", "uNoise",
            "uAtmosSky", "uAtmosSmoke", "uAtmosRay"
        )
        for (u in requiredUniforms) {
            assertTrue("Missing uniform $u in dojo_frag.glsl", Regex("uniform\\s+(?:(?:highp|mediump|lowp)\\s+)?\\w+\\s+$u\\b").containsMatchIn(frag))
        }
        val requiredAtmosUniforms = listOf(
            "uAspect", "uTime", "uSwipe", "uTilt", "uMaskXform",
            "uSatsui", "uAurora", "uAuroraTeal", "uSmoke",
            "uMaskFx", "uSurge", "uSurgeOrigin",
            "uRaySteps", "uAuroraCurtains", "uFastSmoke", "uRayPhasor", "uRayExpStep", "uMask", "uNoise"
        )
        for (u in requiredAtmosUniforms) {
            assertTrue("Missing uniform $u in dojo_atmos_frag.glsl", Regex("uniform\\s+(?:(?:highp|mediump|lowp)\\s+)?\\w+\\s+$u\\b").containsMatchIn(atmos))
        }
        assertTrue("Pass 3 sprite shader must declare uSpriteKind", spFrag.contains("uniform int uSpriteKind"))
        assertTrue("Pass 3 sprite shader must bind uBackdrop and uLeaf", spFrag.contains("uBackdrop") && spFrag.contains("uLeaf"))
    }

    @Test
    fun fragmentShaderPreventsKnownVisualRegressions() {
        val atmos = readRaw("dojo_atmos_frag.glsl")
        val frag = readRaw("dojo_frag.glsl")
        val spFrag = readRaw("dojo_sprite_frag.glsl")
        // No atan() branch-cut artifacts in any pass
        assertFalse("atan() branch cut must not appear in dojo_frag.glsl", frag.contains("atan("))
        assertFalse("atan() branch cut must not appear in dojo_atmos_frag.glsl", atmos.contains("atan("))
        assertFalse("atan() branch cut must not appear in dojo_sprite_frag.glsl", spFrag.contains("atan("))
        // No removed side mouth smoke textures
        assertFalse(frag.contains("uSmokeL"))
        assertFalse(frag.contains("uSmokeR"))
        // No rectangular sky clipping box
        assertFalse(frag.contains("inMaskBounds"))
        // Smoke stays cleanly behind black bottom silhouettes at full resolution
        assertTrue(frag.contains("openBehindSil"))
        // CPU-hoisted mask transform preserves exact zero-bobbing center formula
        val renderer = listOf(
            File("src/main/java/com/shadowcouncildojo/livewallpaper/DojoShaderRenderer.kt"),
            File("app/src/main/java/com/shadowcouncildojo/livewallpaper/DojoShaderRenderer.kt")
        ).first { it.exists() }.readText(Charsets.UTF_8)
        assertTrue(renderer.contains("val maskCenterX = 0.5f - tiltX * 0.018f"))
        assertTrue(renderer.contains("val maskCenterY = 1.0f - maskY + tiltY * 0.014f"))
    }

    @Test
    fun fragmentShaderPreservesCriticalPerformanceGuards() {
        val atmos = readRaw("dojo_atmos_frag.glsl")
        val frag = readRaw("dojo_frag.glsl")
        val spFrag = readRaw("dojo_sprite_frag.glsl")
        // Pass 2 native composite MUST have ZERO for-loops (stars/leaves/embers run in Pass 3 hardware sprites)
        assertFalse("Pass 2 dojo_frag.glsl must have zero for-loops for ultra-low GPU performance", frag.contains("for ("))
        // Satsui FBM must never run when default uSatsui == 0
        assertTrue("Missing uSatsui early-out guard in Pass 1", atmos.contains("if (uSatsui > 0.005)"))
        // Smoke composite must early-out on black foreground silhouettes
        assertTrue("Missing openBehindSil early-out guard in Pass 2", frag.contains("openBehindSil > 0.002"))
        // Hardware-bilinear RG8 noise LUT must back vnoise/vnoise2
        assertTrue("Missing hardware-bilinear uNoise LUT lookup in Pass 1", atmos.contains("textureLod(uNoise,"))
        // Aurora mask ray march must jump past empty sky (iStart), break early on sy >= 1.0, and use zero-trig phasors
        assertTrue("Missing iStart ray-march jump", atmos.contains("int iStart ="))
        assertTrue("Missing early-break on sy >= 1.0 in ray march", atmos.contains("if (sy >= 1.0) break;"))
        val rayLoopStart = atmos.indexOf("for (int i = iStart; i < steps; i++)")
        assertTrue("Missing adaptive ray-march loop", rayLoopStart >= 0)
        val rayLoopBody = atmos.substring(rayLoopStart, atmos.indexOf("rayAccum *=", rayLoopStart))
        assertFalse("Ray-march loop must not call sin() per step (use uRayPhasor)", rayLoopBody.contains("sin("))
        assertFalse("Ray-march loop must not call exp() per step (use uRayExpStep)", rayLoopBody.contains("exp("))
        // Aurora curtain loop must pre-reject pixels analytically below curtain band
        assertTrue("Missing aurora pre-reject guard", atmos.contains("if (p.y < baseH - 0.24) continue;"))
        // Non-uniform branch mask/leaf lookups must use explicit textureLod(..., 0.0) to prevent mip-derivative seams
        assertTrue("uMask lookup inside inMaskRect must use explicit textureLod(..., 0.0)", frag.contains("textureLod(uMask, maskUv, 0.0)"))
        assertTrue("uLeaf lookup in Pass 3 must use explicit textureLod(..., 0.0)", spFrag.contains("textureLod(uLeaf,"))
        // Renderer must enforce ARM Mali TBDR tile discard & fast clear + Potato half-rate amortization
        val renderer = listOf(
            File("src/main/java/com/shadowcouncildojo/livewallpaper/DojoShaderRenderer.kt"),
            File("app/src/main/java/com/shadowcouncildojo/livewallpaper/DojoShaderRenderer.kt")
        ).first { it.exists() }.readText(Charsets.UTF_8)
        assertTrue("Pass 1 must call glInvalidateFramebuffer for Mali TBDR", renderer.contains("glInvalidateFramebuffer("))
        assertTrue("Pass 2 must call glClear(GL_COLOR_BUFFER_BIT) for Mali TBDR fast clear", renderer.contains("glClear(GLES30.GL_COLOR_BUFFER_BIT)"))
        assertTrue("Pass 1 must support half-rate temporal amortization", renderer.contains("atmosUpdateDivisor"))
        // Service must use DISPLAY thread priority & DPU setFixedSize scaling
        val svc = listOf(
            File("src/main/java/com/shadowcouncildojo/livewallpaper/DojoWallpaperService.kt"),
            File("app/src/main/java/com/shadowcouncildojo/livewallpaper/DojoWallpaperService.kt")
        ).first { it.exists() }.readText(Charsets.UTF_8)
        assertTrue("Render thread must use THREAD_PRIORITY_DISPLAY", svc.contains("THREAD_PRIORITY_DISPLAY"))
        assertTrue("Service must wire hardware DPU setFixedSize scaling", svc.contains("setFixedSize("))
    }

    @Test
    fun manifestAndBuildEnforceSecurityAndZeroRuntimeDependencyInvariants() {
        val manifest = listOf(File("src/main/AndroidManifest.xml"), File("app/src/main/AndroidManifest.xml"))
            .first { it.exists() }.readText(Charsets.UTF_8)
        val gradle = listOf(File("build.gradle.kts"), File("app/build.gradle.kts"))
            .first { it.exists() && it.readText().contains("applicationId") }.readText(Charsets.UTF_8)

        // Zero dangerous or normal permissions requested
        assertFalse("App must not declare any <uses-permission>", manifest.contains("<uses-permission"))
        // Hardened Android manifest flags (OWASP MASVS) + Google Play catalog metadata
        assertTrue("allowBackup must be false", manifest.contains("android:allowBackup=\"false\""))
        assertTrue("Android 12+ dataExtractionRules must be wired", manifest.contains("android:dataExtractionRules=\"@xml/data_extraction_rules\""))
        assertTrue("usesCleartextTraffic must be false", manifest.contains("android:usesCleartextTraffic=\"false\""))
        assertTrue("roundIcon must be declared for round OEM launchers", manifest.contains("android:roundIcon=\"@mipmap/ic_launcher\""))
        assertTrue(
            "Gyroscope must be declared optional so non-gyro Android devices stay eligible on Google Play",
            Regex("""android:name="android\.hardware\.sensor\.gyroscope"\s+android:required="false"""").containsMatchIn(manifest)
        )
        assertTrue("WallpaperService must require BIND_WALLPAPER", manifest.contains("android:permission=\"android.permission.BIND_WALLPAPER\""))
        assertTrue("WallpaperService must support Direct Boot", manifest.contains("android:directBootAware=\"true\""))
        assertFalse("MainActivity must not lock portrait on Android 16+ large screens", manifest.contains("screenOrientation=\"portrait\""))
        // Android 13+ Dojo Mask adaptive + monochrome Material You icon exists in minSdk-26 clean mipmap-anydpi
        val adaptiveIcon = listOf(File("src/main/res/mipmap-anydpi/ic_launcher.xml"), File("app/src/main/res/mipmap-anydpi/ic_launcher.xml"))
            .first { it.exists() }.readText(Charsets.UTF_8)
        assertTrue("Adaptive icon must include monochrome layer for Material You", adaptiveIcon.contains("<monochrome"))
        assertTrue("Adaptive icon background must reference Dojo radial drawable", adaptiveIcon.contains("@drawable/ic_launcher_bg"))
        assertTrue(
            "Dojo adaptive background drawable must exist",
            File("src/main/res/drawable/ic_launcher_bg.xml").isFile ||
                File("app/src/main/res/drawable/ic_launcher_bg.xml").isFile
        )
        val fgIcon = listOf(File("src/main/res/mipmap-xxxhdpi/ic_launcher_fg.webp"), File("app/src/main/res/mipmap-xxxhdpi/ic_launcher_fg.webp"))
            .first { it.exists() }
        val monoIcon = listOf(File("src/main/res/mipmap-xxxhdpi/ic_launcher_mono.webp"), File("app/src/main/res/mipmap-xxxhdpi/ic_launcher_mono.webp"))
            .first { it.exists() }
        assertTrue("Dojo Mask xxxhdpi foreground icon must be present (> 10 KB)", fgIcon.length() > 10_000L)
        assertTrue("Dojo Mask xxxhdpi monochrome icon must be present (> 4 KB)", monoIcon.length() > 4_000L)
        assertTrue(
            "Wallpaper thumb must live in drawable-nodpi (no density scaling artifacts)",
            File("src/main/res/drawable-nodpi/wallpaper_thumb.webp").isFile ||
                File("app/src/main/res/drawable-nodpi/wallpaper_thumb.webp").isFile
        )
        // Google Play Store compliance, GitHub Pages & storefront assets
        val repoRoot = if (File("../PRIVACY_POLICY.md").isFile) File("..") else File(".")
        assertTrue("PRIVACY_POLICY.md must exist for Google Play compliance", File(repoRoot, "PRIVACY_POLICY.md").isFile)
        assertTrue("docs/.nojekyll must exist for GitHub Pages static delivery", File(repoRoot, "docs/.nojekyll").isFile)
        val pagesIndex = File(repoRoot, "docs/index.html")
        val pagesPrivacy = File(repoRoot, "docs/privacy-policy.html")
        val pagesPrivacyAlias = File(repoRoot, "docs/privacy-policy/index.html")
        for (htmlFile in listOf(pagesIndex, pagesPrivacy, pagesPrivacyAlias)) {
            assertTrue("Missing GitHub Pages file: ${htmlFile.path}", htmlFile.isFile)
            val html = htmlFile.readText(Charsets.UTF_8)
            assertTrue("${htmlFile.path} must identify com.shadowcouncildojo", html.contains("com.shadowcouncildojo"))
            assertTrue("${htmlFile.path} must identify Shadow Council Dojo", html.contains("Shadow Council Dojo"))
            assertFalse("${htmlFile.path} must contain zero external/inline <script> trackers", html.contains("<script", ignoreCase = true))
        }
        assertTrue("Play Store deployment guide must exist", File(repoRoot, "store/google-play/PLAY_STORE_DEPLOYMENT.md").isFile)

        fun readPngHeader(f: File): Triple<Int, Int, Int> {
            assertTrue("Missing PNG asset: ${f.path}", f.isFile && f.length() > 32L)
            val b = f.inputStream().use { ins -> ByteArray(26).also { ins.read(it) } }
            assertTrue("Invalid PNG signature in ${f.name}", b[0] == 0x89.toByte() && b[1] == 0x50.toByte() && b[2] == 0x4E.toByte() && b[3] == 0x47.toByte())
            val w = ((b[16].toInt() and 0xFF) shl 24) or ((b[17].toInt() and 0xFF) shl 16) or ((b[18].toInt() and 0xFF) shl 8) or (b[19].toInt() and 0xFF)
            val h = ((b[20].toInt() and 0xFF) shl 24) or ((b[21].toInt() and 0xFF) shl 16) or ((b[22].toInt() and 0xFF) shl 8) or (b[23].toInt() and 0xFF)
            val colorType = b[25].toInt() and 0xFF // 2 = truecolor RGB (24-bit, no alpha)
            return Triple(w, h, colorType)
        }

        val playIcon = File(repoRoot, "store/google-play/play-store-icon-512.png")
        val (iw, ih, ict) = readPngHeader(playIcon)
        assertTrue("Play Store icon must be 512x512 RGB (no alpha), got ${iw}x${ih} ct=$ict", iw == 512 && ih == 512 && ict == 2)
        assertTrue("Play Store icon must be <= 1 MB", playIcon.length() <= 1_048_576L)

        val featGraphic = File(repoRoot, "store/google-play/feature-graphic-1024x500.png")
        val (fw, fh, fct) = readPngHeader(featGraphic)
        assertTrue("Feature graphic must be 1024x500 RGB (no alpha), got ${fw}x${fh} ct=$fct", fw == 1024 && fh == 500 && fct == 2)
        assertTrue("Feature graphic must be <= 15 MB", featGraphic.length() <= 15 * 1_048_576L)

        val shotsDir = File(repoRoot, "store/google-play/screenshots")
        val shots = shotsDir.listFiles { f -> f.isFile && f.name.endsWith(".png") }?.sortedBy { it.name }.orEmpty()
        assertTrue("Expected at least 6 Play Store screenshots (5 phone + 1 tablet), found ${shots.size}", shots.size >= 6)
        for (shot in shots) {
            val (sw, sh, sct) = readPngHeader(shot)
            val minDim = minOf(sw, sh)
            val maxDim = maxOf(sw, sh)
            assertTrue("${shot.name} must be 24-bit RGB PNG (no alpha), got ct=$sct", sct == 2)
            assertTrue("${shot.name} dimensions ${sw}x${sh} must be in 320..3840 px", minDim >= 320 && maxDim <= 3840)
            assertTrue("${shot.name} aspect ratio ${maxDim}/${minDim} exceeds Google Play 2:1 limit", maxDim <= minDim * 2)
            assertTrue("${shot.name} exceeds 8 MB Google Play screenshot limit", shot.length() <= 8 * 1_048_576L)
        }
        // Google Play 2026 targetSdk >= 36 & strict zero-warning lint enforcement
        assertTrue("targetSdk must be >= 36 for Google Play production", Regex("""targetSdk\s*=\s*(3[6-9]|[4-9]\d)""").containsMatchIn(gradle))
        assertTrue("Lint must enforce warningsAsErrors = true", gradle.contains("warningsAsErrors = true"))
        // Choreographer VSync + EGL_CONTEXT_LOST auto-recovery + thermal listener + onZoomChanged present
        val svc = listOf(
            File("src/main/java/com/shadowcouncildojo/livewallpaper/DojoWallpaperService.kt"),
            File("app/src/main/java/com/shadowcouncildojo/livewallpaper/DojoWallpaperService.kt")
        ).first { it.exists() }.readText(Charsets.UTF_8)
        assertTrue("Service must drive frames via Choreographer", svc.contains("Choreographer.getInstance()"))
        assertTrue("Service must auto-recover on EGL_CONTEXT_LOST", svc.contains("scheduleRecovery()"))
        assertTrue("Service must override onZoomChanged", svc.contains("override fun onZoomChanged("))
        assertTrue("Service must override onSurfaceRedrawNeeded for MIUI/Keyguard lock-screen wake", svc.contains("override fun onSurfaceRedrawNeeded("))
        assertTrue("Service must use WallpaperLifecycleReducer to prevent sleep/wake lockouts", svc.contains("WallpaperLifecycleReducer()"))
        assertTrue("Service must verify surface.isValid before drawing", svc.contains("surface.isValid"))
        assertTrue("Service must listen to thermal status", svc.contains("OnThermalStatusChangedListener"))
        assertTrue("Service must call notifyColorsChanged", svc.contains("notifyColorsChanged()"))
        // Android 12+ D2D exclusion file exists and blocks device-transfer
        val rules = listOf(File("src/main/res/xml/data_extraction_rules.xml"), File("app/src/main/res/xml/data_extraction_rules.xml"))
            .first { it.exists() }.readText(Charsets.UTF_8)
        assertTrue("D2D transfer exclusion missing", rules.contains("<device-transfer>") && rules.contains("<exclude domain=\"root\" path=\".\" />"))
        // Tapjacking mitigation on Settings root view
        val mainAct = listOf(
            File("src/main/java/com/shadowcouncildojo/livewallpaper/MainActivity.kt"),
            File("app/src/main/java/com/shadowcouncildojo/livewallpaper/MainActivity.kt")
        ).first { it.exists() }.readText(Charsets.UTF_8)
        assertTrue("Tapjacking filterTouchesWhenObscured must be enabled", mainAct.contains("filterTouchesWhenObscured = true"))
        // Gradle wrapper SHA-256 pinning & CI supply-chain hardening
        val wrapperProps = listOf(File("../gradle/wrapper/gradle-wrapper.properties"), File("gradle/wrapper/gradle-wrapper.properties"))
            .first { it.exists() }.readText(Charsets.UTF_8)
        assertTrue("Gradle distributionSha256Sum must be pinned", Regex("""distributionSha256Sum=[0-9a-f]{64}""").containsMatchIn(wrapperProps))
        val ci = listOf(File("../.github/workflows/android-ci.yml"), File(".github/workflows/android-ci.yml"))
            .first { it.exists() }.readText(Charsets.UTF_8)
        assertTrue("CI must enforce top-level empty permissions", ci.contains("permissions: {}"))
        assertTrue("CI must disable checkout credential persistence", ci.contains("persist-credentials: false"))
        assertTrue("CI must validate Gradle wrapper JAR", ci.contains("gradle/actions/wrapper-validation@"))

        // Google Play CD workflow supply-chain & secret isolation invariants
        val playCd = File(repoRoot, ".github/workflows/play-store-release.yml").readText(Charsets.UTF_8)
        assertTrue("Play CD must target com.shadowcouncildojo", playCd.contains("packageName: com.shadowcouncildojo"))
        assertTrue("Play CD must enforce top-level empty permissions", playCd.contains("permissions: {}"))
        assertTrue("Play CD must disable checkout credential persistence", playCd.contains("persist-credentials: false"))
        assertTrue("Play CD must validate Gradle wrapper JAR", playCd.contains("gradle/actions/wrapper-validation@"))
        assertFalse("Play CD must never run on untrusted pull_request triggers", playCd.contains("pull_request"))
        assertTrue(
            "Play CD must pin r0adkll/upload-google-play to an immutable 40-hex commit SHA",
            Regex("""r0adkll/upload-google-play@[0-9a-f]{40}\b""").containsMatchIn(playCd)
        )
        assertTrue("Play CD must shred ephemeral keystore in always() cleanup", playCd.contains("shred -u \"\$RUNNER_TEMP/release.jks\""))
        val whatsNew = File(repoRoot, "store/google-play/whatsnew/whatsnew-en-US")
        assertTrue("Play CD whatsnew-en-US must exist", whatsNew.isFile)
        val whatsNewLen = whatsNew.readText(Charsets.UTF_8).trim().length
        assertTrue("whatsnew-en-US ($whatsNewLen chars) must be 1..500 chars for Google Play", whatsNewLen in 1..500)
        // Zero third-party runtime dependencies + hardened APK packaging
        assertFalse("Zero third-party implementation() runtime deps allowed", Regex("""\bimplementation\s*\(""").containsMatchIn(gradle))
        assertTrue("Legacy v1 JAR signing must stay disabled for minSdk 26+", gradle.contains("enableV1Signing = false"))
        assertTrue("Play dependenciesInfo block must be excluded", gradle.contains("includeInApk = false"))
        assertTrue("VCS metadata leak must be disabled", gradle.contains("vcsInfo"))
    }
}
