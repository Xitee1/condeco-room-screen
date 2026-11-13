# Condeco Toolbox

Turn Condeco V2 meeting room screens (NXP i.MX6 DualLite, Android 8.0, 8 GB eMMC)
into general-purpose tablets: back up the eMMC, get ADB, disable the vendor
updates, manage apps, set orientation and launcher, and start an app or a URL
at boot.

No soldering, no serial console: DIP switch, micro-USB and the 12V supply.

## Quick start
```bash
./condeco-toolbox.sh                 # interactive menu
./condeco-toolbox.sh status          # or jump to one section:
                                     # status, backup, adb, updates, apps, mods, autostart
./condeco-toolbox.sh key back        # send back, home or recents (rescue without navigation bar)
./condeco-toolbox.sh --serial <SN>   # when more than one tablet is connected
```

## Requirements (Arch Linux package names)
- `android-tools` (adb, fastboot)
- `imx-usb-loader` (AUR) for loading U-Boot in download mode
- `python`, `cpio`, `gzip`, `util-linux` (lsblk, findmnt), `systemd` (udevadm), `sudo`
- optional: `e2fsprogs` (debugfs) to show the firmware version
- udev rule `99-imx-condeco.rules` in `/etc/udev/rules.d/` so imx_usb and fastboot work without root

`sudo` is used only to read and write the eMMC while it is attached as a USB disk.

## Menu
| Key | Section | What it does |
|---|---|---|
| s | Status / verify | State (adb, fastboot, ums, download mode), boot device, firmware, autostart, foreground app, launcher, rotation, update packages |
| 1 | Backup / read device | Loads `uboot-ums.imx`, reads the boot partition, the firmware info and the touch config files (always), offers a full eMMC backup (optional, about 35 minutes) |
| 2 | Get ADB access | Loads `uboot-fastboot.imx` and boots an ADB image from RAM. Writes nothing |
| 3 | Updates | Shows the vendor update packages, disables or enables them all |
| 4 | Apps | Installs an APK from `apks/` or any path, uninstalls user apps, lists user apps |
| 5 | Mods | Orientation (landscape, portrait, flipped, auto-rotate), launcher (lists every installed launcher), navigation buttons (enables an accessibility service plus "display over other apps"), send key (back, home, recents) |
| 6 | Autostart | Builds a boot image that starts an app or a URL (in a chosen browser) after boot, then tests it in RAM or flashes it (fastboot with the DIP on normal, U-Boot ums with the DIP on download) |

## Typical run on a new tablet
1. Power off, DIP switch on **download** (`Off, On, Off, Off`, ON = switch to the right), micro-USB to the PC, connect 12V. The PC shows `15a2:0061`.
2. **1) Backup / read device.** Reads the tablet's own boot partition into `devices/<serial>/boot-original.img`. Answer the full backup question as you like.
3. Disconnect 12V briefly (the tablet stays a USB disk until power is cut). **2) Get ADB access.**
4. **3) Updates > Disable all.** Connect the tablet to a network only after this.
5. **4) Apps** (a browser and a launcher that run on Android 8), **5) Mods**.
6. Set the DIP switch to **normal** (`On, Off, On, Off`) now, while the tablet runs. It is read only at the next start.
   Then **6) Autostart** reaches the tablet's own fastboot: test in RAM first, then flash. No sudo needed.
   (With the DIP still on download, step 6 flashes over U-Boot ums instead.)
7. **s) Status / verify.** Close the case.

While the DIP switch is on download, every reboot ends in download mode. The
toolbox uses that to switch between its U-Boot variants. From ADB it reboots
into the bootloader: with the DIP on normal the tablet's own U-Boot starts
fastboot, with the DIP on download the toolbox loads its fastboot U-Boot.

## Later changes without opening the case
Once a tablet runs a boot image from this toolbox, the DIP switch can stay on
normal. ADB works, and "6) Autostart" reaches the tablet's own U-Boot with
`adb reboot bootloader`:
- Test in RAM: `fastboot boot`
- Flash permanently: `fastboot flash boot`, then the toolbox reboots and checks
  that the autostart service is (or is not) defined. fastboot cannot read the
  partition back.

Only "1) Backup / read device" needs the DIP on download (U-Boot ums).

A brand-new tablet has no way into download mode without the DIP switch: the
only button is the power key, U-Boot does not read it at boot, and holding it
for about 5 seconds switches the tablet off (SNVS hardware shutdown).

## How it works
**Download mode.** With the DIP switch on download the i.MX6 boot ROM waits for
a program over USB. The toolbox sends one of two patched copies of the stock
U-Boot with `imx_usb`. They run from RAM and are never written to the tablet:

| File | Boot command | Used for |
|---|---|---|
| `images/uboot-ums.imx` | `ums 0 mmc 2` | The eMMC appears as USB disk "UMS disk 0" with the tablet serial. Backup and flashing with `dd` |
| `images/uboot-fastboot.imx` | `fastboot 0` | RAM boot of a boot image (`fastboot boot`) |
| `images/uboot.imx` | (stock) | Unmodified U-Boot from boot0, source of the two patches |

The patch replaces the 12-byte format string `boota mmc%d` at offset `0x6bbd1`
with the new boot command. Details in `../fastboot-uboot.md`.

