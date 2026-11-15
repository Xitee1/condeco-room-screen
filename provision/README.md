# Condeco Toolbox

Turn Condeco V2 meeting room screens (NXP i.MX6 DualLite, Android 8.0, 8 GB eMMC)
into general-purpose tablets: read and back up the eMMC, start Android with ADB,
disable the vendor updates, manage apps, set orientation and launcher, start an
app or a URL at boot, and flash it all permanently.

No soldering, no serial console: DIP switch, micro-USB and the 12V supply.

## Quick start
```bash
./condeco-toolbox.sh                 # interactive menu
./condeco-toolbox.sh status          # or jump to one section:
                                     # status, read, backup, ram, updates, apps, mods, autostart, flash
./condeco-toolbox.sh key back        # send back, home or recents (rescue without navigation bar)
./condeco-toolbox.sh --serial <SN>   # when more than one tablet is connected
./condeco-toolbox.sh --host <IP>     # connect ADB over the network first (see "ADB over network")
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
| s | Status / verify | State (adb, fastboot, ums, download mode), boot device, firmware, autostart, foreground app, launcher, LED daemon, ADB over network, rotation, update packages |
| 1 | Read device | Loads `uboot-ums.imx` and reads what the toolbox needs: the boot partition (basis of every boot image), the firmware info and the touch config files. Takes seconds |
| 2 | Full backup | Copies the whole eMMC (optional, about 35 minutes). The toolbox never uses it, it is only a safety net. Runs right after step 1 without a power cycle |
| 3 | Boot to RAM | Builds the current boot image and boots it from RAM: Android with ADB, touch fix, LED daemon and the saved autostart. Writes nothing |
| 4 | Updates | Shows the vendor update packages, disables or enables them all |
| 5 | Apps | Installs an APK from `apks/` or any path, uninstalls user apps, lists user apps |
| 6 | Mods | Orientation (landscape, portrait, flipped, auto-rotate), launcher (lists every installed launcher), navigation buttons (enables an accessibility service plus "display over other apps"), wallpaper (an image from `wallpapers/` or any path, or reset; see below), time server (NTP) and time zone (see below), send key (back, home, recents), Room Screen LED MQTT settings, ADB over network (see below) |
| 7 | Autostart | Chooses an app, a URL (in a chosen browser) or nothing to start after boot. Only saves the setting (`devices/<serial>/autostart.cmd`, `autostart.txt`); marked with `*` in the menu because it takes effect only with step 8 |
| 8 | Permanently flash | Builds the current boot image and writes it to the boot partition (fastboot with the DIP on normal, U-Boot ums with the DIP on download) |
| n | Network | Connects ADB over the network to a tablet (IP or host name, the last one is suggested) or disconnects one tablet's network connection (other ADB devices are never listed or touched) |

Steps 4 to 7 need Android with ADB (step 3). Step 8 works from every state: with
ADB, in fastboot, as USB disk or in download mode. Updates, apps and mods change
Android's data directly and stay as they are; only what is in the boot image
(ADB, touch fix, LED daemon, autostart) needs step 8 to survive a power cycle.

## Typical run on a new tablet
1. Power off, DIP switch on **download** (`Off, On, Off, Off`, ON = switch to the right), micro-USB to the PC, connect 12V. The PC shows `15a2:0061`.
2. **1) Read device.** Reads the tablet's own boot partition into `devices/<serial>/boot-original.img`.
3. **2) Full backup** if you want one (directly after step 1).
4. Disconnect 12V briefly (the tablet stays a USB disk until power is cut). **3) Boot to RAM.**
5. **4) Updates > Disable all.** Connect the tablet to a network only after this.
6. **5) Apps** (a browser and a launcher that run on Android 8), **6) Mods**.
7. **7) Autostart**, then **3) Boot to RAM** again to test it if you like.
8. Set the DIP switch to **normal** (`On, Off, On, Off`) now, while the tablet runs. It is read only at the next start.
   Then **8) Permanently flash** reaches the tablet's own fastboot. No sudo needed.
   (With the DIP still on download, step 8 flashes over U-Boot ums instead.)
9. **s) Status / verify.** Close the case.

While the DIP switch is on download, every reboot ends in download mode. The
toolbox uses that to switch between its U-Boot variants. From ADB it reboots
into the bootloader: with the DIP on normal the tablet's own U-Boot starts
fastboot, with the DIP on download the toolbox loads its fastboot U-Boot.

## Later changes without opening the case
Once a tablet runs a boot image from this toolbox, the DIP switch can stay on
normal. ADB works, and "3) Boot to RAM" and "8) Permanently flash" reach the
tablet's own U-Boot with `adb reboot bootloader`:
- Boot to RAM: `fastboot boot`
- Permanently flash: `fastboot flash boot`, then the toolbox reboots and checks
  that the autostart service is (or is not) defined. fastboot cannot read the
  partition back.

Only "1) Read device" and "2) Full backup" need the DIP on download (U-Boot ums).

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
- `default.prop`: `ro.secure=0`, `ro.adb.secure=0`, `ro.debuggable=1`, `persist.sys.usb.config=adb`,
  plus `service.adb.tcp.port` when ADB over network at boot is on (see below)
- `adb_keys`: the public key of this PC (`~/.android/adbkey.pub`), so ADB needs no confirmation on the screen
- storage fix: `init.freescale.sd.rc` replaced by `init.freescale.emmc.rc`
- touch rotation fix (see below), unless `TOUCH_ROTATION_FIX=0`
- LED daemon service `toolbox_led` (see below), unless `LED_SERVICE=0`
- autostart (if set in step 7): service `toolbox_autostart` in `init.freescale.rc`, started on `sys.boot_completed=1`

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
| `apks/` | APKs offered by "5) Apps > Install" (including `room-screen-led.apk`) |
| `wallpapers/` | Images offered by "6) Mods > Wallpaper" (PNG, JPG, WebP; not in git) |
| `devices/<serial>/` | Created per tablet: `boot-original.img`, `boot-read-*.img`, `build.prop`, `idc/`, `autostart.cmd`, `autostart.txt`, `boot-toolbox.img` |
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
  devices with product `NXP i.MX`. A phone on wireless ADB is ignored. A tablet is
  identified by `ro.serialno` (the USB serial), also over the network; connected over
  USB and the network at once, it counts once and USB is used.

## When a serial console is still needed
Only if the U-Boot in `images/` does not run on a tablet (different board
revision or RAM, or HAB secure boot closed). Symptom: `imx_usb` succeeds but
neither fastboot nor the USB disk appears. Then stop the tablet's own U-Boot on
the serial console, read boot0 and create the two patched files from it.

## Navigation buttons
The Condeco build has no system navigation bar (`qemu.hw.mainkeys=0` has no
effect). Instead, install an app that draws back/home/recents buttons and
triggers them through an accessibility service, then enable it with
"6) Mods > Navigation buttons". The toolbox lists every installed
accessibility service, adds the chosen one to `enabled_accessibility_services`
and allows "display over other apps" for its package.

Candidates (F-Droid, open source): VirtualSoftKeys (`tw.com.daxia.virtualsoftkeys`,
a bar at the bottom), Assistive Menu Tool (`com.joaohouto.assistivemenutool`,
a floating button). Put the APK into `apks/` and install it with "5) Apps".

## Wallpaper
The shell has no `SET_WALLPAPER` permission, so "6) Mods > Wallpaper" needs the
Room Screen LED app (`apks/room-screen-led.apk`). The toolbox copies the image to
`/sdcard/Pictures/`, grants the app `READ_EXTERNAL_STORAGE` and asks its
`WallpaperReceiver` to set it for the home and the lock screen; then it deletes
the copy (Android keeps its own). The receiver accepts only senders with the
`DUMP` permission (shell, system). The app scales the image to cover the screen
(1280x800, an image of that size fits without cropping) and centres it on a black
canvas of the size Android wants (at least 1280x1280); a plain image would be
shown zoomed in. "Reset" returns to Android's default image wallpaper.

## ADB over network
Android 8 has no "Wireless debugging" (Android 11 and later), but adbd can listen
on TCP. "6) Mods > ADB over network" offers:
- **On now, until reboot:** `adb tcpip 5555` over USB; the toolbox shows the
  `adb connect <IP>:5555` command.
- **On at every boot \*:** only saves the port (`devices/<serial>/adb-tcp.port`).
  It is **not active until "8) Permanently flash"** writes a boot image with
  `service.adb.tcp.port` in `default.prop` ("3) Boot to RAM" tests it once, gone
  after a power cycle). Like the autostart, it is marked with `*` in the menu.
- **Off (now and at boot) \*:** switches adbd back to USB at once (`adb usb`) and
  deletes the saved setting. A flashed image with it on keeps it at boot until
  step 8 writes a new one.

Once it is on, the toolbox itself works over the network too: "n) Network" or
`--host <IP>` connects, and the status shows "adb over network". Steps 1, 2, 3 and
8 still need USB (fastboot and the download mode are USB only) and say so. When
the toolbox is connected over the network, "Off" asks first, because it ends that
connection.

The port is `ADB_TCP_PORT` in `toolbox.conf` (default 5555). The user build checks
ADB keys even with `ro.adb.secure=0` (that property only counts in userdebug/eng
builds), so only a PC whose key is in the image's `adb_keys` gets in. The
connection itself is not encrypted; use it in a trusted network only. USB stays
available at the same time.

## Room Screen LED: MQTT
"6) Mods > Room Screen LED: MQTT" sends the MQTT settings to the Room Screen LED
daemon, so they need not be typed on the tablet. It asks for host, port, user,
password (hidden) and discovery prefix; Enter keeps the value in brackets, taken
from `toolbox.conf` (`MQTT_HOST`, `MQTT_PORT`, `MQTT_USER`, `MQTT_PASSWORD`,
`MQTT_DISCOVERY_PREFIX`) or else from the tablet. An empty password keeps the
tablet's. The settings go as a JSON file to `/data/local/tmp`, are posted to
`http://127.0.0.1:8765/api/config` on the tablet (local requests need no token) and
the file is deleted. After 5 s the toolbox reports "MQTT connected: host:port" or
"MQTT not connected: reason". `toolbox.conf` is not in git, but a password there is
stored in plain text.

