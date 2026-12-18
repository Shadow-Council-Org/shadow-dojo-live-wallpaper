# Privacy Policy — Shadow Council Dojo: Aurora Oni Live Wallpaper

**Effective Date:** December 18, 2026  
**Developer:** Shadow Council Dojo (`com.shadowcouncildojo.livewallpaper`)  
**Contact:** https://www.shadowcouncildojo.com

## 1. Summary

**Shadow Council Dojo — Aurora Oni Live Wallpaper** does **not** collect, store, transmit, sell, or share any personal or non-personal user data.

- **Zero Android Permissions:** The application requests no Android permissions (no internet, no location, no camera, no microphone, no storage, no contacts, no advertising ID).
- **Zero Network Access:** The application operates 100% offline. It makes zero outbound or inbound network connections.
- **Zero Third-Party SDKs or Analytics:** The application contains zero advertising networks, crash-reporting trackers, telemetry libraries, or third-party runtime dependencies.

## 2. Local On-Device Storage & Sensors

- **Wallpaper Preferences:** Visual customization settings (shader intensity sliders, active preset, gyro toggle, parallax strength, and frame-rate preference) are stored exclusively on your device in private Android Device-Protected `SharedPreferences` (`MODE_PRIVATE`, `allowBackup="false"`, excluded from cloud backup and device-to-device transfer). These settings never leave your device and are permanently deleted if you uninstall the application.
- **Motion Sensors (Optional):** When *Gyro Tilt Parallax* is enabled, the application reads real-time device orientation quaternions (`TYPE_GAME_ROTATION_VECTOR` / `TYPE_ROTATION_VECTOR` / `TYPE_GRAVITY`) strictly in volatile memory while the wallpaper is visible on screen to compute subtle visual parallax. Sensor readings are never recorded, stored, logged, or transmitted, and the sensor listener is automatically unregistered whenever the wallpaper is hidden or the screen turns off.

## 3. Children's Privacy

Because this application collects zero personal data from any user of any age, it complies with COPPA, GDPR, and Google Play's Families and User Data policies.

## 4. Changes to This Policy

If future versions introduce any feature requiring data handling or network access, this Privacy Policy will be updated prior to release and reflected in the Google Play Data Safety section.

## 5. Contact

For privacy inquiries, contact Shadow Council Dojo via https://www.shadowcouncildojo.com.
