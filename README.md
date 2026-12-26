# PocketPad Native Android App (Kotlin)

This native Android client connects directly to the Python `server.py` host over WebSocket on your local Wi-Fi, Phone Hotspot, Windows Mobile Hotspot, or USB Tethering cable.

## Native Extras Over Browser Mode
- **Hardware volume keys as mouse clicks:** Volume Up = Left Click, Volume Down = Right Click.
- **Screen-on keepalive:** Prevents Android from sleeping mid-presentation.
- **Tactile haptic feedback** on taps and clicks.
- **Saves last host IP & 6-digit PIN** automatically via SharedPreferences.
- **60 Hz batched relative deltas** with pointer acceleration + automatic reconnect.

## Option A — Build `.apk` Free in the Cloud (No Android Studio Needed)
1. Unzip `pocketpad-android.zip`.
2. Create a new repository on GitHub and upload all files from inside `pocketpad-android/` (including the hidden `.github/workflows/build-apk.yml`).
3. Open the **Actions** tab on GitHub and wait ~2 minutes for **Build PocketPad APK** to finish.
4. Click the completed run, download **`pocketpad-debug-apk`**, unzip it to get **`app-debug.apk`**, transfer to your Android phone, and tap to install (allow "Install unknown apps" for your browser/files app).

## Option B — Build `.apk` Locally in Android Studio
1. Open Android Studio -> **Open** -> select the unzipped `pocketpad-android/` folder.
2. Wait for Gradle Sync to complete.
3. Click **Build -> Build Bundle(s) / APK(s) -> Build APK(s)**.
4. Grab the APK from `app/build/outputs/apk/debug/app-debug.apk` or click **Run** with your Android phone connected via USB Debugging.

## Connecting to Your Laptop
1. Run `python server.py --port 8765` on your computer.
2. Enter your laptop's IP + port (for example `192.168.137.1:8765` on Windows Hotspot or the USB tether IP printed first) and the **6-digit PIN**.
3. Tap **Connect**.
