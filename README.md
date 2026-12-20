# HomeCam

Turns an old Android phone (Android 5.0+) into a password-protected security camera.
No cloud, no subscription. Watch from any browser.

## How it works
- The old phone runs a small web server and streams its camera (MJPEG).
- On the same Wi-Fi, open `http://PHONE-IP:8080` in any browser. Username `admin`, password is set in the app.
- Runs as a foreground service with CPU and Wi-Fi locks, so it keeps streaming with the screen off.

## Get the APK (pick one)

### A) GitHub (no PC software needed)
1. Create a free GitHub account and a new empty repository.
2. Upload all files from this folder (keep the folder structure, including `.github`).
3. Open the repository's **Actions** tab, wait for "Build APK" to finish (a few minutes).
4. Open the finished run, download the **HomeCam-apk** artifact, unzip it and install `app-debug.apk` on the old phone (allow "install unknown apps").

### B) Android Studio (on a PC)
1. Install Android Studio, choose **Open** and select this folder.
2. Let Gradle sync, then **Build > Build APK(s)**.

## Using it
1. Plug the old phone into power, connect to home Wi-Fi.
2. Open HomeCam, set a password (6+ characters), tap **Start camera**, allow permissions.
3. Set battery usage for HomeCam to **Unrestricted** in Android settings.
4. On another device (same Wi-Fi) open the address shown in the app.

## Watching from outside the house
Do not open router ports (this server uses plain HTTP). Install the free **Tailscale**
app on both phones and use the old phone's Tailscale IP: `http://100.x.y.z:8080`.

## Not included yet (possible next steps)
Motion detection and alerts, recording to storage, audio, HTTPS, start on boot.
