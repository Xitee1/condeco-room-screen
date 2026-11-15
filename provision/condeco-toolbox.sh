#!/usr/bin/env bash
# =============================================================================
# Condeco Toolbox - turn Condeco V2 room screens into general-purpose tablets
# -----------------------------------------------------------------------------
# Hardware: NXP i.MX6 DualLite (SabreSD based), Android 8.0, 8 GB eMMC.
# Access:   USB only. DIP switch on download mode, micro-USB to the PC, 12V.
#
# How it works
#   The i.MX6 boot ROM loads a program over USB into RAM (download mode,
#   USB ID 15a2:0061). This toolbox loads one of two patched copies of the
#   stock U-Boot (12-byte patch of the default boot command, see README):
#     images/uboot-ums.imx       boots "ums 0 mmc 2": the eMMC appears as a
#                                USB disk -> read (backup) and write (flash)
#     images/uboot-fastboot.imx  boots "fastboot 0": RAM boot of a boot image
#   Neither is ever written to the device.
#
#   All boot images are built from the device's OWN boot partition, so kernel
#   and system always match. Changes: ADB enabled (this PC's key), the
#   storage fix (see below) and, optionally, an autostart service.
#
#   Storage fix: U-Boot loaded over USB reports androidboot.storage_type=sd,
#   so Android loads init.freescale.sd.rc and does not find the eMMC. Every
#   image built here replaces init.freescale.sd.rc with init.freescale.emmc.rc.
#
# Nothing is written without confirmation. Never write boot0.
# =============================================================================
set -uo pipefail

# ---- Paths and defaults (override in toolbox.conf) -------------------------
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
TOOLS="$HERE/tools"
IMAGES="$HERE/images"
UBOOT_FASTBOOT_IMG="$IMAGES/uboot-fastboot.imx"
UBOOT_UMS_IMG="$IMAGES/uboot-ums.imx"

APK_DIR="$HERE/apks"              # APKs offered by "Apps > Install"
WALLPAPER_DIR="$HERE/wallpapers"  # images offered by "Mods > Wallpaper"
DATA_DIR="$HERE/devices"          # per device: boot images, firmware info
BACKUP_DIR="$HERE/backups"        # full eMMC backups
ADB_PUBKEY="$HOME/.android/adbkey.pub"
AUTOSTART_DELAY=20                # seconds after boot_completed
TOUCH_ROTATION_FIX=1              # 1 = touch follows display rotation (see README)
LED_SERVICE=1                     # 1 = boot images start the Room Screen LED daemon (see README)
UPDATE_PKGS=(Condeco.Connectv2 com.condecosoftware.connectv2install com.fsl.android.ota)
LED_HTTP_PORT=8765                # HTTP port of the Room Screen LED daemon on the tablet
ADB_TCP_PORT=5555                 # port of "6) Mods > ADB over network"
MQTT_HOST=""                      # defaults for "6) Mods > Room Screen LED: MQTT"; empty = ask
MQTT_PORT=1883
MQTT_USER=""
MQTT_PASSWORD=""
MQTT_DISCOVERY_PREFIX="homeassistant"
NTP_SERVER=""                     # default for "6) Mods > Time server and time zone"; empty = ask

CONF="$HERE/toolbox.conf"
# shellcheck source=/dev/null
[[ -f "$CONF" ]] && source "$CONF"

IMX_USB_ID="15a2:0061"
UMS_MODEL="UMS disk 0"
DIP_DOWNLOAD="Off, On, Off, Off"
DIP_NORMAL="On, Off, On, Off"
AUTOSTART_SVC="toolbox_autostart"
LED_SVC="toolbox_led"
LED_PKG="org.roomscreen.led"

SER=""   # tablet serial (ro.serialno); empty = detect the single connected tablet

# ---- Output ------------------------------------------------------------------
say_hdr()  { printf '\n\033[1;36m== %s ==\033[0m\n' "$*" >&2; }
say_ok()   { printf '\033[1;32m[ok]\033[0m %s\n' "$*" >&2; }
say_warn() { printf '\033[1;33m[warn]\033[0m %s\n' "$*" >&2; }
say_err()  { printf '\033[1;31m[error]\033[0m %s\n' "$*" >&2; }
say_info() { printf '    %s\n' "$*" >&2; }

flush_input() {
  # Drops keys pressed while the toolbox was busy (e.g. an accidental F12),
  # so they do not end up in the next answer.
  [[ -t 0 ]] || return 0
  local junk
  while read -r -t 0.05 -n 1024 junk; do :; done
}
ask() { local a; flush_input; read -r -p "$1 " a; printf '%s' "$a"; }
confirm() { local a; a="$(ask "$1 [y/N]")"; [[ "$a" == "y" || "$a" == "Y" ]]; }

