# Google Play Store Deployment Kit — Shadow Council Dojo (`v1.5.2`, `versionCode = 8`)

All submission artifacts, listing copy, compliance declarations, and cryptographic verification steps required to publish `com.shadowcouncildojo` on Google Play Console (2026 policy compliant, `targetSdk = 36`, Android 8.0–16).

---

## 1. Ready-to-Upload Artifacts

| Artifact | Path | Spec & Limits |
|---|---|---|
| **Signed Android App Bundle** | `app/build/outputs/bundle/release/app-release.aab` | Play Upload-signed (`RSA-4096`), `applicationId = "com.shadowcouncildojo"`, `minSdk = 26`, `targetSdk = 36`, `versionCode = 8`, `versionName = "1.5.2"`, R8 minified + shrunk, `proguard.map` embedded inside `BUNDLE-METADATA/com.android.tools.build.obfuscation/proguard.map`, `0` `.so` native libs (`16 KB` page-size compliant). |
| **App Icon (512 px)** | `store/google-play/play-store-icon-512.png` | `512×512` 24-bit RGB PNG, `< 1 MB`, full-bleed square (no baked rounded corners — Google Play applies dynamic masking). |
| **Feature Graphic** | `store/google-play/feature-graphic-1024x500.png` | `1024×500` 24-bit RGB PNG, `< 15 MB`, `>= 120 px` outer text safe margins. |
| **Phone Screenshots (5×)** | `store/google-play/screenshots/01_dojo_default.png` … `05_amoled_stealth.png` | `1080×1920` (9:16 portrait, 24-bit RGB PNG, `<= 2:1` Play Console limit), authentic live OpenGL ES 3.0 + Settings Studio captures. |
| **10-inch Tablet Screenshot** | `store/google-play/screenshots/06_tablet_landscape.png` | `1920×1200` (16:10 landscape, 24-bit RGB PNG), authentic live OpenGL ES 3.0 capture. |
| **Privacy Policy (GitHub Pages)** | `docs/privacy-policy.html` (`docs/privacy-policy/index.html`) | Public HTTPS: `https://shadow-council-org.github.io/shadow-dojo-live-wallpaper/privacy-policy.html` (and `/privacy-policy/`, HTTP 200 without login). |
| **Checksums** | `store/google-play/SHA256SUMS.txt` | SHA-256 receipts for `app-release.aab`, `app-release.apk`, and store graphics. |

---

## 2. Main Store Listing Copy (Play Console Limits Verified)

### App Name (`29 / 30` chars)
```text
Shadow Council Dojo Wallpaper
```

### Short Description (`75 / 80` chars)
```text
OpenGL ES 3.0 Aurora Oni live wallpaper with 3D gyro parallax and zero ads.
```

### Full Description (`2,014 / 4,000` chars)
```text
Transform your Android home screen and lock screen with the official Shadow Council Dojo Aurora Oni Live Wallpaper. Built from the ground up with pure Android SDK and a custom 3-pass OpenGL ES 3.0 shader engine, it renders flowing Aurora Borealis curtains that condense directly into the Dojo Oni mask above the moonlit Torii sanctuary.

KEY VISUAL FEATURES
• Procedural Aurora Oni Mask: Interleaved-gradient aurora rays rise smoothly out of the Dojo Oni silhouette with customizable intensity, teal-to-violet spectrum blend, crispness, and ray reach.
• Layered Volumetric Smoke: Soft purple mist drifts upward strictly behind crisp foreground pagoda and Torii silhouettes without obscuring dark foreground geometry.
• Optional Satsui no Hadou Mode: Activate dark-ki aura waves, rising embers, and interactive touch-ripple surges with a single preset tap.
• 3D Gyroscope Depth Parallax: Gimbal-lock-free quaternion tilt tracking shifts sky, mask, and sanctuary planes subtly as you move your phone and gently re-centers to your natural viewing posture.
• 4 Curated Presets + Full Tuning Studio: Switch instantly between Dojo Default, Satsui, Aurora Sanctuary, and AMOLED Stealth, or fine-tune 10 live GLSL shader parameters, mask scale/height, lock-screen clock alignment guide, and drifting maple leaves.

ENGINEERED FOR PERFORMANCE & BATTERY LIFE
• 3-Pass Adaptive OpenGL ES 3.0 Pipeline: Runs smoothly at 60 FPS on modern phones and automatically scales down to stay fluid on older or entry-level devices.
• Zero Background Drain: Rendering and orientation sensors pause immediately when the screen turns off or another app covers the home screen.
• Battery Saver, Thermal & Direct Boot Aware: Automatically drops to 30 FPS under Battery Saver or thermal throttling, supports dynamic Material You system colors, and renders your saved preset immediately after reboot.

PRIVACY BY DESIGN
• Zero Android Permissions Requested
• 100% Offline — No Network Access
• Zero Ads, Analytics, Trackers, or Third-Party SDKs
```

