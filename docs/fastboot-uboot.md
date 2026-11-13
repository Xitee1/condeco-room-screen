# fastboot-U-Boot für USB-only-Provisionierung

Stand: 2026-11-12, abends. Noch nichts davon umgesetzt, nur dokumentiert. Test geplant für den Folgetag.

## Ziel
Fabrikneue Condeco-Tablets ohne serielle Konsole einrichten:

1. DIP-Schalter auf Download-Modus (Off, On, Off, Off), Micro-USB an den PC, 12 V an.
2. Per USB (SDP) ein U-Boot in den RAM laden, das **in fastboot geht** statt Android zu starten.
3. `fastboot flash boot boot-perm.img` (ADB + Autostart), DIP zurück auf normal, neu starten.
4. Rest per `provision/provision.sh` über ADB (Updates aus, Apps, Launcher, Querformat).

Schritt 2 ist das fehlende Stück.

## Befunde bis jetzt

### Das Stock-U-Boot
- `U-Boot 2017.03-00007-g04277f4 (Mar 30 2021 - 11:45:54 +0000)`, NXP `uboot-imx` aus dem Android-BSP. Der Build-Pfad steht im Binary: `/home/Condecodev/myagent/_work/19/s/vendor/nxp-opensource/uboot-imx/`.
- Liegt im eMMC-Boot-Bereich 0. Sicherung: `emmc-sicherung/emmc-boot0-2026-11-12.img`, identische Kopie `provision/images/uboot.imx` (SHA-256 `20cb836eb28eb7a212c7d283f0058fafaf3bbd3b857bbf8eae221e9585a16140`).
- Keine gespeicherte Umgebung („bad CRC, using default environment"). Werte zur Laufzeit: `bootcmd=boota mmc2`, `bootdelay=5`, `fastboot_dev=mmc2`.
- HAB im Entwicklungsmodus (`HAB security state: development mode (0x56787856)`). Es wird keine Signatur geprüft, auch ein verändertes Image lädt.

### Laden über USB mit imx_usb (getestet)
- `imx_usb provision/images/uboot.imx` mit `/etc/imx-loader.d/mx6_usb_work.conf`:
  - DCD geladen @0x910000, 752 Bytes → DDR-Init klappt
  - Binary nach 0x177ff000 geladen, Länge 0x98000 (622.592 Bytes)
  - Sprung nach 0x177ff400, Rückgabewert 0
- Das geladene U-Boot läuft normal hoch und führt `boota mmc2` aus → **Android bootet** (per Serial bestätigt). Es geht nicht in fastboot.
- Den Download-Modus kann man auch per Software auslösen: am U-Boot-Prompt `bmode usb`. Ohne Zugang zum U-Boot (frisches Gerät) bleibt nur der DIP-Schalter.

### Wie der bootcmd entsteht (Grund, warum `boota mmc2` nicht im Image steht)
`strings -t x uboot.imx` zeigt:

| Offset | String | Bedeutung |
|---|---|---|
| 0x6bbc4 | `fastboot_dev` | Variable mit dem Boot-Gerät |
| **0x6bbd1** | **`boota mmc%d`** | Formatstring, daraus wird zur Laufzeit `bootcmd` gebaut (sprintf mit Gerätenummer 2) |
| 0x6bc2e | `boota mmc%d recovery` | Recovery-Variante |
| 0x6bae9 | `fastboot 0` | Befehl, mit dem U-Boot selbst in fastboot geht (z. B. nach „Got bootloader commands!") |
| 0x5f92e | `Recovery key pressed (SNVS_LPGPR_REG is %08X)` | Reboot-Modus wird über das SNVS-Register LPGPR übergeben |

Bytes an 0x6bbd1 (12 Bytes inkl. Null): `62 6f 6f 74 61 20 6d 6d 63 25 64 00` = `boota mmc%d\0`.
Der Offset liegt im Bereich, den imx_usb in den RAM lädt (0x0 bis 0x98000).

## Variante A (empfohlen, ohne Kompilieren): Formatstring patchen
`boota mmc%d\0` wird durch `fastboot 0\0\0` ersetzt. Das sind ebenfalls 12 Bytes, die Länge bleibt gleich. sprintf ignoriert das überzählige Argument, also wird `bootcmd=fastboot 0`. Nach `bootdelay` (5 s) geht U-Boot dann von selbst in fastboot, ohne Tastendruck.

### Patch erzeugen (nur Datei am PC, Gerät bleibt unberührt)
```bash
cd "provision/images"
python3 - <<'PY'
src="uboot.imx"; dst="uboot-fastboot.imx"; off=0x6bbd1
b=bytearray(open(src,"rb").read())
assert b[off:off+12]==b"boota mmc%d\0", b[off:off+12]
b[off:off+12]=b"fastboot 0\0\0"
open(dst,"wb").write(b); print("ok", dst)
PY
cmp -l uboot.imx uboot-fastboot.imx | wc -l   # erwartet: 10 geänderte Bytes
```

### Test (schreibt nichts auf das Gerät)
1. Gerät in den Download-Modus (DIP oder `bmode usb`), `lsusb` zeigt `15a2:0061`.
2. `imx_usb provision/images/uboot-fastboot.imx`
3. Erwartet: Nach ca. 5 s meldet sich das fastboot-Gadget (`lsusb` zeigt `18d1:0d02`, `fastboot devices` zeigt die Seriennummer).
4. Wenn ja: `fastboot boot provision/images/boot-adb.img` (RAM-Test) bzw. später `fastboot flash boot …`.
5. Wenn nicht: Strom aus und wieder an, das Gerät ist unverändert. Mit Serial zusehen, was U-Boot macht.

### Hinweise
- Der Patch betrifft nur die RAM-Kopie, das U-Boot im eMMC bleibt original.
- Das gepatchte U-Boot **nie nach boot0 flashen**. Das Gerät ginge sonst bei jedem Start in fastboot.
- Falls es irgendwann eine gespeicherte Umgebung mit eigenem `bootcmd` gibt, wird der Formatstring nicht mehr benutzt. Auf den Condeco-Geräten ist bisher keine gespeichert (bad CRC).
- Für `provision.sh`: `UBOOT_IMG` auf `images/uboot-fastboot.imx` umstellen. Danach führt Stufe A direkt zu fastboot.

## Variante B: Reboot-Modus-Flag über SDP setzen (Hypothese)
Android `reboot bootloader` funktioniert auf dem Gerät: U-Boot meldet „Fastboot: Got bootloader commands!" und geht in fastboot. NXP übergibt diesen Wunsch über das Register SNVS_LPGPR. Das überlebt einen Warmstart, aber keinen Stromausfall.
- Register (i.MX6): SNVS-Basis 0x020CC000 + LPGPR 0x68 = **0x020CC068** (noch zu verifizieren).
- Das Bit ist unbekannt. Prüfen: über Serial nach einem `reboot bootloader` am U-Boot-Prompt `md.l 0x020cc068 1` lesen. Alternativ im NXP-Quelltext nachsehen (`fastboot_enable_flag`, `ANDROID_FASTBOOT_BOOT`).
- Idee: Vor dem Sprung ins U-Boot den Wert per SDP schreiben, z. B. mit `uuu` (`SDP: write -f <4-Byte-Datei> -addr 0x020cc068`). Danach `SDP: boot`/`jump`.
- Unsicher: Das Boot-ROM erlaubt Schreibzugriffe evtl. nur auf bestimmte Adressbereiche (DCD-Whitelist). Ob SNVS dazugehört, ist offen.
- Vorteil gegenüber A: Das Image bleibt völlig unverändert.

## Variante C: U-Boot selbst bauen (Fallback)
- Quelle: NXP `uboot-imx`, Zweig passend zum Android-O8.0-BSP (U-Boot 2017.03), Board `mx6sabresd`/`mx6dl` mit Android-Konfiguration.
- `CONFIG_BOOTCOMMAND="fastboot 0"` bzw. die Android-Fastboot-Logik so anpassen, dass bei USB-Boot fastboot startet (neuere NXP-U-Boots machen das mit `is_boot_from_usb()` für uuu).
- DDR-Init: DCD aus dem Stock-Image übernehmen. Der IVT bei Datei-Offset 0x400 zeigt auf die DCD. Die Schreibbefehle als `imximage.cfg` (`DATA 4 <addr> <val>`) nachbauen, damit die RAM-Timings dieses Boards stimmen.
- Board-Eigenheiten: PMIC PFUZE100, eMMC an USDHC4 (`mmc2`), Konsole UART1 (ttymxc0, 115200), Panel LVDS, Standard Hannstar-XGA.
- Aufwand: Toolchain (arm-linux-gnueabihf), Build, Test per imx_usb. Deutlich mehr als A.

## Testplan (Folgetag)
- [ ] Variante A: `uboot-fastboot.imx` erzeugen, 10 geänderte Bytes prüfen.
- [ ] Gerät #1 mit `bmode usb` in den Download-Modus, `imx_usb uboot-fastboot.imx`, prüfen ob `18d1:0d02` / `fastboot devices` erscheint. Serial zum Mitlesen angeschlossen lassen.
- [ ] Bei Erfolg: `fastboot boot boot-adb.img` → ADB kommt.
- [ ] Danach an einem zweiten, fabrikneuen Gerät den kompletten Weg ohne Serial: DIP → imx_usb → fastboot → eMMC-Sicherung (Weg klären, z. B. U-Boot `ums` über fastboot `oem`/ucmd oder erst ADB+Root) → flash boot-perm → provision.sh.
- [ ] Offene Frage: eMMC-Sicherung ohne Serial. In fastboot gibt es kein „read". Möglich: das gepatchte U-Boot statt `fastboot 0` gleich `ums 0 mmc 2` ausführen lassen (eigene Patch-Variante, `ums 0 mmc 2` ist ebenfalls kurz genug).
- [ ] Falls A scheitert: Variante B prüfen (LPGPR lesen), sonst C.