choose() {
  # $1 = prompt, $2.. = items. Prints the chosen item. Returns 1 on cancel.
  local prompt="$1"; shift
  [[ $# -gt 0 ]] || { say_warn "Nothing to choose from"; return 1; }
  local i=1 item
  for item in "$@"; do printf '  %2d) %s\n' "$i" "$item" >&2; i=$((i + 1)); done
  local a; a="$(ask "$prompt [1-$#, empty = cancel]:")"
  [[ "$a" =~ ^[0-9]+$ ]] && (( a >= 1 && a <= $# )) || { say_info "Cancelled"; return 1; }
  printf '%s' "${!a}"
}

short_sha() { sha256sum "$1" | cut -c1-16; }
need() { command -v "$1" >/dev/null 2>&1; }

# ---- Tablet selection (never touch other ADB/fastboot devices) -------------
is_network() { [[ "$1" =~ :[0-9]+$ ]]; }   # ADB transport "IP:port"
adb_tablets() {
  # Prints "serial transport" per tablet (ro.hardware=freescale); serial = ro.serialno.
  # A tablet on USB and on the network at once is listed once, with the USB transport.
  local t info
  adb devices 2>/dev/null | awk 'NR>1 && $2=="device"{print $1}' | while read -r t; do
    info="$(adb -s "$t" shell 'echo "$(getprop ro.hardware) $(getprop ro.serialno)"' 2>/dev/null < /dev/null | tr -d '\r')"
    [[ "${info%% *}" == freescale && -n "${info#* }" ]] || continue
    if is_network "$t"; then echo "1 ${info#* } $t"; else echo "0 ${info#* } $t"; fi
  done | sort -k2,2 -k1,1n | awk '!seen[$2]++ {print $2, $3}'
}
fastboot_tablets() {
  local s
  fastboot devices 2>/dev/null | awk '{print $1}' | while read -r s; do
    fastboot -s "$s" getvar product 2>&1 < /dev/null | grep -q "NXP i.MX" && echo "$s"
  done
}
one_serial() {
  # $1 = list (one serial per line). Prints exactly one serial or fails.
  local n; n="$(printf '%s' "$1" | grep -c .)"
  [[ "$n" -eq 1 ]] && { printf '%s' "$1"; return 0; }
  [[ "$n" -gt 1 ]] && say_several "$1"
  return 1
}
say_several() {
  # $1 = list of serials (one per line).
  say_err "More than one tablet connected: $(echo $1)"
  say_info "The toolbox works with exactly one connected tablet. Disconnect the others:"
  say_info "over the network with 'n) Network', over USB by unplugging the cable."
}
several_tablets() {
  # True (and says so) when more than one tablet is connected over ADB or fastboot.
  [[ -z "$SER" ]] || return 1
  local list; list="$( { adb_tablets | awk '{print $1}'; fastboot_tablets; } | sort -u)"
  [[ "$(printf '%s' "$list" | grep -c .)" -gt 1 ]] || return 1
  say_several "$list"
}
adb_transport() {
  # Prints the ADB transport (USB serial or IP:port) of the tablet: SER, else the single one.
  if [[ -n "$SER" ]] && adb devices 2>/dev/null | awk 'NR>1 && $2=="device"{print $1}' | grep -qx -F "$SER"; then
    echo "$SER"; return 0   # on USB the transport is the serial
  fi
  local list s; list="$(adb_tablets)"
  if [[ -n "$SER" ]]; then s="$SER"; else s="$(one_serial "$(awk '{print $1}' <<< "$list")")" || return 1; fi
  awk -v s="$s" '$1 == s {print $2; f = 1} END {exit !f}' <<< "$list"
}
A() {
  local t; t="$(adb_transport)" || return 1
  adb -s "$t" "$@" < /dev/null   # adb shell would otherwise eat the answers typed into this script
}
FB() {
  local s="$SER"
  if [[ -n "$s" ]]; then
    # fastboot -s waits forever for a missing device, so check first.
    fastboot devices 2>/dev/null | awk '{print $1}' | grep -qx -F "$s" || return 1
  else
    s="$(one_serial "$(fastboot_tablets)")" || return 1
  fi
  fastboot -s "$s" "$@" < /dev/null
}
adb_serial()      { if [[ -n "$SER" ]]; then echo "$SER"; else one_serial "$(adb_tablets | awk '{print $1}')"; fi; }
fastboot_serial() { if [[ -n "$SER" ]]; then echo "$SER"; else one_serial "$(fastboot_tablets)"; fi; }

# ---- USB disk (ums) ----------------------------------------------------------
find_ums_disks() {
  lsblk -dn -P -o NAME,TRAN,MODEL 2>/dev/null \
    | grep -F 'TRAN="usb"' | grep -F "MODEL=\"$UMS_MODEL\"" \
    | sed -E 's/^NAME="([^"]+)".*/\1/'
}
ums_serial() { udevadm info --query=property --name="/dev/$1" 2>/dev/null | sed -n 's/^ID_SERIAL_SHORT=//p'; }
part_by_label() {
  # $1 = disk, $2 = partition label. Prints the partition name if exactly one matches.
  local p n
  p="$(lsblk -ln -o NAME,PARTLABEL "/dev/$1" 2>/dev/null | awk -v l="$2" '$2==l{print $1}')"
  n="$(printf '%s' "$p" | grep -c .)"
  [[ "$n" -eq 1 ]] || { say_err "Partition '$2' on /dev/$1: $n found, 1 expected"; return 1; }
  printf '%s' "$p"
}
disk_bytes() { echo $(( $(cat "/sys/class/block/$1/size") * 512 )); }
check_not_mounted() {
  local m; m="$(findmnt -rn -o SOURCE,TARGET | grep -E "^/dev/$1([0-9]+)? " || true)"
  if [[ -n "$m" ]]; then
    say_err "Partitions of /dev/$1 are mounted:"; say_info "$m"
    say_info "Unmount them first, then try again."
    return 1
  fi
  say_ok "Partitions of /dev/$1 are not mounted"
}

# ---- State -------------------------------------------------------------------
detect_state() {
  # prints: adb | fastboot | ums | download | none
  if A get-state 2>/dev/null | grep -q device; then echo adb; return; fi
  if FB getvar product >/dev/null 2>&1; then echo fastboot; return; fi
  if [[ -n "$(find_ums_disks)" ]]; then echo ums; return; fi
  if lsusb 2>/dev/null | grep -qi "$IMX_USB_ID"; then echo download; return; fi
  echo none
}

wait_download() {
  local i
  for i in $(seq 1 "$1"); do
    lsusb 2>/dev/null | grep -qi "$IMX_USB_ID" && { say_ok "Download mode detected ($IMX_USB_ID)"; return 0; }
    sleep 1
  done
  say_err "Download mode not detected ($IMX_USB_ID)"; return 1
}
wait_fastboot() {
  local i
  for i in $(seq 1 "$1"); do
    FB getvar product >/dev/null 2>&1 && { say_ok "fastboot detected: $(fastboot_serial)"; return 0; }
    sleep 1
  done
  say_err "fastboot not detected"; return 1
}
wait_ums_disk() {
  # Prints the disk name (e.g. sdb).
  local i disks n
  for i in $(seq 1 "$1"); do
    disks="$(find_ums_disks)"
    if [[ -n "$disks" ]]; then
      n="$(printf '%s\n' "$disks" | wc -l)"
      [[ "$n" -eq 1 ]] || { say_err "ums disk detected more than once: $(echo $disks)"; return 1; }
      sleep 2
      say_ok "ums disk detected: /dev/$disks (serial $(ums_serial "$disks"))"
      printf '%s' "$disks"; return 0
    fi
    sleep 1
  done
  say_err "ums disk not detected"; return 1
}
wait_adb() {
  local i
  say_info "Waiting for ADB ..."
  for i in $(seq 1 60); do
    A get-state 2>/dev/null | grep -q device && { say_ok "ADB detected: $(adb_serial)"; return 0; }
    sleep 2
  done
  say_err "ADB not detected"; return 1
}
wait_boot_completed() {
  local i
  for i in $(seq 1 40); do
    [[ "$(A shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == 1 ]] && { say_ok "Android boot completed"; return 0; }
    sleep 3
  done
  say_warn "Android boot not completed in time"; return 1
}
require_adb() { A get-state 2>/dev/null | grep -q device || { say_err "ADB not detected. Run '3) Boot to RAM' first (starts Android with ADB, writes nothing)."; return 1; }; }
require_usb() {
  # $1 = step. Steps that reach fastboot or the download mode need USB; ADB over the
  # network cannot get there. Without ADB the tablet is on USB anyway.
  local t; t="$(adb_transport 2>/dev/null)" || return 0
  is_network "$t" || return 0
  say_err "'$1' needs USB: connect the micro-USB cable (fastboot and the download mode do not work over the network)."
  return 1
}

# ---- Download mode and U-Boot over USB ---------------------------------------
enter_download_mode() {
  local st; st="$(detect_state)"
  case "$st" in
    download) say_ok "Download mode detected ($IMX_USB_ID)"; return 0 ;;
    adb|fastboot)
      say_info "Rebooting into download mode. The DIP switch must be on download ($DIP_DOWNLOAD)."
      confirm "Is the DIP switch on download?" || return 1
      if [[ "$st" == adb ]]; then A reboot >/dev/null 2>&1; else FB reboot >/dev/null 2>&1; fi
      wait_download 30 ;;
    ums)
      say_info "The eMMC is still attached as a USB disk. Disconnect 12V and reconnect it (DIP stays on download)."
      confirm "Is 12V reconnected?" || return 1
      wait_download 30 ;;
    none)
      say_info "Power off, DIP switch on download ($DIP_DOWNLOAD), micro-USB to this PC, then connect 12V."
      confirm "Is 12V connected?" || return 1
      wait_download 30 ;;
  esac
}
load_uboot() {
  local img="$1"
  lsusb 2>/dev/null | grep -qi "$IMX_USB_ID" || { say_err "Download mode not detected ($IMX_USB_ID)"; return 1; }
  say_info "Loading $(basename "$img") via imx_usb ..."
  imx_usb "$img" >/dev/null 2>&1 || { say_err "U-Boot not loaded: $(basename "$img")"; return 1; }
  say_ok "U-Boot loaded: $(basename "$img") (5 s countdown)"
}
reboot_to_bootloader() {
  # From ADB. DIP on normal: the tablet's own U-Boot starts fastboot.
  # DIP on download: the boot ROM starts download mode.
  # Prints: fastboot | download. Returns 1 if neither appears.
  # Download mode is reported by enter_download_mode, which always comes next.
  say_info "Rebooting into the bootloader ..."
  A reboot bootloader >/dev/null 2>&1
  local i
  for i in $(seq 1 40); do
    FB getvar product >/dev/null 2>&1 && { say_ok "fastboot detected: $(fastboot_serial)"; echo fastboot; return 0; }
    lsusb 2>/dev/null | grep -qi "$IMX_USB_ID" && { echo download; return 0; }
    sleep 1
  done
  say_err "Bootloader not detected (neither fastboot nor download mode)"; return 1
}
fastboot_boot_partition_bytes() {
  # Prints the size of the boot partition as reported by fastboot, or fails.
  # The tablet's own U-Boot knows the partitions; the patched USB U-Boot does not.
  local v; v="$(FB getvar partition-size:boot 2>&1 | sed -n 's/^partition-size:boot: *\(0x[0-9a-fA-F]*\).*/\1/p' | head -1)"
  [[ -n "$v" ]] && (( v > 0 )) || return 1
  echo $(( v ))
}
enter_fastboot() {
  local st; st="$(detect_state)"
  [[ "$st" == fastboot ]] && { say_ok "fastboot detected: $(fastboot_serial)"; return 0; }
  if [[ "$st" == adb ]]; then
    [[ "$(reboot_to_bootloader)" == fastboot ]] && return 0
  fi
  enter_download_mode || return 1
  load_uboot "$UBOOT_FASTBOOT_IMG" || return 1
  wait_fastboot 30
}
enter_ums() {
  # Prints the disk name.
  if [[ "$(detect_state)" != ums ]]; then
    enter_download_mode || return 1
    load_uboot "$UBOOT_UMS_IMG" || return 1
  fi
  wait_ums_disk 30
}

# ---- Per-device data -----------------------------------------------------------
dev_dir() { printf '%s/%s' "$DATA_DIR" "$1"; }
original_boot() { printf '%s/boot-original.img' "$(dev_dir "$1")"; }
toolbox_image() { printf '%s/boot-toolbox.img' "$(dev_dir "$1")"; }
# Autostart setting of a tablet, saved by '7) Autostart': the init service command
# and a description. No files = no autostart.
autostart_cmd_file()  { printf '%s/autostart.cmd' "$(dev_dir "$1")"; }
autostart_desc_file() { printf '%s/autostart.txt' "$(dev_dir "$1")"; }
saved_autostart_cmd() { local f; f="$(autostart_cmd_file "$1")"; [[ -f "$f" ]] && cat "$f"; return 0; }
saved_autostart_desc() {
  local f; f="$(autostart_desc_file "$1")"
  if [[ -s "$f" ]]; then cat "$f"; else printf 'none (ADB only)'; fi
}
# ADB over network at every boot, saved by '6) Mods > ADB over network': the port.
# No file = off.
adb_tcp_file() { printf '%s/adb-tcp.port' "$(dev_dir "$1")"; }
saved_adb_tcp_port() { local f; f="$(adb_tcp_file "$1")"; [[ -s "$f" ]] && cat "$f"; return 0; }
saved_adb_tcp_desc() {
  local p; p="$(saved_adb_tcp_port "$1")"
  if [[ -n "$p" ]]; then printf 'on, port %s' "$p"; else printf 'off'; fi
}

# ---- Boot image building -------------------------------------------------------
ensure_adb_pubkey() {
  [[ -f "$ADB_PUBKEY" ]] || adb start-server >/dev/null 2>&1
  [[ -f "$ADB_PUBKEY" ]] || { say_err "File not found: $ADB_PUBKEY"; return 1; }
}
ramdisk_has() { cpio -t < "$1" 2>/dev/null | grep -qx "$2"; }
ramdisk_get() { cpio -i --to-stdout "$2" < "$1" 2>/dev/null; }
is_modified_boot() {
  # $1 = boot image. True if it already contains changes made by this toolbox.
  local t; t="$(mktemp -d)"
  python3 -I "$TOOLS/bootimg.py" unpack "$1" "$t/img" >/dev/null 2>&1 || { rm -rf "$t"; return 1; }
  zcat "$t/img/ramdisk" > "$t/rd.cpio" 2>/dev/null
  local r=1
  ramdisk_has "$t/rd.cpio" adb_keys && r=0
  rm -rf "$t"; return $r
}

idc_dir() { printf '%s/idc' "$(dev_dir "$1")"; }
ensure_idc_files() {
  # $1 = serial. Fetches /system/usr/idc via ADB if step 1 has not stored it yet.
  local dir; dir="$(idc_dir "$1")"
  [[ -n "$(ls "$dir"/*.idc 2>/dev/null)" ]] && return 0
  require_adb >/dev/null 2>&1 || return 1
  local names; names="$(A shell ls /system/usr/idc 2>/dev/null | tr -d '\r' | grep -E '^[A-Za-z0-9_.-]+\.idc$')"
  [[ -n "$names" ]] || return 1
  mkdir -p "$dir"
  local n
  while read -r n; do
    A shell cat "/system/usr/idc/$n" 2>/dev/null | tr -d '\r' > "$dir/$n"
    grep -q "Permission denied" "$dir/$n" && { rm -rf "$dir"; return 1; }
  done <<< "$names"
  say_ok "Touch config read via ADB: $dir"
}
touch_fix_block() {
  # $1 = idc folder, $2 = folder for patched files. Prints the init block;
  # patched files are written to $2. Fails if no file needs the fix.
  local src="$1" pd="$2" f n patched=0
  mkdir -p "$pd"
  for f in "$src"/*.idc; do
    n="$(basename "$f")"
    [[ "$n" =~ ^[A-Za-z0-9_.-]+\.idc$ ]] || return 1
    if grep -qE '^[[:space:]]*touch\.orientationAware[[:space:]]*=[[:space:]]*0' "$f"; then
      sed -E 's/^([[:space:]]*touch\.orientationAware[[:space:]]*=[[:space:]]*)0/\11/' "$f" > "$pd/$n"
      patched=1
    fi
  done
  [[ "$patched" -eq 1 ]] || return 1
  echo
  echo "# toolbox: touch follows display rotation (touch.orientationAware = 1)."
  echo "# A single file cannot be bind-mounted over /system (SELinux), a folder can."
  echo "on post-fs-data"
  echo "    mkdir /data/system/toolbox 0755 system system"
  echo "    mkdir /data/system/toolbox/idc 0755 system system"
  for f in "$src"/*.idc; do
    n="$(basename "$f")"
    if [[ -f "$pd/$n" ]]; then echo "    copy /toolbox_idc_$n /data/system/toolbox/idc/$n"
    else echo "    copy /system/usr/idc/$n /data/system/toolbox/idc/$n"; fi
    echo "    chmod 0644 /data/system/toolbox/idc/$n"
  done
  echo "    mount none /data/system/toolbox/idc /system/usr/idc bind"
}

build_boot_image() {
  # $1 = source boot image (device original), $2 = output image,
  # $3 = autostart shell command (empty = no autostart),
  # $4 = folder with the device's /system/usr/idc files (empty = no touch fix),
  # $5 = ADB TCP port (empty = ADB over USB only)
  local src="$1" out="$2" cmd="${3:-}" idc="${4:-}" tcp="${5:-}" t; t="$(mktemp -d)"
  ensure_adb_pubkey || { rm -rf "$t"; return 1; }
  python3 -I "$TOOLS/bootimg.py" unpack "$src" "$t/img" >/dev/null || { say_err "Image not built: cannot unpack $src"; rm -rf "$t"; return 1; }
  zcat "$t/img/ramdisk" > "$t/rd0.cpio" || { say_err "Image not built: ramdisk is not gzip"; rm -rf "$t"; return 1; }
  local f
  for f in default.prop init.freescale.rc init.freescale.emmc.rc init.freescale.sd.rc; do
    ramdisk_has "$t/rd0.cpio" "$f" || { say_err "Image not built: $f not found in ramdisk"; rm -rf "$t"; return 1; }
  done
  # default.prop: ADB on, no authorization prompt (key below); optionally also over network
  ramdisk_get "$t/rd0.cpio" default.prop > "$t/default.prop"
  local kv k v props=(ro.secure=0 ro.adb.secure=0 ro.debuggable=1 persist.sys.usb.config=adb)
  [[ -n "$tcp" ]] && props+=("service.adb.tcp.port=$tcp")
  for kv in "${props[@]}"; do
    k="${kv%%=*}"; v="${kv#*=}"
    if grep -q "^$k=" "$t/default.prop"; then sed -i "s|^$k=.*|$k=$v|" "$t/default.prop"; else printf '%s=%s\n' "$k" "$v" >> "$t/default.prop"; fi
  done
  python3 -I "$TOOLS/cpio_replace.py" "$t/rd0.cpio" "$t/rd1.cpio" default.prop "$t/default.prop" >/dev/null || { rm -rf "$t"; return 1; }
  # adb_keys: this PC's key
  python3 -I "$TOOLS/cpio_add.py" "$t/rd1.cpio" "$t/rd2.cpio" adb_keys "$ADB_PUBKEY" 100644 0 0 >/dev/null || { rm -rf "$t"; return 1; }
  # storage fix
  ramdisk_get "$t/rd2.cpio" init.freescale.emmc.rc > "$t/emmc.rc"
  python3 -I "$TOOLS/cpio_replace.py" "$t/rd2.cpio" "$t/rd3.cpio" init.freescale.sd.rc "$t/emmc.rc" >/dev/null || { rm -rf "$t"; return 1; }
  # autostart
  if [[ -n "$cmd" ]]; then
    ramdisk_get "$t/rd3.cpio" init.freescale.rc > "$t/init.freescale.rc"
    SVC="$AUTOSTART_SVC" CMD="$cmd" python3 -I - "$t/init.freescale.rc" <<'PY' || { say_err "Image not built: no 'on property:sys.boot_completed=1' in init.freescale.rc"; rm -rf "$t"; return 1; }
import os, sys
p = sys.argv[1]; svc = os.environ["SVC"]; cmd = os.environ["CMD"]
block = ['service %s /system/bin/sh -c "%s"' % (svc, cmd),
         "    user shell", "    group shell log", "    seclabel u:r:shell:s0",
         "    oneshot", "    disabled", ""]
out = []; done = False
for ln in open(p).read().split("\n"):
    if not done and ln.strip() == "on property:sys.boot_completed=1":
        out += block; out.append(ln); out.append("    start " + svc); done = True; continue
    out.append(ln)
open(p, "w").write("\n".join(out))
sys.exit(0 if done else 1)
PY
    python3 -I "$TOOLS/cpio_replace.py" "$t/rd3.cpio" "$t/rd4.cpio" init.freescale.rc "$t/init.freescale.rc" >/dev/null || { rm -rf "$t"; return 1; }
  else
    cp "$t/rd3.cpio" "$t/rd4.cpio"
  fi
  # LED daemon (Room Screen LED app). Runs as shell, because only system processes
  # and the shell may call the firmware's LED service. "$$" is a literal "$" for init.
  if [[ "$LED_SERVICE" == 1 ]]; then
    ramdisk_get "$t/rd4.cpio" init.freescale.rc > "$t/init3.rc"
    cat >> "$t/init3.rc" <<EOF_LED

# toolbox: LED daemon of the Room Screen LED app ($LED_PKG), restarted after 30 s if it ends
service $LED_SVC /system/bin/sh -c "while true; do CLASSPATH=\$\$(pm path $LED_PKG | cut -d: -f2) app_process /system/bin $LED_PKG.daemon.Main; sleep 30; done"
    user shell
    group shell log inet
    seclabel u:r:shell:s0
    oneshot
    disabled

on property:sys.boot_completed=1
    start $LED_SVC
EOF_LED
    python3 -I "$TOOLS/cpio_replace.py" "$t/rd4.cpio" "$t/rd4b.cpio" init.freescale.rc "$t/init3.rc" >/dev/null || { rm -rf "$t"; return 1; }
    mv "$t/rd4b.cpio" "$t/rd4.cpio"
    say_info "LED daemon service: included ($LED_SVC)"
  else
    say_info "LED daemon service: disabled in toolbox.conf"
  fi
  # touch follows display rotation
  local cur="$t/rd4.cpio"
  if [[ "$TOUCH_ROTATION_FIX" == 1 ]]; then
    if [[ -n "$idc" && -n "$(ls "$idc"/*.idc 2>/dev/null)" ]] && touch_fix_block "$idc" "$t/idcfix" > "$t/touch.rc"; then
      ramdisk_get "$cur" init.freescale.rc > "$t/init2.rc"
      cat "$t/touch.rc" >> "$t/init2.rc"
      python3 -I "$TOOLS/cpio_replace.py" "$cur" "$t/rd5.cpio" init.freescale.rc "$t/init2.rc" >/dev/null || { rm -rf "$t"; return 1; }
      cur="$t/rd5.cpio"
      local pf i=0
      for pf in "$t/idcfix"/*.idc; do
        i=$((i + 1))
        python3 -I "$TOOLS/cpio_add.py" "$cur" "$t/rd6-$i.cpio" "toolbox_idc_$(basename "$pf")" "$pf" 100644 0 0 >/dev/null || { rm -rf "$t"; return 1; }
        cur="$t/rd6-$i.cpio"
      done
      say_info "Touch rotation fix: included ($(ls "$t/idcfix" | paste -sd, -))"
    else
      say_warn "Touch rotation fix: not included (no touch config with orientationAware = 0 found)"
    fi
  else
    say_info "Touch rotation fix: disabled in toolbox.conf"
  fi
  gzip -9 -n -c "$cur" > "$t/img/ramdisk"
  python3 -I "$TOOLS/bootimg.py" pack "$t/img" "$out" >/dev/null || { say_err "Image not built: repack failed"; rm -rf "$t"; return 1; }
  rm -rf "$t"
  say_ok "Image built: $out ($(short_sha "$out")...)"
}

# ---- 1) Read device -------------------------------------------------------------
stage_read() {
  # Reads what the toolbox needs: boot partition (basis of every boot image),
  # firmware info and touch config.
  say_hdr "1) Read device (U-Boot ums, read only)"
  require_usb "1) Read device" || return 1
  local dev; dev="$(enter_ums)" || return 1
  check_not_mounted "$dev" || return 1
  local serial; serial="$(ums_serial "$dev")"
  [[ -n "$serial" ]] || { say_err "Device serial not found on /dev/$dev"; return 1; }
  local dir; dir="$(dev_dir "$serial")"; mkdir -p "$dir"
  local ts; ts="$(date +%Y%m%d-%H%M%S)"
  say_info "Device serial: $serial"
  say_info "Device folder: $dir"
  say_info "sudo is needed to read /dev/$dev."

  # boot partition (always)
  local bp; bp="$(part_by_label "$dev" boot)" || return 1
  local read_img="$dir/boot-read-$ts.img"
  sudo dd if="/dev/$bp" bs=4M status=none > "$read_img" || { say_err "Boot partition not read"; return 1; }
  say_ok "Boot partition read: $read_img ($(short_sha "$read_img")...)"
  local orig; orig="$(original_boot "$serial")"
  if [[ -f "$orig" ]]; then
    if cmp -s "$orig" "$read_img"; then say_info "Boot partition: identical to boot-original.img"
    else say_info "Boot partition: different from boot-original.img (flashed by this toolbox or updated)"; fi
  elif is_modified_boot "$read_img"; then
    say_warn "Boot partition is already modified, not stored as original."
    say_info "Place the stock boot image of this device at: $orig"
  else
    cp "$read_img" "$orig"
    say_ok "Original boot image stored: $orig"
  fi

  # firmware info (system partition, read without mounting)
  local sp; sp="$(part_by_label "$dev" system)" || sp=""
  if [[ -n "$sp" ]] && need debugfs; then
    if sudo debugfs -R "cat /build.prop" "/dev/$sp" 2>/dev/null > "$dir/build.prop"; then
      say_ok "Firmware info read: $dir/build.prop"
      grep -E '^ro\.build\.(display\.id|version\.release|date|fingerprint)=' "$dir/build.prop" | sed 's/^/    /' >&2
    else
      say_warn "Firmware info not read"
    fi
  else
    say_warn "Firmware info not read (debugfs or system partition not found)"
  fi

  # touch config (system partition, read without mounting)
  if [[ -n "$sp" ]] && need debugfs; then
    local idir; idir="$(idc_dir "$serial")"; mkdir -p "$idir"
    local names n
    names="$(sudo debugfs -R "ls -p /usr/idc" "/dev/$sp" 2>/dev/null | awk -F/ '$3 ~ /^100/ {print $6}' | grep -E '^[A-Za-z0-9_.-]+\.idc$')"
    if [[ -n "$names" ]]; then
      while read -r n; do sudo debugfs -R "cat /usr/idc/$n" "/dev/$sp" 2>/dev/null > "$idir/$n"; done <<< "$names"
      say_ok "Touch config read: $idir ($(printf '%s\n' "$names" | wc -l) files)"
    else
      say_warn "Touch config not read"
    fi
  fi

  say_info "The eMMC stays attached as a USB disk until the tablet loses power."
  say_info "Next: '2) Full backup' (optional, no power cycle needed), or disconnect 12V and reconnect it (DIP stays on download), then '3) Boot to RAM'."
}

# ---- 2) Full backup -------------------------------------------------------------
stage_full_backup() {
  say_hdr "2) Full backup (U-Boot ums, read only, optional)"
  require_usb "2) Full backup" || return 1
  local dev; dev="$(enter_ums)" || return 1
  check_not_mounted "$dev" || return 1
  local serial; serial="$(ums_serial "$dev")"
  [[ -n "$serial" ]] || { say_err "Device serial not found on /dev/$dev"; return 1; }
  local ts; ts="$(date +%Y%m%d-%H%M%S)"
  local bytes; bytes="$(disk_bytes "$dev")"
  say_info "Device serial: $serial"
  say_info "sudo is needed to read /dev/$dev."
  if confirm "Create a full eMMC backup ($bytes bytes, about $(( bytes / 3800000 / 60 )) minutes at 3.8 MB/s)?"; then
    mkdir -p "$BACKUP_DIR"
    local out="$BACKUP_DIR/$serial-emmc-$ts.img"
    sudo dd if="/dev/$dev" bs=4M status=progress > "$out" || { say_err "Full backup failed (dd)"; return 1; }
    local got; got="$(stat -c %s "$out")"
    [[ "$got" -eq "$bytes" ]] || { say_err "Full backup incomplete: $got of $bytes bytes"; return 1; }
    ( cd "$BACKUP_DIR" && sha256sum "$(basename "$out")" > "$(basename "$out").sha256" )
    say_ok "Full backup complete: $out"
  else
    say_info "Full backup skipped"
  fi
  say_info "The eMMC stays attached as a USB disk until the tablet loses power."
  say_info "Next: disconnect 12V and reconnect it (DIP stays on download), then '3) Boot to RAM'."
}

# ---- 3) Boot to RAM -------------------------------------------------------------
stage_ram() {
  # Boots the current boot image (the one '8) Permanently flash' would write) from RAM.
  say_hdr "3) Boot to RAM (starts Android with ADB, writes nothing)"
  require_usb "3) Boot to RAM" || return 1
  if [[ "$(detect_state)" == adb ]]; then
    say_ok "ADB detected: $(adb_serial)"
    confirm "Restart from RAM with the current boot image?" || return 0
  fi
  enter_fastboot || return 1
  local serial; serial="$(fastboot_serial)" || return 1
  build_toolbox_image "$serial" || return 1
  local img; img="$(toolbox_image "$serial")"
  say_info "Booting $(basename "$img") from RAM ..."
  FB boot "$img" >/dev/null 2>&1 || { say_err "fastboot boot failed"; return 1; }
  wait_adb || return 1
  wait_boot_completed
}

# ---- 4) Updates ----------------------------------------------------------------
pkg_state() {
  # $1 = package. Prints: enabled | disabled | missing
  A shell pm list packages 2>/dev/null | tr -d '\r' | grep -qx "package:$1" || { echo missing; return; }
  A shell pm list packages -d 2>/dev/null | tr -d '\r' | grep -qx "package:$1" && echo disabled || echo enabled
}
show_updates() {
  local p
  for p in "${UPDATE_PKGS[@]}"; do say_info "$(printf '%-40s %s' "$p" "$(pkg_state "$p")")"; done
}
set_updates() {
  # $1 = disable | enable
  local p st r
  for p in "${UPDATE_PKGS[@]}"; do
    st="$(pkg_state "$p")"
    [[ "$st" == missing ]] && { say_info "$(printf '%-40s %s' "$p" missing)"; continue; }
    if [[ "$1" == disable ]]; then r="$(A shell pm disable-user --user 0 "$p" 2>&1 | tr -d '\r')"
    else r="$(A shell pm enable --user 0 "$p" 2>&1 | tr -d '\r')"; fi
    say_info "$(printf '%-40s %s' "$p" "$(pkg_state "$p")")"
    [[ "$r" == *rror* || "$r" == *xception* ]] && say_err "$p: $r"
  done
}
menu_updates() {
  require_adb || return 1
  while true; do
    say_hdr "4) Updates"
    show_updates
    echo "  d) Disable all" >&2
    echo "  e) Enable all" >&2
    echo "  b) Back" >&2
    case "$(ask 'Choice:')" in
      d) set_updates disable; say_warn "Connect the tablet to a network only after disabling updates." ;;
      e) set_updates enable ;;
      b|"") return 0 ;;
      *) say_warn "Unknown choice" ;;
    esac
  done
}

# ---- 5) Apps -------------------------------------------------------------------
third_party_pkgs() { A shell pm list packages -3 2>/dev/null | tr -d '\r' | sed -n 's/^package://p' | sort; }
apps_install() {
  local files=() f
  shopt -s nullglob; files=("$APK_DIR"/*.apk); shopt -u nullglob
  local items=()
  for f in "${files[@]}"; do items+=("$(basename "$f")"); done
  items+=("Other file (enter path)")
  say_info "APK folder: $APK_DIR"
  local sel; sel="$(choose "Install which APK?" "${items[@]}")" || return 0
  if [[ "$sel" == "Other file (enter path)" ]]; then
    f="$(ask 'Path to APK:')"; f="${f/#\~/$HOME}"
  else
    f="$APK_DIR/$sel"
  fi
  [[ -f "$f" ]] || { say_err "File not found: $f"; return 1; }
  say_info "Installing $(basename "$f") ..."
  local r; r="$(A install -r "$f" 2>&1 | tr -d '\r' | tail -1)"
  if [[ "$r" == Success* ]]; then say_ok "Installed: $(basename "$f")"
  else say_err "Not installed: $(basename "$f") ($r)"; return 1; fi
}
apps_uninstall() {
  local pkgs; mapfile -t pkgs < <(third_party_pkgs)
  local p; p="$(choose "Uninstall which app?" "${pkgs[@]}")" || return 0
  confirm "Uninstall $p (app data is deleted)?" || { say_info "Cancelled"; return 0; }
  local r; r="$(A uninstall "$p" 2>&1 | tr -d '\r' | tail -1)"
  if [[ "$r" == Success* ]]; then say_ok "Uninstalled: $p"
  else say_err "Not uninstalled: $p ($r)"; return 1; fi
}
menu_apps() {
  require_adb || return 1
  while true; do
    say_hdr "5) Apps"
    echo "  i) Install" >&2
    echo "  u) Uninstall" >&2
    echo "  l) List installed apps (user apps)" >&2
    echo "  b) Back" >&2
    case "$(ask 'Choice:')" in
      i) apps_install ;;
      u) apps_uninstall ;;
      l) third_party_pkgs | sed 's/^/    /' >&2 ;;
      b|"") return 0 ;;
      *) say_warn "Unknown choice" ;;
    esac
  done
}

# ---- 6) Mods -------------------------------------------------------------------
mods_orientation() {
  say_info "Current: user_rotation=$(A shell settings get system user_rotation | tr -d '\r'), accelerometer_rotation=$(A shell settings get system accelerometer_rotation | tr -d '\r')"
  local sel; sel="$(choose "Orientation?" \
    "Landscape (user_rotation 0)" "Portrait (user_rotation 1)" \
    "Landscape flipped (user_rotation 2)" "Portrait flipped (user_rotation 3)" \
    "Auto-rotate")" || return 0
  if [[ "$sel" == Auto-rotate ]]; then
    A shell settings put system accelerometer_rotation 1
  else
    local r="${sel##*user_rotation }"; r="${r%)}"
    A shell settings put system accelerometer_rotation 0
    A shell settings put system user_rotation "$r"
  fi
  say_ok "Orientation set: $sel"
  say_info "Some launchers keep their own orientation (Lawnchair: Settings > Behavior > Screen rotation)."
}
home_activities() {
  A shell cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.HOME 2>/dev/null \
    | tr -d '\r' | grep -E '^ +[A-Za-z0-9_.]+/[A-Za-z0-9_.$]+$' | sed 's/^ *//' | grep -v '^com.android.settings/.FallbackHome$'
}
current_home() {
  A shell cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME 2>/dev/null \
    | tr -d '\r' | grep -E '^[A-Za-z0-9_.]+/[A-Za-z0-9_.$]+$' | tail -1
}
mods_launcher() {
  local acts; mapfile -t acts < <(home_activities)
  say_info "Current launcher: $(current_home)"
  [[ ${#acts[@]} -gt 0 ]] || { say_warn "No launcher found. Install one with '5) Apps'."; return 1; }
  local a; a="$(choose "Set which launcher?" "${acts[@]}")" || return 0
  local r; r="$(A shell cmd package set-home-activity "$a" 2>&1 | tr -d '\r')"
  if [[ "$r" == *uccess* ]]; then say_ok "Launcher set: $a"
  else say_err "Launcher not set: $a ($r)"; return 1; fi
}
accessibility_services() {
  A shell cmd package query-services --brief -a android.accessibilityservice.AccessibilityService 2>/dev/null \
    | tr -d '\r' | grep -E '^ +[A-Za-z0-9_.]+/[A-Za-z0-9_.$]+$' | sed 's/^ *//'
}
enabled_accessibility() {
  # Prints the enabled accessibility services, one per line.
  local v; v="$(A shell settings get secure enabled_accessibility_services | tr -d '\r')"
  [[ "$v" == null || -z "$v" ]] && return 0
  printf '%s\n' "$v" | tr ':' '\n'
}
full_component() {
  # pkg/.Svc -> pkg/pkg.Svc (Android stores the full name in the setting)
  local pkg="${1%%/*}" cls="${1#*/}"
  [[ "$cls" == .* ]] && cls="$pkg$cls"
  printf '%s/%s' "$pkg" "$cls"
}
mods_navigation() {
  say_info "Navigation buttons come from an app with an accessibility service (e.g. VirtualSoftKeys)."
  say_info "Install it with '5) Apps' first. Enabled services:"
  local e; e="$(enabled_accessibility)"
  if [[ -n "$e" ]]; then printf '%s\n' "$e" | sed 's/^/      /' >&2; else say_info "  (none)"; fi
  local svcs; mapfile -t svcs < <(accessibility_services)
  [[ ${#svcs[@]} -gt 0 ]] || { say_warn "No accessibility service found. Install a navigation app with '5) Apps'."; return 1; }
  local sel; sel="$(choose "Which service?" "${svcs[@]}")" || return 0
  local comp; comp="$(full_component "$sel")"
  local pkg="${comp%%/*}"
  local act; act="$(choose "Action for $sel?" "Enable" "Disable")" || return 0
  local list; list="$(printf '%s\n' "$e" | grep -v -x -F "$comp" | grep -v -x -F "$sel" | grep . | paste -sd: -)"
  if [[ "$act" == Enable ]]; then
    list="${list:+$list:}$comp"
    # Allow the overlay first: the service draws its buttons when it connects.
    A shell appops set "$pkg" SYSTEM_ALERT_WINDOW allow >/dev/null 2>&1
    A shell settings put secure enabled_accessibility_services "$list"
    A shell settings put secure accessibility_enabled 1
    if enabled_accessibility | grep -qx -F "$comp"; then
      say_ok "Accessibility service enabled: $comp"
      say_ok "Display over other apps allowed: $pkg"
    else
      say_err "Accessibility service not enabled: $comp"; return 1
    fi
  else
    if [[ -n "$list" ]]; then
      A shell settings put secure enabled_accessibility_services "$list"
    else
      A shell settings delete secure enabled_accessibility_services >/dev/null
      A shell settings put secure accessibility_enabled 0
    fi
    if enabled_accessibility | grep -qx -F "$comp"; then
      say_err "Accessibility service not disabled: $comp"; return 1
    else
      say_ok "Accessibility service disabled: $comp"
    fi
  fi
}
mods_sendkey() {
  local sel; sel="$(choose "Send which key?" "Back" "Home" "Recents")" || return 0
  local code
  case "$sel" in
    Back)    code=KEYCODE_BACK ;;
    Home)    code=KEYCODE_HOME ;;
    Recents) code=KEYCODE_APP_SWITCH ;;
  esac
  A shell input keyevent "$code" && say_ok "Key sent: $sel" || { say_err "Key not sent: $sel"; return 1; }
}
ntp_dumpsys() { A shell dumpsys network_time_update_service 2>/dev/null | tr -d '\r'; }
mods_time() {
  # NTP: the Condeco firmware reads the server list from the global setting ntp_servers
  # ("a;b;"), else from config_ntpServers. Some tablets have ntp_servers = "0.0.0.0;" (no time).
  # The list is read at boot, so a new server takes effect after a reboot.
  # Time zone: the shell may not set it (no SET_TIME_ZONE), so "Date & time" opens on the tablet.
  local saved list fetch
  saved="$(A shell settings get global ntp_servers | tr -d '\r')"
  list="$(ntp_dumpsys | sed -n 's/^ *Servers list: *//p' | sed 's/;$//; s/;/, /g')"
  fetch="$(ntp_dumpsys | sed -n 's/^ *LastNtpFetchTime: *//p')"
  if [[ -z "$saved" || "$saved" == null ]]; then say_info "NTP server:   firmware default ($list)"
  else say_info "NTP server:   $list (saved setting)"; fi
  if [[ -z "$fetch" || "$fetch" == -* ]]; then say_info "Last fetch:   never since boot"
  else say_info "Last fetch:   ${fetch#+} after boot"; fi
  say_info "Auto time:    $([[ "$(A shell settings get global auto_time | tr -d '\r')" == 1 ]] && echo on || echo off)"
  say_info "Time:         $(A shell date | tr -d '\r')"
  say_info "Time zone:    $(A shell getprop persist.sys.timezone | tr -d '\r')"
  local changed=0 sel
  sel="$(choose "NTP server:" "Set NTP server" "Firmware default" "Keep")" || return 0
  case "$sel" in
    "Set NTP server")
      local def="${NTP_SERVER:-}" a
      [[ -z "$def" && -n "$saved" && "$saved" != null ]] && def="$(printf '%s' "$saved" | sed 's/;$//; s/;/ /g')"
      a="$(ask "NTP server(s), separated by spaces [$def]:")"; a="${a:-$def}"
      local servers; servers="$(printf '%s' "$a" | tr ',;' '  ' | xargs | sed 's/ /;/g')"
      [[ -n "$servers" ]] || { say_err "NTP server not set: no server entered"; return 1; }
      A shell settings put global ntp_servers "'$servers;'" >/dev/null
      A shell settings put global auto_time 1 >/dev/null
      say_ok "NTP server set: ${servers//;/, } (automatic time on)"
      changed=1 ;;
    "Firmware default")
      A shell settings delete global ntp_servers >/dev/null
      say_ok "NTP server set: firmware default"
      changed=1 ;;
  esac
  if confirm "Open 'Date & time' on the tablet to choose the time zone?"; then
    A shell am start -a android.settings.DATE_SETTINGS >/dev/null 2>&1 \
      || { say_err "'Date & time' not opened on the tablet"; return 1; }
    say_info "On the tablet: switch off 'Automatic time zone' if shown, then 'Select time zone'."
    ask "Press Enter when the time zone is chosen on the tablet:" >/dev/null
    say_ok "Time zone: $(A shell getprop persist.sys.timezone | tr -d '\r')"
  fi
  if [[ "$changed" == 1 ]]; then
    say_warn "Not active yet: the NTP server takes effect after a reboot."
    if confirm "Reboot the tablet now?"; then
      A reboot >/dev/null 2>&1 && say_ok "Tablet reboots" || { say_err "Tablet not rebooted"; return 1; }
      say_info "Over the network adb reconnects within a minute after the reboot."
    fi
  fi
}
mods_wallpaper() {
  # The shell may not set the wallpaper (no SET_WALLPAPER), so the Room Screen
  # LED app does it: the image goes to /sdcard, the app's WallpaperReceiver sets it.
  A shell pm path "$LED_PKG" 2>/dev/null | grep -q '^package:' \
    || { say_err "Room Screen LED app not installed. Install room-screen-led.apk with '5) Apps' first."; return 1; }
  local sel; sel="$(choose "Wallpaper:" "Set an image" "Reset to default")" || return 0
  local res
  if [[ "$sel" == "Reset to default" ]]; then
    res="$(A shell am broadcast -n "$LED_PKG/.WallpaperReceiver" --ez reset true 2>&1 | tr -d '\r')"
  else
    local files=() f
    shopt -s nullglob nocaseglob
    for f in "$WALLPAPER_DIR"/*.{png,jpg,jpeg,webp}; do files+=("$(basename "$f")"); done
    shopt -u nullglob nocaseglob
    local src pick="Other file (enter path)"
    if [[ ${#files[@]} -gt 0 ]]; then
      files+=("Other file (enter path)")
      pick="$(choose "Which image? ($WALLPAPER_DIR)" "${files[@]}")" || return 0
    else
      say_info "No images in $WALLPAPER_DIR"
    fi
    if [[ "$pick" == "Other file (enter path)" ]]; then
      src="$(ask 'Image path (PNG, JPG or WebP):')"
      # trim spaces and the quotes a file manager adds when a file is dropped in, expand ~
      src="$(printf '%s' "$src" | sed -e 's/^[[:space:]]*//' -e 's/[[:space:]]*$//' -e "s/^'\(.*\)'$/\1/" -e 's/^"\(.*\)"$/\1/')"
      [[ "$src" == "~/"* ]] && src="$HOME/${src#\~/}"
      [[ -n "$src" ]] || { say_info "Cancelled"; return 0; }
    else
      src="$WALLPAPER_DIR/$pick"
    fi
    [[ -f "$src" ]] || { say_err "File not found: $src"; return 1; }
    local ext="${src##*.}"; ext="${ext,,}"
    local dst="/sdcard/Pictures/roomscreen-wallpaper.$ext"
    A shell mkdir -p /sdcard/Pictures >/dev/null 2>&1
    A push "$src" "$dst" >/dev/null 2>&1 || { say_err "Wallpaper not set: copy to $dst failed"; return 1; }
    A shell pm grant "$LED_PKG" android.permission.READ_EXTERNAL_STORAGE >/dev/null 2>&1
    res="$(A shell am broadcast -n "$LED_PKG/.WallpaperReceiver" --es path "$dst" 2>&1 | tr -d '\r')"
    A shell rm -f "$dst" >/dev/null 2>&1   # Android keeps its own copy
  fi
  # am prints e.g.: Broadcast completed: result=1, data="wallpaper set from ..."
  local data; data="$(printf '%s' "$res" | sed -n 's/.*data="\(.*\)".*/\1/p')"
  if printf '%s' "$res" | grep -q 'result=1'; then
    say_ok "Wallpaper: $data"
  else
    say_err "Wallpaper not changed: ${data:-$(printf '%s' "$res" | tail -1)}"; return 1
  fi
}
led_api() {
  # $1 = API path (status, config). Prints the answer of the Room Screen LED daemon on the tablet.
  A shell curl -s -m 5 "http://127.0.0.1:$LED_HTTP_PORT/api/$1" 2>/dev/null | tr -d '\r'
}
json_get() {
  # $1 = JSON text, $2 = dotted key (e.g. mqtt.error). Prints the value, empty if missing or null.
  python3 -I -c '
import json, sys
try:
    v = json.loads(sys.argv[1])
    for k in sys.argv[2].split("."):
        v = v[k]
except Exception:
    v = None
print("" if v is None else (str(v).lower() if isinstance(v, bool) else v))
' "$1" "$2"
}
mods_mqtt() {
  # Sends MQTT settings to the Room Screen LED daemon (POST /api/config from the tablet
  # itself, so no API token is needed), then reports the connection.
  local st; st="$(led_api status)"
  [[ -n "$(json_get "$st" version)" ]] \
    || { say_err "Room Screen LED daemon not reachable on port $LED_HTTP_PORT. Install room-screen-led.apk with '5) Apps' and flash an image with the LED service."; return 1; }
  local cfg; cfg="$(led_api config)"
  say_info "Enter keeps the value in [brackets] (from toolbox.conf, else from the tablet)."
  local host port user prefix pw a
  host="${MQTT_HOST:-$(json_get "$cfg" mqtt_host)}"
  port="${MQTT_PORT:-$(json_get "$cfg" mqtt_port)}"
  user="${MQTT_USER:-$(json_get "$cfg" mqtt_user)}"
  prefix="${MQTT_DISCOVERY_PREFIX:-$(json_get "$cfg" mqtt_discovery_prefix)}"
  a="$(ask "Host [$host]:")"; host="${a:-$host}"
  a="$(ask "Port [$port]:")"; port="${a:-$port}"
  a="$(ask "User [$user]:")"; user="${a:-$user}"
  local pw_from="keep the tablet's"; [[ -n "$MQTT_PASSWORD" ]] && pw_from="from toolbox.conf"
  flush_input
  read -r -s -p "Password (hidden) [$pw_from]: " pw; echo >&2
  [[ -n "$pw" ]] || pw="$MQTT_PASSWORD"
  a="$(ask "Discovery prefix [$prefix]:")"; prefix="${a:-$prefix}"
  [[ -n "$host" ]] || { say_err "MQTT not set: host missing"; return 1; }
  [[ "$port" =~ ^[0-9]+$ ]] && (( port >= 1 && port <= 65535 )) || { say_err "MQTT not set: port must be 1 to 65535"; return 1; }
  say_info "Host $host, port $port, user ${user:-(none)}, password $([[ -n "$pw" ]] && echo "new" || echo "unchanged"), prefix $prefix"
  confirm "Send these MQTT settings to the tablet?" || { say_info "Cancelled"; return 0; }
  # The JSON goes as a file, so the password is in no command line; deleted on both sides.
  local tmp; tmp="$(mktemp)"; chmod 600 "$tmp"
  MQTT_PW="$pw" python3 -I -c '
import json, os, sys
c = {"mqtt_enabled": True, "mqtt_host": sys.argv[1], "mqtt_port": int(sys.argv[2]),
     "mqtt_user": sys.argv[3], "mqtt_discovery_prefix": sys.argv[4]}
if os.environ["MQTT_PW"]:
    c["mqtt_password"] = os.environ["MQTT_PW"]
print(json.dumps(c))
' "$host" "$port" "$user" "$prefix" > "$tmp"
  local dst="/data/local/tmp/roomscreen-mqtt.json" res
  if A push "$tmp" "$dst" >/dev/null 2>&1; then
    res="$(A shell "curl -s -m 10 -X POST --data-binary @$dst http://127.0.0.1:$LED_HTTP_PORT/api/config; rm -f $dst" 2>&1 | tr -d '\r')"
  else
    res=""
  fi
  rm -f "$tmp"
  [[ -n "$res" ]] || { say_err "MQTT not set: copy to the tablet failed"; return 1; }
  local err; err="$(json_get "$res" error)"
  [[ -z "$err" || -n "$(json_get "$res" version)" ]] || { say_err "MQTT not set: $err"; return 1; }
  say_info "Saved. Waiting 5 s for the connection..."
  sleep 5
  st="$(led_api status)"
  if [[ "$(json_get "$st" mqtt.connected)" == "true" ]]; then
    say_ok "MQTT connected: $host:$port"
  else
    say_err "MQTT not connected: $(json_get "$st" mqtt.error)"; return 1
  fi
}
tablet_ip() {
  # Prints the tablet's first IPv4 address (not loopback), empty if none.
  A shell ip -4 -o addr show 2>/dev/null | tr -d '\r' | awk '$2 != "lo" {split($4, a, "/"); print a[1]; exit}'
}
mods_adb_network() {
  # ADB over TCP: now (adb tcpip, until reboot) or at every boot (saved, built into
  # the boot image as service.adb.tcp.port). adbd still requires this PC's key.
  local serial; serial="$(adb_serial)" || return 1
  local now; now="$(A shell getprop service.adb.tcp.port | tr -d '\r')"
  [[ "$now" =~ ^[1-9][0-9]*$ ]] && say_info "Now:          on (port $now)" || say_info "Now:          off"
  say_info "At boot:      $(saved_adb_tcp_desc "$serial") (saved setting)"
  say_info "* = setting for the boot image, requires '8) Permanently flash' to take effect"
  local sel; sel="$(choose "ADB over network:" "On now, until reboot" "On at every boot *" "Off (now and at boot) *")" || return 0
  case "$sel" in
    "On now, until reboot")
      is_network "$(adb_transport)" && { say_ok "ADB over network: already on (connected over the network)"; return 0; }
      A tcpip "$ADB_TCP_PORT" >/dev/null 2>&1 || { say_err "ADB over network not switched on: adb tcpip failed"; return 1; }
      sleep 3; A wait-for-device >/dev/null 2>&1
      local ip; ip="$(tablet_ip)"
      [[ -n "$ip" ]] && { mkdir -p "$DATA_DIR"; printf '%s' "$ip" > "$(last_host_file)"; }
      say_ok "ADB over network: on until reboot (port $ADB_TCP_PORT)"
      say_info "Connect with 'n) Network' or: adb connect ${ip:-<tablet IP>}:$ADB_TCP_PORT"
      ;;
    "On at every boot *")
      mkdir -p "$(dev_dir "$serial")"
      printf '%s' "$ADB_TCP_PORT" > "$(adb_tcp_file "$serial")"
      say_ok "ADB over network at boot saved: on (port $ADB_TCP_PORT)"
      say_warn "Not active yet: takes effect only after '8) Permanently flash'."
      say_info "'3) Boot to RAM' tests it once without writing; after a power cycle it is gone again."
      ;;
    "Off (now and at boot) *")
      if is_network "$(adb_transport)"; then
        confirm "This toolbox is connected over the network; switching off ends the connection. Continue?" || { say_info "Cancelled"; return 0; }
      fi
      local saved_before; saved_before="$(saved_adb_tcp_port "$serial")"
      rm -f "$(adb_tcp_file "$serial")"
      if [[ "$now" =~ ^[1-9][0-9]*$ ]]; then
        A usb >/dev/null 2>&1 || { say_err "ADB over network not switched off: adb usb failed"; return 1; }
        sleep 3; A wait-for-device >/dev/null 2>&1
      fi
      say_ok "ADB over network: off"
      if [[ -n "$saved_before" ]]; then
        say_warn "At boot still on: the flashed image changes only with '8) Permanently flash'."
      fi
      ;;
  esac
}
menu_mods() {
  require_adb || return 1
  while true; do
    say_hdr "6) Mods"
    echo "  o) Orientation" >&2
    echo "  l) Launcher" >&2
    echo "  n) Navigation buttons (accessibility app)" >&2
    echo "  w) Wallpaper (set an image, reset; needs the Room Screen LED app)" >&2
    echo "  t) Time server (NTP) and time zone" >&2
    echo "  k) Send key (back, home, recents)" >&2
    echo "  m) Room Screen LED: MQTT (send the settings from this PC)" >&2
    echo "  a) ADB over network (now, or at every boot *)" >&2
    echo "  b) Back" >&2
    echo "  * requires permanent flash to take effect" >&2
    case "$(ask 'Choice:')" in
      o) mods_orientation ;;
      l) mods_launcher ;;
      n) mods_navigation ;;
      w) mods_wallpaper ;;
      t) mods_time ;;
      k) mods_sendkey ;;
      m) mods_mqtt ;;
      a) mods_adb_network ;;
      b|"") return 0 ;;
      *) say_warn "Unknown choice" ;;
    esac
  done
}