### Release Notes — `v1.5.1` (`323 / 500` chars)
```text
• Fixed lock-screen wake rendering (onSurfaceRedrawNeeded + MIUI sleep/wake deadlock guard)
• Added built-in POCO / Xiaomi MIUI & HyperOS Lock Screen Fix guide with 1-tap Wallpapers & Battery settings shortcuts
• Official Shadow Council Dojo Mask adaptive & Material You monochrome icons + clean borderless picker thumbnail
```

### Store Settings & Categorization
- **App or game:** App
- **Category:** Personalization
- **Tags:** Live wallpaper, Personalization, Abstract, Dark, Minimalist
- **Free or Paid:** Free (no in-app purchases, no ads)
- **Website:** `https://www.shadowcouncildojo.com`
- **Support email:** Use your Shadow Council Dojo Play Console contact email

---

## 3. App Content & Policy Declarations (Play Console)

| Play Console Section | Exact Declaration | Grounded Proof in Codebase |
|---|---|---|
| **Privacy Policy URL** | `https://shadow-council-org.github.io/shadow-dojo-live-wallpaper/privacy-policy.html` | Public GitHub Pages endpoint (`main` `/docs`, HTTPS enforced, HTTP 200, zero login wall, zero scripts). |
| **App Access** | All functionality is available without special access | Zero login, zero paywall, zero region lock. |
| **Ads** | **No**, my app does not contain ads | `0` ad SDKs, `0` runtime dependencies (`app/build.gradle.kts`). |
| **Content Rating (IARC)** | Complete questionnaire -> **Everyone / PEGI 3 / USK 0** | Non-violent stylized Oni artwork, zero UGC, zero chat, zero internet, zero purchases. |
| **Target Audience** | `13–15`, `16–17`, `18+` (or `All ages` — compliant either way since 0 data collected; selecting `13+` avoids Google Play Families Self-Certification review delays unless targeting children explicitly). | Zero personal data collection, zero ads. |
| **News Apps** | No | Personalization live wallpaper. |
| **COVID-19 / Health Apps** | None | Not applicable. |
| **Data Safety** | **Does your app collect or share any of the required user data types?** -> **No** | `0` `<uses-permission>` entries in `AndroidManifest.xml`, `allowBackup="false"`, `dataExtractionRules` excludes cloud backup & D2D transfer, `0` third-party SDKs, volatile in-memory gyro only. |
| **Advertising ID** | **No** | No `AD_ID` permission or Play Services Ads library. |
| **Government Apps** | No | Independent studio (`Shadow Council Dojo`). |
| **Financial Features** | None | Free utility, no transactions. |

---

## 4. Play App Signing & Upload Procedure

