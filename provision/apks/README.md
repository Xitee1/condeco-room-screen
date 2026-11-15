# APKs

APKs in this folder are offered by "4) Apps > Install" of the toolbox.

| File | App | Note |
|---|---|---|
| `room-screen-led.apk` | Room Screen LED 0.11 (`org.roomscreen.led`) | built from `../../led-app/` |
| `lawnchair.apk` | Lawnchair 1.2.0.1884 (`ch.deletescape.lawnchair`) | launcher; enable Settings > Behavior > Screen rotation; **not in the repository**, download below |
| `virtualsoftkeys.apk` | VirtualSoftKeys 0.2.0.180212.1 (`tw.com.daxia.virtualsoftkeys`) | navigation buttons; enable with "5) Mods > Navigation buttons"; **not in the repository**, download below |
| `cromite.apk` | Cromite 138.0.7204.97 (`org.cromite.cromite`) | **not in the repository**, download below |
| `webview.apk` | Android System WebView 138.0.7204.63 (`com.android.webview`) | **not in the repository**, download and re-sign below |
| `fully-kiosk.apk` | Fully Kiosk Browser 1.61.4 (`de.ozerov.fully`) | **not in the repository**, download below |

## Lawnchair (launcher)
Lawnchair 1.2 runs on Android 8 and can rotate the home screen. GPL-3.0, source in
the same repository.

- Release: https://github.com/LawnchairLauncher/lawnchair/releases/tag/1.2.0.1884
- Asset: `Lawnchair-1.2.0.1884.apk`, 4,252,894 bytes
- SHA-256: `47525c98210fe738414ec2d77d170a51f0ced55ed624499ae2ab9cf804d4865d`

```bash
curl -L -o lawnchair.apk \
    https://github.com/LawnchairLauncher/lawnchair/releases/download/1.2.0.1884/Lawnchair-1.2.0.1884.apk
sha256sum lawnchair.apk
```

## VirtualSoftKeys (navigation buttons)
Draws back, home and recents buttons, because the Condeco build has no navigation
bar. Apache-2.0, from F-Droid.

- F-Droid: https://f-droid.org/packages/tw.com.daxia.virtualsoftkeys/
- File: `tw.com.daxia.virtualsoftkeys_10.apk`, 1,905,985 bytes
- SHA-256: `906da7b19525db9424118a057bed3bd26cbbc3d0d14e5fdcfc1d3369f854dfe7`

```bash
curl -L -o virtualsoftkeys.apk https://f-droid.org/repo/tw.com.daxia.virtualsoftkeys_10.apk
sha256sum virtualsoftkeys.apk
```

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

## System WebView (needed by Fully Kiosk)
The firmware ships WebView 58, too old for the Home Assistant frontend. The
system WebView is signed with the public NXP test key of the i.MX BSP, so a
current WebView re-signed with that key installs as an update of the system
app. Only `com.android.webview` is accepted as WebView provider.

WebView 138 is the last version for Android 8 (API 26). The LineageOS prebuilt
has the right package name and armeabi-v7a code:

- Repository: https://github.com/LineageOS/android_external_chromium-webview_prebuilt_arm
- Commit: `b2639126d02b` "Update Chromium Webview arm to 138.0.7204.63"
- File: `webview.apk` (Git LFS on review.lineageos.org), 90,257,078 bytes
- SHA-256: `b7268786318f404bdad53eaaec889619ff30100b935541a9e393e32efed3cf11`

NXP test key (`testkey.pk8`, `testkey.x509.pem`), certificate SHA-256
`deef72a01857cb3292bfd38f378cca1a0c3bcca14bb1f1789391528c7d81a492`:

- https://github.com/boundarydevices/android_device_fsl/tree/boundary-imx-o8.0.0_1.0.0-ga/common/security

```bash
# the LFS server returns a download link that is valid for 60 seconds
url=$(curl -s -X POST \
    -H "Accept: application/vnd.git-lfs+json" -H "Content-Type: application/vnd.git-lfs+json" \
    https://review.lineageos.org/LineageOS/android_external_chromium-webview_prebuilt_arm.git/info/lfs/objects/batch \
    -d '{"operation":"download","transfers":["basic"],"objects":[{"oid":"b7268786318f404bdad53eaaec889619ff30100b935541a9e393e32efed3cf11","size":90257078}]}' \
    | python3 -c 'import json,sys; print(json.load(sys.stdin)["objects"][0]["actions"]["download"]["href"])')
curl -o webview-lineage.apk "$url"
sha256sum webview-lineage.apk
base=https://raw.githubusercontent.com/boundarydevices/android_device_fsl/boundary-imx-o8.0.0_1.0.0-ga/common/security
curl -O "$base/testkey.pk8" -O "$base/testkey.x509.pem"
apksigner sign --key testkey.pk8 --cert testkey.x509.pem --min-sdk-version 26 \
    --out webview.apk webview-lineage.apk
apksigner verify --print-certs webview.apk
```

Install `webview.apk` with "Apps > Install". Check the result with
`adb shell dumpsys webviewupdate` (current WebView package 138.0.7204.63).
Without the re-signing the install fails because the signature does not match
the system app. Revert with `adb uninstall com.android.webview`: this removes
only the update, WebView 58 stays in `/system`.

## Fully Kiosk Browser (dashboard)
Shows the dashboard in real fullscreen. Needs the System WebView above.

- Download page: https://www.fully-kiosk.com/docs/en/getting-started/downloads
- File: https://www.fully-kiosk.com/files/2026/10/Fully-Kiosk-Browser-v1.61.4.apk, 7,395,749 bytes
- SHA-256: `42df2da1ef35074611159e1b07c7d16a442ba72079b652d1dd7d5168aa43dec7`

First start: enter the dashboard address as start URL (fullscreen is on by
default) and log in to Home Assistant. Start after boot: "Autostart > An app >
`de.ozerov.fully`", then "Permanently flash".