# ---- 7) Autostart and 8) Permanently flash -----------------------------------
launcher_activity() {
  # $1 = package. Prints its launcher activity.
  A shell cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER "$1" 2>/dev/null \
    | tr -d '\r' | grep -E '^[A-Za-z0-9_.]+/[A-Za-z0-9_.$]+$' | tail -1
}
browser_pkgs() {
  A shell cmd package query-activities --brief -a android.intent.action.VIEW -c android.intent.category.BROWSABLE -d https://example.com 2>/dev/null \
    | tr -d '\r' | grep -E '^ +[A-Za-z0-9_.]+/[A-Za-z0-9_.$]+$' | sed 's/^ *//; s|/.*||' | sort -u
}
ask_autostart() {
  # Asks for the autostart target. Sets AS_CMD (init service command, empty = none)
  # and AS_DESC. Returns 1 on cancel.
  AS_CMD=""; AS_DESC=""
  local kind; kind="$(choose "Autostart what?" "An app" "A URL in a browser" "Nothing (ADB only)")" || return 1
  if [[ "$kind" == "Nothing (ADB only)" ]]; then
    AS_DESC="none (ADB only)"; return 0
  fi
  local delay; delay="$(ask "Delay after boot in seconds [$AUTOSTART_DELAY]:")"
  [[ -n "$delay" ]] || delay="$AUTOSTART_DELAY"
  [[ "$delay" =~ ^[0-9]+$ ]] || { say_err "Delay is not a number: $delay"; return 1; }
  case "$kind" in
    "An app")
      local pkgs; mapfile -t pkgs < <(third_party_pkgs)
      pkgs+=("Other package (enter name)")
      local p; p="$(choose "Which app?" "${pkgs[@]}")" || return 1
      [[ "$p" == "Other package (enter name)" ]] && p="$(ask 'Package name:')"
      local act; act="$(launcher_activity "$p")"
      [[ -n "$act" ]] || { say_err "Launcher activity not found: $p"; return 1; }
      AS_DESC="app $act after ${delay}s"
      AS_CMD="$(printf "sleep %s; am start -n '%s'" "$delay" "$act")" ;;
    "A URL in a browser")
      local url; url="$(ask 'URL (http:// or https://):')"
      [[ "$url" =~ ^https?://[^[:space:]\'\"\\\`$]+$ ]] || { say_err "URL not accepted (no spaces, quotes, backslashes, backticks or \$): $url"; return 1; }
      local br; mapfile -t br < <(browser_pkgs)
      br+=("System default")
      local b; b="$(choose "Which browser?" "${br[@]}")" || return 1
      AS_DESC="$url in $b after ${delay}s"
      if [[ "$b" == "System default" ]]; then AS_CMD="$(printf "sleep %s; am start -a android.intent.action.VIEW -d '%s'" "$delay" "$url")"
      else AS_CMD="$(printf "sleep %s; am start -a android.intent.action.VIEW -d '%s' -p '%s'" "$delay" "$url" "$b")"; fi ;;
  esac
}
build_toolbox_image() {
  # $1 = serial. Builds the current boot image (ADB, touch fix, LED daemon, saved autostart).
  local serial="$1" orig; orig="$(original_boot "$1")"
  [[ -f "$orig" ]] || { say_err "File not found: $orig"; say_info "Run '1) Read device' for this tablet first."; return 1; }
  ensure_idc_files "$serial" || say_warn "Touch config not found for $serial (run '1) Read device')"
  say_info "Autostart: $(saved_autostart_desc "$serial")"
  say_info "ADB over network: $(saved_adb_tcp_desc "$serial")"
  build_boot_image "$orig" "$(toolbox_image "$serial")" "$(saved_autostart_cmd "$serial")" "$(idc_dir "$serial")" \
    "$(saved_adb_tcp_port "$serial")"
}
warn_no_backup() {
  local serial="$1"
  shopt -s nullglob; local backups=("$BACKUP_DIR/$serial"-emmc-*.img); shopt -u nullglob
  if [[ ${#backups[@]} -eq 0 ]]; then
    say_warn "No full eMMC backup of $serial found in $BACKUP_DIR."
    say_info "The original boot image is stored in $(dev_dir "$serial") and can be flashed back."
  fi
}
flash_boot_fastboot() {
  # $1 = image, $2 = serial, $3 = autostart command (empty = none).
  # Needs the tablet's own U-Boot in fastboot (DIP on normal). fastboot cannot read back,
  # so the check is done after the reboot.
  local img="$1" serial="$2" cmd="${3:-}"
  local fs; fs="$(fastboot_serial)" || return 1
  [[ "$fs" == "$serial" ]] || { say_err "Wrong tablet: fastboot serial $fs, image built for $serial"; return 1; }
  local isize psize; isize="$(stat -c %s "$img")"; psize="$(fastboot_boot_partition_bytes)" || { say_err "Partition 'boot' not reported by fastboot"; return 1; }
  [[ "$isize" -le "$psize" ]] || { say_err "Image larger than partition: $isize > $psize bytes"; return 1; }
  say_info "Source: $img ($isize bytes)"
  say_info "Target: partition 'boot' via fastboot ($psize bytes, serial $fs)"
  confirm "Write the boot partition now?" || { say_info "Cancelled"; return 1; }
  local r; r="$(FB flash boot "$img" 2>&1)"
  if [[ "$r" == *FAILED* || "$r" != *OKAY* ]]; then
    say_err "Boot partition not written (fastboot)"; say_info "$(printf '%s' "$r" | tail -2)"; return 1
  fi
  say_ok "Boot partition written (fastboot)"
  FB reboot >/dev/null 2>&1
  wait_adb || return 1
  wait_boot_completed
  local svc; svc="$(A shell getprop "init.svc.$AUTOSTART_SVC" | tr -d '\r')"
  if [[ -n "$cmd" ]]; then
    [[ -n "$svc" ]] && say_ok "Boot partition verified after reboot: $AUTOSTART_SVC defined" \
                    || { say_err "Boot partition verified after reboot: $AUTOSTART_SVC not defined"; return 1; }
  else
    [[ -z "$svc" ]] && say_ok "Boot partition verified after reboot: $AUTOSTART_SVC not defined (ADB only)" \
                    || { say_err "Boot partition verified after reboot: $AUTOSTART_SVC still defined"; return 1; }
  fi
}
flash_boot() {
  # $1 = image, $2 = serial, $3 = autostart command.
  # From ADB: DIP on normal -> fastboot of the tablet's own U-Boot; DIP on download -> U-Boot ums.
  local img="$1" serial="$2" cmd="${3:-}"
  warn_no_backup "$serial"
  local st; st="$(detect_state)"
  if [[ "$st" == adb ]]; then
    st="$(reboot_to_bootloader)" || return 1
  fi
  if [[ "$st" == fastboot ]] && fastboot_boot_partition_bytes >/dev/null; then
    flash_boot_fastboot "$img" "$serial" "$cmd"
  else
    flash_boot_ums "$img" "$serial"
  fi
}
flash_boot_ums() {
  # $1 = image, $2 = serial the image was built for
  local img="$1" serial="$2"
  local dev; dev="$(enter_ums)" || return 1
  check_not_mounted "$dev" || return 1
  local us; us="$(ums_serial "$dev")"
  [[ "$us" == "$serial" ]] || { say_err "Wrong tablet: USB disk serial $us, image built for $serial"; return 1; }
  local part; part="$(part_by_label "$dev" boot)" || return 1
  local isize psize; isize="$(stat -c %s "$img")"; psize="$(disk_bytes "$part")"
  [[ "$isize" -le "$psize" ]] || { say_err "Image larger than partition: $isize > $psize bytes"; return 1; }
  say_info "Source: $img ($isize bytes)"
  say_info "Target: /dev/$part (partition 'boot', $psize bytes, serial $us)"
  confirm "Write the boot partition now?" || { say_info "Cancelled"; return 1; }
  sudo dd if="$img" of="/dev/$part" bs=4M conv=fsync status=progress || { say_err "Boot partition not written (dd)"; return 1; }
  say_info "Reading back ..."
  # Read back past the page cache into a file. No pipe into head: with pipefail
  # the SIGPIPE of dd would count as a failure. This shell writes the file, not
  # root: with fs.protected_regular=1 root may not open a user's file in /tmp.
  local rb; rb="$(mktemp)"
  if ! sudo dd if="/dev/$part" bs=4M iflag=direct count=$(( (isize + 4194303) / 4194304 )) status=none > "$rb"; then
    say_err "Boot partition written, read back failed"; rm -f "$rb"; return 1
  fi
  if cmp -s -n "$isize" "$rb" "$img"; then
    say_ok "Boot partition written and verified: identical to $(basename "$img")"
  else
    say_err "Boot partition written and verified: different from $(basename "$img")"; rm -f "$rb"; return 1
  fi
  rm -f "$rb"
  say_info "Now: disconnect 12V, DIP switch back to normal ($DIP_NORMAL), connect 12V. Then 's) Status / verify'."
}
menu_autostart() {
  say_hdr "7) Autostart (saves the setting, '8) Permanently flash' writes it)"
  require_adb || return 1
  local serial; serial="$(adb_serial)" || return 1
  say_info "Current autostart: $(saved_autostart_desc "$serial")"
  ask_autostart || return 0
  mkdir -p "$(dev_dir "$serial")"
  printf '%s' "$AS_CMD" > "$(autostart_cmd_file "$serial")"
  printf '%s' "$AS_DESC" > "$(autostart_desc_file "$serial")"
  say_ok "Autostart saved: $AS_DESC"
  say_warn "Not active yet: takes effect only after '8) Permanently flash'."
  say_info "'3) Boot to RAM' tests it once without writing; after a power cycle it is gone again."
}
stage_flash() {
  # Works from every state: ADB, fastboot, USB disk (ums), download mode.
  # Without ADB or fastboot the serial comes from the USB disk.
  say_hdr "8) Permanently flash (writes the boot image to the tablet)"
  require_usb "8) Permanently flash" || return 1
  local st serial; st="$(detect_state)"
  case "$st" in
    adb)      serial="$(adb_serial)" || return 1 ;;
    fastboot) serial="$(fastboot_serial)" || return 1 ;;
    *)        local dev; dev="$(enter_ums)" || return 1
              serial="$(ums_serial "$dev")"
              [[ -n "$serial" ]] || { say_err "Device serial not found on /dev/$dev"; return 1; } ;;
  esac
  build_toolbox_image "$serial" || return 1
  say_info "DIP on normal: fastboot of the tablet's own U-Boot. DIP on download: U-Boot ums (with read back)."
  flash_boot "$(toolbox_image "$serial")" "$serial" "$(saved_autostart_cmd "$serial")"
}

# ---- s) Status / verify ----------------------------------------------------------
stage_status() {
  say_hdr "Status"
  local st; st="$(detect_state)"
  case "$st" in
    adb)      local tr; tr="$(adb_transport)"
              if is_network "$tr"; then say_ok "State: adb over network ($(adb_serial), $tr)"
              else say_ok "State: adb over USB ($(adb_serial))"; fi ;;
    fastboot) say_ok "State: fastboot ($(fastboot_serial))"; return 0 ;;
    ums)      local d; d="$(find_ums_disks | head -1)"; say_ok "State: ums (/dev/$d, serial $(ums_serial "$d"))"
              say_info "To boot normally: disconnect 12V, DIP switch on normal ($DIP_NORMAL), connect 12V."; return 0 ;;
    download) say_ok "State: download mode ($IMX_USB_ID)"
              say_info "To boot normally: disconnect 12V, DIP switch on normal ($DIP_NORMAL), connect 12V."; return 0 ;;
    none)     say_warn "State: no tablet detected"
              local off; off="$(network_tablets | grep -v '(tablet ' | paste -sd' ' -)"
              [[ -z "$off" ]] || say_info "Network connection not ready: $off. After a reboot adb reconnects within a minute, or use 'n) Network'."
              return 0 ;;
  esac
  wait_boot_completed
  local serial; serial="$(adb_serial)"
  say_info "Boot device:  $(A shell getprop ro.boot.storage_type | tr -d '\r')"
  say_info "Firmware:     $(A shell getprop ro.build.display.id | tr -d '\r')"
  local svc; svc="$(A shell getprop "init.svc.$AUTOSTART_SVC" | tr -d '\r')"
  say_info "Autostart:    $AUTOSTART_SVC ${svc:-not defined}"
  say_info "Foreground:   $(A shell 'dumpsys activity activities 2>/dev/null | grep -m1 mResumedActivity' 2>/dev/null | grep -oE '[A-Za-z0-9_.]+/[A-Za-z0-9_.$]+' | head -1)"
  say_info "Launcher:     $(current_home)"
  say_info "Navigation:   $(enabled_accessibility | paste -sd, - | sed 's/^$/no accessibility service enabled/')"
  local led; led="$(A shell getprop "init.svc.$LED_SVC" | tr -d '\r')"
  say_info "LED daemon:   $LED_SVC ${led:-not defined}"
  local tcp; tcp="$(A shell getprop service.adb.tcp.port | tr -d '\r')"
  if [[ "$tcp" =~ ^[1-9][0-9]*$ ]]; then say_info "ADB network:  on (port $tcp), at boot: $(saved_adb_tcp_desc "$serial") (saved setting)"
  else say_info "ADB network:  off, at boot: $(saved_adb_tcp_desc "$serial") (saved setting)"; fi
  say_info "Touch:        $(A shell 'grep -q " /system/usr/idc " /proc/mounts && echo follows display rotation || echo fixed to the base orientation' | tr -d '\r')"
  say_info "Rotation:     user_rotation=$(A shell settings get system user_rotation | tr -d '\r'), accelerometer_rotation=$(A shell settings get system accelerometer_rotation | tr -d '\r')"
  say_info "Device data:  $(dev_dir "$serial")"
  say_info "Updates:"
  show_updates
}