## Time server and time zone
"6) Mods > Time server (NTP) and time zone" shows the NTP server, when the tablet
last fetched the time, the time and the time zone, then:

- **NTP server**: "Set NTP server" asks for one or more servers (default `NTP_SERVER`
  from `toolbox.conf`) and switches automatic time on; "Firmware default" removes the
  setting. The Condeco firmware reads its server list from the global setting
  `ntp_servers` (`a;b;`), not from Android's `ntp_server`; without it the firmware list
  applies (`time.android.com`, `time.apple.com`, `time.google.com`,
  `2.android.pool.ntp.org`, plus `time.local` on 8.4.6). Some tablets come with
  `ntp_servers` = `0.0.0.0;` and never get the time (clock at 1969), so set a server
  there. The list is read at boot: the toolbox offers a reboot.
- **Time zone**: the shell may not set it (`SET_TIME_ZONE` is for system apps only;
  the Condeco app has it because it is signed with Condeco's platform key). So the
  toolbox opens "Date & time" on the tablet; switch off "Automatic time zone" if
  shown and choose the zone there. The toolbox then shows the new zone.

## Known limits
- **Ethernet at 1 Gbit/s is unreliable.** On a gigabit switch port the link comes
  up as `1Gbps/Full - flow control off` (kernel log), and large packets get lost:
  MQTT drops every 90 s, web pages hang. With the switch port set to 100 Mbit/s it
  works. Over WLAN the problem was not seen.
- No system navigation bar on this build, see "Navigation buttons".
- Without the touch rotation fix only the base orientation (landscape) can be used.
- Browsers and launchers must support Android 8 (API 26). Tested: Cromite 138 (last
  Chromium for Android 8) and Lawnchair.
