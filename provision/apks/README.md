# APKs

APKs in this folder are offered by "4) Apps > Install" of the toolbox.

| File | App | Note |
|---|---|---|
| `room-screen-led.apk` | Room Screen LED 0.2 (`org.roomscreen.led`) | built from `../../led-app/` |
| `lawnchair.apk` | Lawnchair 1.2.0.1884 (`ch.deletescape.lawnchair`) | launcher; enable Settings > Behavior > Screen rotation |
| `virtualsoftkeys.apk` | VirtualSoftKeys 0.2.0.180212.1 (`tw.com.daxia.virtualsoftkeys`) | navigation buttons; enable with "5) Mods > Navigation buttons" |
| `cromite.apk` | Cromite 138.0.7204.97 (`org.cromite.cromite`) | **not in the repository**, download below |

## Cromite (browser for the dashboard)
Cromite 138 is the last Chromium-based browser that still runs on Android 8
(API 26); newer versions need Android 10 and fail with `INSTALL_FAILED_OLDER_SDK`.
The APK is 138 MB, over the GitHub file limit, so it is not checked in.

- Release: https://github.com/uazo/cromite/releases/tag/v138.0.7204.97-418943de425329115e0783375c12ee5aec36e2b6
- Asset: `arm_ChromePublic.apk` (armeabi-v7a), 137,951,206 bytes
- SHA-256: `b0450dc7b97390e569efd02cec382fe6a64a4de3ff35b28763c93d6b2dd25779`

```bash
gh release download v138.0.7204.97-418943de425329115e0783375c12ee5aec36e2b6 \
    -R uazo/cromite -p arm_ChromePublic.apk -O cromite.apk
sha256sum cromite.apk
```
