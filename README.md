# Condeco V2 Room Screen

Tools and documentation to turn Condeco V2 meeting room screens (NXP i.MX6
DualLite, Android 8.0, 8 GB eMMC, 1280x800) into general-purpose tablets, for
example a Home Assistant dashboard with a controllable status LED.

No soldering and no serial console needed: the DIP switch behind the cover puts
the SoC into USB download mode, everything else runs over micro-USB.

## Contents
| Folder | Content |
|---|---|
| [`provision/`](provision/) | **Condeco Toolbox** (`condeco-toolbox.sh`): eMMC backup, ADB access, vendor updates off, apps, orientation and launcher, navigation buttons, autostart, touch rotation fix, LED daemon. See [`provision/README.md`](provision/README.md). |
| [`led-app/`](led-app/) | **Room Screen LED**: app plus shell daemon for the RGB status LED, local UI, HTTP API with token, Home Assistant light over MQTT. See [`led-app/README.md`](led-app/README.md). |
| [`docs/`](docs/) | [`Stand.md`](docs/Stand.md): complete project log in German (hardware, serial console, U-Boot, eMMC backup, boot images, SELinux findings, every test). [`fastboot-uboot.md`](docs/fastboot-uboot.md): how the patched U-Boot files were made. [`logs/`](docs/logs/): serial console logs (stock boot, U-Boot session, USB-loaded U-Boot). |

## Quick start (new tablet)
1. Linux PC with `android-tools`, `imx-usb-loader`, `python`, `cpio`, `sudo`, optional `e2fsprogs`; install `provision/99-imx-condeco.rules` to `/etc/udev/rules.d/`.
2. Download Cromite 138 into `provision/apks/` (see [`provision/apks/README.md`](provision/apks/README.md)).
3. Tablet: open the cover, DIP switch to download mode (`Off, On, Off, Off`), micro-USB to the PC, 12V.
4. `cd provision && ./condeco-toolbox.sh` and follow "Typical run on a new tablet" in [`provision/README.md`](provision/README.md).

## What is not in this repository
- eMMC backups and the per-device folders (`provision/backups/`, `provision/devices/`): private, large, created by the toolbox.
- Stock Condeco firmware images. The toolbox reads each tablet's own boot partition.
- Cromite APK (138 MB, over the GitHub file limit): download link and checksum in `provision/apks/README.md`.

Private details in the docs and logs are replaced by placeholders: device serials
(`SERIAL-TABLET-1`, `SERIAL-TABLET-2`), MAC addresses (`MAC-REDACTED`), local IP
addresses (`<tablet-ip>`, `<broker-ip>`, …) and the dashboard URL (`ha.example.lan`).

## Third-party files
| File | Origin | License |
|---|---|---|
| `provision/images/uboot.imx` | stock U-Boot 2017.03 read from boot0 of a Condeco V2 (NXP `uboot-imx`) | GPL-2.0 |
| `provision/images/uboot-ums.imx`, `uboot-fastboot.imx` | the same with a 12-byte patch of the default boot command | GPL-2.0 |
| `provision/apks/lawnchair.apk` | Lawnchair 1.2.0.1884 | GPL-3.0 |
| `provision/apks/virtualsoftkeys.apk` | VirtualSoftKeys 0.2.0.180212.1, F-Droid | Apache-2.0 |

U-Boot is GPL-2.0. Before this repository is ever made public, link the
corresponding source (NXP `uboot-imx`, Android O 8.0 BSP) to meet the license.