1. **Create App in Google Play Console:**
   - Open [Google Play Console](https://play.google.com/console) -> **Create app**.
   - Enter App name (`Shadow Council Dojo Wallpaper`), Default language (`English (United States)`), App (`App`), Free (`Free`).
2. **Play App Signing (Mandatory for New Apps):**
   - On first release track creation, Google Play enables **Play App Signing** automatically.
   - Choose **"Let Google manage and protect your app signing key"** (recommended default).
   - Your local keystore (`shadow-dojo-live-wallpaper-release.jks`, alias `shadow-dojo-release`) automatically becomes your **Upload Key** when you upload `app-release.aab`.
   - Keep an encrypted offline backup of `shadow-dojo-live-wallpaper-release.jks` + passwords; never commit `keystore.properties` or `.jks` to Git.
3. **Upload Bundle & Verify Deobfuscation Map:**
   - Upload `app/build/outputs/bundle/release/app-release.aab` to your target track (**Internal testing** -> **Closed testing** -> **Production**).
   - Verify Play Console detects:
     - `Version code: 8 (1.5.2)`
     - `Target SDK: 36 (Android 16)` / `Min SDK: 26 (Android 8.0)`
     - `ReTrace / ProGuard mapping file`: **Automatically uploaded** from `BUNDLE-METADATA/com.android.tools.build.obfuscation/proguard.map`.
     - `16 KB page size`: **Compatible** (`0` native `.so` libraries).
4. **Testing Track Requirement (Google Play 2024–2026 Policy):**
   - **Organization Developer Account:** May proceed directly after Internal testing to Production review.
   - **Personal Developer Account (created after Nov 13, 2023):** Must run a **Closed testing** track with at least **12 opted-in testers continuously for 14 days** before Production access unlocks. Start Closed Testing immediately after uploading `v1.5.2` (`versionCode = 8`).
5. **Pre-Launch Report Check:**
   - Upload to **Internal testing** first to trigger Google Play's automated Firebase Test Lab **Pre-launch report** across physical OEM devices, confirm `0` crashes / `0` accessibility / `0` security warnings, then promote the exact signed bundle to Closed Testing / Production.

---

## 5. Automated GitHub Actions -> Google Play CI/CD Pipeline

The hardened CD workflow `.github/workflows/play-store-release.yml` builds, verifies, signs, audits (`jarsigner`, `apksigner`, `16 KB` `zipalign`, `proguard.map`, `0` `.so`), and uploads `app-release.aab` + `mapping.txt` + `store/google-play/whatsnew/whatsnew-en-US` automatically on every `v*` tag push (to `internal`) or on-demand via **Actions -> Google Play Release CD -> Run workflow** (`internal`, `alpha`, `beta`, `production`).

### One-Time Prerequisites (Google Play 2026 Policy)
1. **Manual First Upload Required:** Google Play's Android Developer API requires the very first `.aab` of a brand-new app to be uploaded manually once in Play Console (**Test and release -> Testing -> Internal testing -> Create new release**). All subsequent releases (`versionCode = 9+`) publish automatically via CI/CD.
2. **Create Google Cloud Service Account & Enable Play Developer API:**
   - Open [Google Cloud Console](https://console.cloud.google.com/) -> create/select project -> **APIs & Services -> Library** -> enable **Google Play Android Developer API** (`androidpublisher.googleapis.com`).
   - Go to **IAM & Admin -> Service Accounts -> Create Service Account** (e.g., `play-publisher-ci`, zero GCP IAM roles required) -> **Keys -> Add key -> Create new key -> JSON** -> download the `.json` key file.
3. **Invite Service Account in Google Play Console (2026 Flow):**
   - Open [Google Play Console](https://play.google.com/console) -> **Users and permissions -> Invite new users**.
   - Paste the Service Account email (`...@<project>.iam.gserviceaccount.com`).
   - Under **App permissions**, add **Shadow Council Dojo Wallpaper** and enable **Releases** permissions (*View app information*, *Release to testing tracks*, *Release apps to production, exclude devices, and use Play App Signing*) -> **Invite user**.
4. **Add the Single Remaining GitHub Secret (`PLAY_SERVICE_ACCOUNT_JSON`):**
   - The 4 Android upload-signing secrets (`RELEASE_KEYSTORE_BASE64`, `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS`, `RELEASE_KEY_PASSWORD`) are already configured on `Shadow-Council-Org/shadow-dojo-live-wallpaper`.
   - Upload the downloaded JSON key (never commit it to Git):
     ```powershell
     Get-Content -Raw "C:\path\to\play-service-account.json" | gh secret set PLAY_SERVICE_ACCOUNT_JSON --repo Shadow-Council-Org/shadow-dojo-live-wallpaper
     ```
5. **Release Flow Going Forward:**
   - Bump `versionCode` + `versionName` in `app/build.gradle.kts` and update `store/google-play/whatsnew/whatsnew-en-US` (`<= 500` chars).
   - Push a tag (`git tag -a v1.5.2 -m "..." && git push origin v1.5.2`) -> **Google Play Release CD** automatically publishes to **Internal testing**; use **Run workflow** to promote/deploy to `alpha`, `beta`, or `production` (select `status: draft` if the app is still in Play Console initial Draft state).