# ---- n) Network ------------------------------------------------------------------
last_host_file() { printf '%s/last-host' "$DATA_DIR"; }
network_connect() {
  # $1 = host or host:port. Connects ADB over the network and checks that it is a tablet.
  local h="$1"; [[ "$h" == *:* ]] || h="$h:$ADB_TCP_PORT"
  # A connection left over from before a reboot stays "offline"; drop it and connect anew.
  adb disconnect "$h" >/dev/null 2>&1
  local r i; r="$(adb connect "$h" 2>&1 | tr -d '\r')"
  for i in 1 2 3 4 5; do
    adb devices 2>/dev/null | awk 'NR>1 {print $1, $2}' | grep -qx -F "$h device" && break
    sleep 1
  done
  adb devices 2>/dev/null | awk 'NR>1 {print $1, $2}' | grep -qx -F "$h device" \
    || { say_err "Not connected: $h ($r)"; return 1; }
  local info; info="$(adb -s "$h" shell 'echo "$(getprop ro.hardware) $(getprop ro.serialno)"' 2>/dev/null < /dev/null | tr -d '\r')"
  [[ "${info%% *}" == freescale ]] || { adb disconnect "$h" >/dev/null 2>&1; say_err "Not connected: $h is not a tablet"; return 1; }
  mkdir -p "$DATA_DIR"; printf '%s' "${h%:*}" > "$(last_host_file)"
  say_ok "Connected: $h (tablet ${info#* })"
}
network_tablets() {
  # Prints one line per network connection to a tablet: "IP:port (tablet SERIAL)", or
  # "IP:port (offline)" etc. for a connection that is not ready (only the last host the
  # toolbox used, since such a connection cannot be asked what it is).
  local last t st info; last="$(cat "$(last_host_file)" 2>/dev/null)"
  adb devices 2>/dev/null | awk 'NR>1 && $1 ~ /:[0-9]+$/ {print $1, $2}' | while read -r t st; do
    if [[ "$st" == device ]]; then
      info="$(adb -s "$t" shell 'echo "$(getprop ro.hardware) $(getprop ro.serialno)"' 2>/dev/null < /dev/null | tr -d '\r')"
      [[ "${info%% *}" == freescale ]] && echo "$t (tablet ${info#* })"
    elif [[ -n "$last" && "${t%:*}" == "$last" ]]; then
      echo "$t ($st)"
    fi
  done
}
menu_network() {
  say_hdr "n) Network (ADB over network)"
  say_info "Needs ADB over network on the tablet ('6) Mods > ADB over network', over USB once)."
  local conns=() c
  while IFS= read -r c; do [[ -n "$c" ]] && conns+=("$c"); done < <(network_tablets)
  if [[ ${#conns[@]} -eq 0 ]]; then say_info "Connected: none"
  else for c in "${conns[@]}"; do say_info "Connected: $c"; done; fi
  local items=("Connect")
  for c in "${conns[@]}"; do items+=("Disconnect $c"); done
  local sel; sel="$(choose "Network:" "${items[@]}")" || return 0
  case "$sel" in
    Connect)
      local last h; last="$(cat "$(last_host_file)" 2>/dev/null)"
      h="$(ask "Tablet IP or host name${last:+ [$last]}:")"; h="${h:-$last}"
      [[ -n "$h" ]] || { say_info "Cancelled"; return 0; }
      network_connect "$h" ;;
    "Disconnect "*)
      local t; t="$(awk '{print $2}' <<< "$sel")"
      adb disconnect "$t" >/dev/null 2>&1
      if adb devices 2>/dev/null | awk 'NR>1 {print $1}' | grep -qx -F "$t"; then say_err "Not disconnected: $t"; return 1; fi
      say_ok "Disconnected: $t" ;;
  esac
}

# ---- Menu ----------------------------------------------------------------------
check_tools() {
  local miss=0 t f
  for t in adb fastboot imx_usb lsblk findmnt udevadm sudo python3 cpio gzip; do
    need "$t" || { say_err "Tool not found: $t"; miss=1; }
  done
  need debugfs || say_warn "Tool not found: debugfs (firmware info is skipped)"
  for f in "$UBOOT_FASTBOOT_IMG" "$UBOOT_UMS_IMG" "$TOOLS/bootimg.py" "$TOOLS/cpio_replace.py" "$TOOLS/cpio_add.py"; do
    [[ -f "$f" ]] || { say_err "File not found: $f"; miss=1; }
  done
  return $miss
}
menu() {
  while true; do
    say_hdr "Condeco Toolbox${SER:+ (tablet $SER)}"
    cat >&2 <<'MENU'
  s) Status / verify
  1) Read device          U-Boot ums, read only
  2) Full backup          U-Boot ums, read only, optional
  3) Boot to RAM          starts Android with ADB, writes nothing
  4) Updates              show, disable, enable
  5) Apps                 install, uninstall
  6) Mods                 orientation, launcher, navigation, wallpaper, time, keys, MQTT, ADB over network *
  7) Autostart *          app, URL in a browser, none
  8) Permanently flash    writes the boot image to the tablet
  n) Network              connect or disconnect ADB over network
  q) Quit
  * requires permanent flash to take effect
