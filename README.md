# Condeco V2 Room Screen

Tools and documentation to turn Condeco V2 meeting room screens (NXP i.MX6
DualLite, Android 8.0, 8 GB eMMC, 1280x800) into general-purpose tablets, for
example a Home Assistant dashboard with a controllable status LED, a card reader and a display that can be switched off.

No soldering and no serial console needed: the DIP switch behind the cover puts
the SoC into USB download mode, everything else runs over micro-USB.

## Disclaimer
This is an independent hobby project. It is not affiliated with, endorsed by or
connected to Condeco, Eptura or NXP. All trademarks belong to their owners. No
firmware or proprietary software from these companies is distributed here (for
the U-Boot files see [U-Boot source](#u-boot-source)). Use at your own risk;
modifying your device may damage it.

## Contents
| Folder | Content |
|---|---|
| [`provision/`](provision/) | **Condeco Toolbox** (`condeco-toolbox.sh`): eMMC backup, ADB access, vendor updates off, apps, orientation and launcher, navigation buttons, autostart, touch rotation fix, LED daemon. See [`provision/README.md`](provision/README.md). |
| [`led-app/`](led-app/) | **Room Screen LED**: app plus shell daemon for the RGB status LED, the card reader and the display, local UI with settings and dark mode, HTTP API with token, Home Assistant light, card sensor and switches (screen, wake screen on touch, card types) over MQTT. See [`led-app/README.md`](led-app/README.md). |
| [`docs/`](docs/) | [`Stand.md`](docs/Stand.md): complete project log in German (hardware, serial console, U-Boot, eMMC backup, boot images, SELinux findings, every test). [`fastboot-uboot.md`](docs/fastboot-uboot.md): how the patched U-Boot files were made. [`logs/`](docs/logs/): serial console logs (stock boot, U-Boot session, USB-loaded U-Boot). |

## Quick start (new tablet)
1. Linux PC with `android-tools`, `imx-usb-loader`, `python`, `cpio`, `sudo`, optional `e2fsprogs`; install `provision/99-imx-condeco.rules` to `/etc/udev/rules.d/`.
2. Download the third-party APKs (Cromite, Lawnchair, VirtualSoftKeys; for Fully Kiosk also the re-signed WebView) into `provision/apks/`, see [`provision/apks/README.md`](provision/apks/README.md).
3. Tablet: open the cover, DIP switch to download mode (`Off, On, Off, Off`), micro-USB to the PC, 12V.
4. `cd provision && ./condeco-toolbox.sh` and follow "Typical run on a new tablet" in [`provision/README.md`](provision/README.md).

## What is not in this repository
- eMMC backups and the per-device folders (`provision/backups/`, `provision/devices/`): private, large, created by the toolbox.
- Stock Condeco firmware images. The toolbox reads each tablet's own boot partition.
- Third-party APKs (Cromite, Lawnchair, VirtualSoftKeys, WebView, Fully Kiosk): download links and checksums in `provision/apks/README.md`.

Private details in the docs and logs are replaced by placeholders: device serials
(`SERIAL-TABLET-1`, `SERIAL-TABLET-2`), MAC addresses (`MAC-REDACTED`), local IP
addresses (`<tablet-ip>`, `<broker-ip>`, …) and the dashboard URL (`ha.example.lan`).

## Third-party files
| File | Origin | License |
|---|---|---|
| `provision/images/uboot.imx` | stock U-Boot 2017.03 read from boot0 of a Condeco V2 (Condeco build based on NXP `uboot-imx`, see below) | GPL-2.0 |
| `provision/images/uboot-ums.imx`, `uboot-fastboot.imx` | the same with a 12-byte patch of the default boot command | GPL-2.0 |

### U-Boot source
The U-Boot files are GPL-2.0. Their exact source is **not public**:

- The binary reports `U-Boot 2017.03-00007-g04277f4`: tag `v2017.03` plus 7
  commits, head commit `04277f4`. That commit exists neither in
  [`nxp-imx/uboot-imx`](https://github.com/nxp-imx/uboot-imx) nor in
  [`u-boot/u-boot`](https://github.com/u-boot/u-boot).
- The binary contains Condeco's own debug output ("my mac yo",
  "turn off the high brightness LED's", "probe was sucessful"), so Condeco
  changed the code. Only Condeco/Eptura has those changes.
- The public base is NXP `uboot-imx`, tag `o8.0.0_1.0.0-ga`
  (branch `imx_v2017.03_4.9.11_1.0.0_ga`). It lacks Condeco's 7 commits and is
  therefore not the corresponding source of these files.
- Our own change is the 12-byte patch of the default boot command, documented in
  [`docs/fastboot-uboot.md`](docs/fastboot-uboot.md).

While this repository is private nothing is distributed. Before it is made
public, one of these is needed:
1. Get the corresponding source from Condeco/Eptura (GPL-2.0 obliges whoever
   ships the binary on devices to provide it on request) and add it or link it.
2. Build an own U-Boot from the public NXP base with the RAM setup (DCD) taken
   from the stock binary (variant C in `docs/fastboot-uboot.md`) and ship that
   with its source instead of the Condeco binary.
3. Remove the U-Boot files and let users read boot0 of their own tablet
   (needs a serial console once, see `docs/Stand.md`).
