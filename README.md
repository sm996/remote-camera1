# HomeCam

Turns an old Android phone (Android 5.0+) into a password-protected security camera.
Local viewing needs no cloud account. Optional remote relay uses a free Cloudflare account.

## How it works
- The old phone runs a small web server and streams its camera (MJPEG).
- On the same Wi-Fi, open `http://PHONE-IP:8080` in any browser. Username `admin`, password is set in the app.
- Runs as a foreground service with CPU and Wi-Fi locks, so it keeps streaming with the screen off.

## Get the APK (pick one)

### A) GitHub
1. Create a free GitHub account and a new empty repository.
2. Upload all files from this folder (keep the folder structure, including `.github`).
3. Open the repository's **Actions** tab, wait for "Build APK" to finish (a few minutes).
4. Open the finished run and download **HomeCam-camera-apk** for the camera phone or **HomeCam-viewer-apk** for the viewing phone.

### B) Android Studio (on a PC)
1. Install Android Studio, choose **Open** and select this folder.
2. Let Gradle sync, then **Build > Build APK(s)**.

## Using it
1. Plug the old phone into power, connect to home Wi-Fi.
2. Open HomeCam, set a password (6+ characters), tap **Start camera**, allow permissions.
3. Set battery usage for HomeCam to **Unrestricted** in Android settings.
4. On another device (same Wi-Fi) open the address shown in the app.

## Using the Android viewer app
Install `viewer-debug.apk` on the phone you want to watch from. Connect that phone
to the same Wi-Fi and use the camera phone's local IP, port `8080`, username
`admin`, and the password set in HomeCam. For remote viewing, configure the
optional secure cloud relay below.

## Secure remote viewing without a VPN
HomeCam can relay encrypted frames through a free Cloudflare Workers Durable Object.
The relay does not store frames and does not have the key needed to decrypt them.
It forwards only while a viewer is connected, at up to 5 frames per second, with
up to two viewers. The Cloudflare Free plan has daily limits; if reached, the relay
may stop working until the quota resets. Do not upgrade the Cloudflare account to a
paid plan if you require zero hosting charges.

### Deploy the free relay
1. Create a free Cloudflare account.
2. In Cloudflare, create a custom API token with **Workers Scripts: Edit** and
   **Account Settings: Read** permissions. Copy the token and your Cloudflare account ID.
3. In the GitHub repository, open **Settings → Secrets and variables → Actions** and add
   repository secrets named `CLOUDFLARE_API_TOKEN` and `CLOUDFLARE_ACCOUNT_ID`.
4. Merge the setup PR, then open **Actions → Deploy HomeCam Relay → Run workflow** and
   confirm the deployment. These steps can be done in a phone browser; desktop-site mode
   may make the settings easier to find.
5. Open the finished deployment run and copy the `https://...workers.dev` URL from its log.
6. In HomeCam, enable **cloud relay**, enter that HTTPS URL, and start the camera.
   Use **Share pairing code** to send the code privately to the viewing phone.
7. In HomeCam Viewer, select **Connect through secure cloud relay**, enter the same
   HTTPS URL and pairing code, then tap **Watch live**.

The pairing code is secret. Anyone with it can try to join that camera room.
Frames are encrypted on the camera phone with AES-GCM before leaving the device;
the Worker sees connection metadata and encrypted bytes, not the video. The free
Cloudflare plan stops requests after its daily quota rather than charging for
overages. Limits and pricing can change; check Cloudflare's current
[Workers](https://developers.cloudflare.com/workers/platform/pricing/) and
[Durable Objects](https://developers.cloudflare.com/durable-objects/platform/pricing/)
pricing before deployment.

Same-Wi-Fi viewing remains available without deploying the relay. Do not open
router ports; the local server uses HTTP.

GitHub Actions publishes separate **HomeCam-camera-apk** and
**HomeCam-viewer-apk** artifacts.

## Keeping it running and protected
Tap the three buttons in the app once: background battery use, unrestricted mobile data
(works with Data Saver on), and uninstall protection (device administrator).
Stopping the camera in the app asks for the password.

Limits: uninstall protection is a normal Android device administrator. Anyone who knows
the phone's lock code can switch it off in Settings and then uninstall. Approval from
another device would need Android Enterprise / device-owner setup or an online account,
which this app does not have.

## Not included yet (possible next steps)
Motion detection and alerts, recording to storage, audio, HTTPS, start on boot.