**Boot images are built from the tablet's own boot partition.** Tablets can run
different firmware versions (Condeco updates the boot image and the system
together), so the kernel must match the system. Step 1 stores the original as
`devices/<serial>/boot-original.img`; it is never overwritten. Every image is
built from it with these changes:
- `default.prop`: `ro.secure=0`, `ro.adb.secure=0`, `ro.debuggable=1`, `persist.sys.usb.config=adb`
- `adb_keys`: the public key of this PC (`~/.android/adbkey.pub`), so ADB needs no confirmation on the screen
- storage fix: `init.freescale.sd.rc` replaced by `init.freescale.emmc.rc`
- touch rotation fix (see below), unless `TOUCH_ROTATION_FIX=0`
- LED daemon service `toolbox_led` (see below), unless `LED_SERVICE=0`
- autostart (step 6 only): service `toolbox_autostart` in `init.freescale.rc`, started on `sys.boot_completed=1`

**Storage fix.** U-Boot loaded over USB reports `androidboot.storage_type=sd`.
Android then loads `init.freescale.sd.rc`, which points `/dev/block/by-name` at
the SD controller, and does not find `/system`. With the fix the RAM boot works.
On a normal boot from the eMMC the emmc file is loaded anyway, so the fix has no
effect there.

**Touch rotation fix.** The touch controller config `/system/usr/idc/fts_ts.idc`
sets `touch.orientationAware = 0`: touch coordinates never rotate with the
display, so any app in portrait gets touches at the wrong place. `/system` is
read-only, so every boot image built here does this in `post-fs-data`:
init copies `/system/usr/idc/*` to `/data/system/toolbox/idc/`, puts in the
patched files (`orientationAware = 1`, stored in the ramdisk as
`/toolbox_idc_<name>`) and bind-mounts that folder over `/system/usr/idc`.
SELinux does not allow init to bind-mount a single file over `/system`, a
folder works. The file list comes from step 1 (`devices/<serial>/idc/`, read
with debugfs) or, if missing, over ADB. Side effect: the shell can no longer
read `/system/usr/idc` (label `system_data_file`); system_server can.

**Status LED.** The RGB LED below the screen is driven by the firmware's
binder service `conrgbledsys`, which SELinux allows only for system processes
and the shell. The Room Screen LED app (`../led-app/`, APK in `apks/`) therefore
brings a daemon that runs as the shell user. Every boot image built here starts
it after boot with the init service `toolbox_led`
(`CLASSPATH=$$(pm path org.roomscreen.led ...) app_process ...`, restarted after
30 s if it ends; `$$` is a literal `$` for init). Without the app installed the
service only waits. The daemon serves an HTTP API with a token and a Home
Assistant MQTT light; see `../led-app/README.md`.

**Autostart** needs a flashed boot image: the build is a `user` build, adbd
drops root and there is no other way to run a command at boot without an app.

## Files
| Path | Content |
|---|---|
| `condeco-toolbox.sh` | The toolbox |
| `toolbox.conf.example` | Optional settings; copy to `toolbox.conf` |
| `tools/` | `bootimg.py` (unpack/pack Android boot images v0), `cpio_replace.py`, `cpio_add.py` |
| `images/` | U-Boot files (see above) |
| `apks/` | APKs offered by "4) Apps > Install" (including `room-screen-led.apk`) |
| `devices/<serial>/` | Created per tablet: `boot-original.img`, `boot-read-*.img`, `build.prop`, `idc/`, `boot-adb.img`, `boot-autostart.img` |
| `backups/` | Full eMMC backups: `<serial>-emmc-<date>.img` + `.sha256` |
| `99-imx-condeco.rules` | udev rule for download mode and fastboot |

## Safety
- Never write boot0. The patched U-Boot files are for RAM only.
- The tablet cannot be bricked by this toolbox: download mode is in the SoC ROM and
  the ums U-Boot runs from RAM, so a bad boot partition can always be rewritten
  with `devices/<serial>/boot-original.img`.
- Before every `dd` the toolbox checks that no partition of the USB disk is mounted.
- Flashing checks that the serial (USB disk or fastboot) matches the tablet the image
  was built for. Over ums it reads the partition back (bypassing the page cache) and
  compares it; over fastboot it checks the autostart service after the reboot.
- fastboot flashing is used only when fastboot reports a `boot` partition: the
  tablet's own U-Boot does, the patched USB U-Boot does not.
- Only tablets are addressed: ADB devices with `ro.hardware=freescale`, fastboot
  devices with product `NXP i.MX`. A phone on wireless ADB is ignored.

## When a serial console is still needed
Only if the U-Boot in `images/` does not run on a tablet (different board
revision or RAM, or HAB secure boot closed). Symptom: `imx_usb` succeeds but
neither fastboot nor the USB disk appears. Then stop the tablet's own U-Boot on
the serial console, read boot0 and create the two patched files from it.

## Navigation buttons
The Condeco build has no system navigation bar (`qemu.hw.mainkeys=0` has no
effect). Instead, install an app that draws back/home/recents buttons and
triggers them through an accessibility service, then enable it with
"5) Mods > Navigation buttons". The toolbox lists every installed
accessibility service, adds the chosen one to `enabled_accessibility_services`
and allows "display over other apps" for its package.

Candidates (F-Droid, open source): VirtualSoftKeys (`tw.com.daxia.virtualsoftkeys`,
a bar at the bottom), Assistive Menu Tool (`com.joaohouto.assistivemenutool`,
a floating button). Put the APK into `apks/` and install it with "4) Apps".

## Known limits
- No system navigation bar on this build, see "Navigation buttons".
- Without the touch rotation fix only the base orientation (landscape) can be used.
- Browsers and launchers must support Android 8 (API 26). Tested: Cromite 138 (last
  Chromium for Android 8) and Lawnchair.