MENU
    local c; c="$(ask 'Choice:')"
    [[ "$c" =~ ^[s1-8]$ ]] && several_tablets && continue
    case "$c" in
      s) stage_status ;;
      1) stage_read ;;
      2) stage_full_backup ;;
      3) stage_ram ;;
      4) menu_updates ;;
      5) menu_apps ;;
      6) menu_mods ;;
      7) menu_autostart ;;
      8) stage_flash ;;
      n) menu_network ;;
      q) return 0 ;;
      *) say_warn "Unknown choice" ;;
    esac
  done
}
usage() {
  cat >&2 <<'USAGE'
Usage: condeco-toolbox.sh [--serial SERIAL] [--host HOST[:PORT]] [COMMAND]
Commands: status, read, backup, ram, updates, apps, mods, autostart, flash, key back|home|recents
Without a command the interactive menu starts. --host connects ADB over the network
first (steps 1, 2, 3 and 8 still need USB).
USAGE
}

if [[ "${TOOLBOX_NO_MAIN:-0}" != "1" ]]; then
  HOST=""
  while [[ "${1:-}" == --serial || "${1:-}" == --host ]]; do
    [[ -n "${2:-}" ]] || { usage; exit 2; }
    if [[ "$1" == --serial ]]; then SER="$2"; else HOST="$2"; fi
    shift 2
  done
  check_tools || { say_err "Requirements missing (see above)."; exit 1; }
  [[ -z "$HOST" ]] || network_connect "$HOST" || exit 1
  case "${1:-}" in
    ""|-h|--help) ;;
    *) several_tablets && exit 1 ;;
  esac
  case "${1:-}" in
    "")        menu ;;
    status)    stage_status ;;
    read)      stage_read ;;
    backup)    stage_full_backup ;;
    ram)       stage_ram ;;
    updates)   menu_updates ;;
    apps)      menu_apps ;;
    mods)      menu_mods ;;
    autostart) menu_autostart ;;
    flash)     stage_flash ;;
    key)       require_adb || exit 1
               case "${2:-}" in
                 back)    A shell input keyevent KEYCODE_BACK ;;
                 home)    A shell input keyevent KEYCODE_HOME ;;
                 recents) A shell input keyevent KEYCODE_APP_SWITCH ;;
                 *)       usage; exit 2 ;;
               esac ;;
    -h|--help) usage ;;
    *)         usage; exit 2 ;;
  esac
fi
