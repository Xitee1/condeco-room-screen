# Condeco V2 Room Screen umnutzen (Home-Assistant-Dashboard)

Ziel: Gerät gehört uns, soll statt Elektroschrott eine Website / HA-Dashboard anzeigen.

## Gerät
- Condeco V2 Room Screen, Modell T201502 (new), App „ConnectV2“ 2.0.0.103, Firmware 8.4.6
- Laut Eptura-Doku: i.MX6 Dual, Android 8, 8 GB eMMC, microSD-Steckplatz, 2× USB-Host, 10/100 Ethernet
- Tatsächlich: Auf der Platine ist nur der Footprint für den microSD-Halter vorhanden, der Halter ist nicht bestückt.
- Platine vermutlich Boundary Devices i.MX6 (Nitrogen6x-Familie)
- Strom: PoE 48/56 V; 12-V-Eingang (0,55 A) laut Hersteller für Entwicklung und Fehlersuche
- Firmware-Images in diesem Ordner: Boundary Android 8.0 (o800-*-20180907.zip)
  - `o800-nitrogen6x-…` gilt für Nitrogen6X/MAX/SOM/SOMv2/VM und BD-SL-i.MX6, passt am ehesten zum i.MX6 Dual
  - Voraussetzung: U-Boot v2017.07 oder neuer auf dem Gerät

## Stand 2026-11-12
- Online (PoE) startet das Gerät sofort ein Update → abgebrochen bei 19 %. Seitdem nur offline am 12-V-Netzteil betreiben.
- Offline: „System ist up to date“, dann „Warten auf Kalendereinstellungen…“
- App-Einstellungen per Wischgeste + PIN 000000: Sprache, Zeitzone, Netzwerk, Zustandsabfrage, NTP, Werkseinstellungen Reset
- Aus der App heraus kein Weg in die Android-Einstellungen gefunden; die Benachrichtigungsleiste lässt sich nicht herunterziehen. Eingabe nur per Touch und Bildschirmtastatur.
- Micro-USB zum PC im Normalbetrieb: kein USB-Gerät sichtbar. Laut Eptura wird der Port zum Flashen erst über die DIP-Schalter aktiv (siehe unten).

### Offizieller Weg laut Eptura: Condeco Flash Utility
Quelle: [Eptura Knowledge Center – Condeco Flash Utility](https://knowledge.eptura.com/Engage/08-Condeco_screens_and_devices/Eptura_Device_Hub/120-Condeco_Flash_Utility). Damit spielt der Hersteller Android und die Condeco-App neu auf („manually update or factory reset“).
- Benötigt:
  - Flash-Utility-Paket (`Condeco Flash Utility.zip`, ca. 850 MB, Ordner `CONDECO FLASH UTILITY` und `Images`), nur auf Anfrage über den Eptura-Support. Am 2026-11-12 gesucht: kein öffentlicher Download, nur fragwürdige Drittseiten.
  - archive.org: Die Condeco-Hilfe von 2022 verlinkte den Download unter `support.condecosoftware.com/s/article/Screen-Flash-Utility-Download`, Login mit dem „My Condeco Portal“-Konto (Paket damals 1,4 GB). Archiviert ist nur die Login-Weiterleitung, keine Datei.
  - Windows-10-PC mit `CondecoFlashUtility.exe`, das NXP MfgTool startet
  - Micro-USB-Kabel, PoE oder 12-V-Netzteil, PZ0-Schraubendreher, kleines Werkzeug für DIP-Schalter
- Ablauf am Meeting Room Screen:
  1. Strom trennen, zwei Schrauben hinten lösen, Abdeckung abziehen (Lautsprecherkabel hängt an der Abdeckung).
  2. DIP-Schalter auf **Off, On, Off, Off** stellen (ON = Schalter nach rechts).
  3. Strom anschließen, Micro-USB zum PC.
  4. MfgTool zeigt das Gerät an → Start → Statusbalken grün = fertig.
  5. DIP-Schalter zurück auf **On, Off, On, Off**, Abdeckung schließen.
- Die DIP-Stellung Off, On, Off, Off ist der USB-Download-Modus des i.MX6. Der Prozessor meldet sich dann direkt am PC, unabhängig von der Software auf dem eMMC. Das Paket enthält damit auch den passenden U-Boot für diese Platine.

### Sicherung des eMMC vom Gerät
- Der eMMC (8 GB) enthält das komplette Condeco-Android inkl. Kernel und Device Tree. U-Boot liegt bei Boundary-Platinen meist im SPI-Flash.
- Ein vollständiges Abbild ist die Sicherung vor jedem Überschreiben und zeigt die platinenspezifischen Einstellungen (Board-Name, Display, Device Tree).
- Möglicher Weg: U-Boot-Prompt über die serielle Konsole, dort den eMMC per `ums` als USB-Laufwerk am Micro-USB freigeben und am PC mit `dd` kopieren.
- Alternative ohne Konsole: Download-Modus (DIP) und einen passenden U-Boot über USB in den RAM laden (NXP `uuu` oder `imx_usb_loader`). Dafür muss bekannt sein, welche Platine und wie viel RAM verbaut sind.

### Weg über externes Startmedium (USB-Stick oder microSD)
- Das Boot-Skript im Boundary-Image (`boot.scr`) lädt Android von dem Datenträger, von dem U-Boot es gestartet hat (`androidboot.bootdevice`: mmc0, mmc1 oder USB). Android läuft dann komplett von der Karte, der eMMC mit der Condeco-Software bleibt unverändert.
- Ohne Startmedium startet das Gerät wie bisher. Der Versuch ist also gefahrlos.
- Das Skript wählt den Device Tree über die U-Boot-Variable `board` (`imx6q-<board>.dtb`). Im Image liegen DTBs für nitrogen6x, nitrogen6_max, nitrogen6_som2, nitrogen6_vm und sabrelite. Setzt die Condeco-Firmware einen eigenen Board-Namen, bricht der Start von der Karte ab und das Gerät startet normal vom eMMC.
- Fertiges Image: `sd-karte/o800-nitrogen6x-sdcard.img` (3,52 GiB, GPT wie bei Boundary, alle 6 Dateisysteme mit `e2fsck` geprüft). Erzeugt mit `sd-karte/build_sd.py` aus der ZIP. Dasselbe Image passt für USB-Stick und microSD.

## Nächste Schritte
1. Platine ansehen und notieren: Aufdruck (Board-Name, Boundary-Teilenummer), aktuelle DIP-Schalter-Stellung (erwartet: On, Off, On, Off), freie Stiftleisten für die serielle Konsole (3–4 Pins TX/RX/GND).
2. Download-Modus testen (ändert nichts am Gerät): DIP auf Off, On, Off, Off, 12 V an, Micro-USB zum Linux-PC, `lsusb` ausführen. Erwartet: ein Freescale/NXP-Gerät (Hersteller-ID `15a2`). Danach DIP zurück auf On, Off, On, Off.
3. Intern klären, ob es noch ein „My Condeco Portal“-Konto gibt; sonst beim Eptura-Support das Flash-Utility-Paket anfragen.
4. Image auf einen USB-Stick schreiben (mind. 8 GB, wird komplett überschrieben):
   - GNOME Disks: Stick wählen → Menü → „Laufwerksabbild wiederherstellen“ → `o800-nitrogen6x-sdcard.img`
   - oder per `dd` (Gerätenamen vorher mit `lsblk` prüfen): `sudo dd if=o800-nitrogen6x-sdcard.img of=/dev/sdX bs=4M conv=fsync status=progress`
5. Gerät stromlos machen, Stick in die USB-A-Buchse stecken, 12 V anschließen und beobachten:
   - Android-Startbildschirm von Boundary statt Condeco → läuft vom Stick, weiter mit Schritt 7.
   - Condeco startet wie gewohnt → U-Boot sucht nicht auf USB oder der Board-Name passt nicht, weiter mit Schritt 6.
6. Alternativen:
   - microSD-Halter in den Footprint einlöten (Bauform am Footprint bestimmen; prüfen, ob die Bauteile rund um den Footprint ebenfalls fehlen), dann dasselbe mit Karte.
   - Serielle Konsole (115200 Baud, USB-UART-Adapter 3,3 V): am U-Boot-Prompt `printenv` ausgeben (`board`, `bootcmd`, `boot_targets`) und den Start vom Stick gezielt auslösen.
7. Unter Boundary-Android: Kiosk-Browser (z. B. Fully Kiosk, Einstellungen in ../fully-single-app-settings.json) mit HA-Dashboard-URL einrichten. Später ggf. dauerhaft auf den eMMC übertragen.

---

## Verlauf 2026-11-12 (abends)

Dieser Abschnitt wird fortlaufend ergänzt. Ältere Angaben weiter oben bleiben stehen. Wo sie sich als falsch herausgestellt haben, steht das hier.

### Download-Modus über DIP-Schalter
- Ohne 12 V meldet sich am Micro-USB nichts, das Board wird über USB nicht versorgt.
- DIP auf Off, On, Off, Off und 12 V an (ca. 18:26): Der PC zeigt `15a2:0061 Freescale Semiconductor, Inc. i.MX 6Solo/6DualLite SystemOnChip in RecoveryMode` („SE Blank RIGEL“). Der USB-Download-Modus funktioniert also. Der Bildschirm bleibt dabei schwarz.

### Platine (Fotos)
- Aufdruck „201502 issue“: eigene Condeco-Platine, kein Boundary-Board.
- CPU MCIMX6U5DVM10AC = i.MX6 **DualLite** (nicht „Dual“ wie in der Eptura-Doku).
- RAM 4× Micron D9PTK. U-Boot meldet 1 GiB. Die Annahme „2 GB“ aus dem Gespräch war falsch.
- eMMC SanDisk SDINBDG4-8G, PMIC MMPF0100 (PFUZE100), USB-Hub SMSC USB2513.

### Serielle Konsole gefunden
- Weißer 4-poliger SMD-Stecker direkt neben der CPU, Raster ca. 1,0 bis 1,25 mm (Dupont passt nicht). An die Lötfahnen sind dünne Drähte angelötet.
- Pin-Zählung von links, so wie im Mikroskopbild (Stecker zwischen Lochfeld und DIP-Schalter):

| Pin | Funktion | Befund |
|---|---|---|
| 1 | GND | Durchgang zum Minus des Hohlsteckers |
| 2 | RX oder VCC | ruhig 3,3 V, beim Start keine Daten |
| 3 | **TX des Tablets** | Daten beim Start, 0/3,3 V, 115200 Baud (kürzester Impuls 8,66 µs) |
| 4 | offen | noch nicht gemessen |

- GND-Bezug: Nur der Minus des Hohlsteckers hat Durchgang zu Pin 1. Das Blech von USB-A-Buchse und LAN-Buchse hat keinen Durchgang zu GND.
- Werkzeuge:
  - Adapter: FT232RL-Board, Jumper auf 3,3 V (stand vorher auf 5 V).
  - Oszilloskop: Rigol DHO802 unter <scope-ip>, SCPI über Port 5555. Tastköpfe auf 10x.
  - Mikroskop: YIZHAN 48MP, am PC als UVC-Kamera `0ac8:3420`. Das Bild kommt nur dann über USB, wenn beim Einschalten kein HDMI-Kabel steckt.

### Startprotokoll über die Konsole (ca. 19:59, nur Adapter-RXD an Pin 3)
- **U-Boot 2017.03-00007-g04277f4 (30.03.2021), von NXP, kein Boundary-U-Boot.**
  - `Model: Freescale i.MX6 DualLite SABRE Smart Device Board`, `Board: MX6-SabreSD`, `DRAM: 1 GiB`
  - `*** Warning - bad CRC, using default environment`: Es ist keine gespeicherte Umgebung vorhanden.
  - `No panel detected: default to Hannstar-XGA`, `Display: Hannstar-XGA (1280x800)`
  - `flash target is MMC:2`, `Fastboot: Normal`
  - `Hit any key to stop autoboot: 5`: Der Start lässt sich 5 Sekunden lang unterbrechen.
  - Startbefehl `boota mmc2`
- Kernel-Kommandozeile (Auszug): `console=ttymxc0,115200 … androidboot.console=ttymxc0 … androidboot.hardware=freescale … androidboot.selinux=disabled … buildvariant=user … androidboot.soc_type=imx6dl androidboot.storage_type=emmc`
- Kernel: `Linux version 4.9.17-06502-gf805443 (Condecodev@connectv2-android-bl3) … Mon Jul 21 16:37:18 UTC 2025`
- eMMC unter Linux: `mmcblk3: mmc3:0001 DG4008 7.28 GiB`, 11 Partitionen
- Touch: FocalTech `fts_ts` an I2C-1, Adresse 0x38. Display über LDB (LVDS).
- WLAN-Treiber für USB-Sticks geladen: rtl8188eu, rtl88x2bu
- Android startet bis `sys.boot_completed=1`. Auf der Konsole läuft **keine Shell** (User-Build), und ADB ist nicht aktiv.

### Folgerungen
- Die Annahme „Boundary Devices / Nitrogen6x“ weiter oben stimmt nicht. Das Gerät basiert auf dem NXP-Referenzdesign i.MX6DL SabreSD.
- Die Boundary-Images (`o800-*.zip`) und das daraus gebaute Startmedium `sd-karte/o800-nitrogen6x-sdcard.img` passen damit nicht. Der Plan mit dem USB-Stick ist hinfällig.
- Neuer Ansatz ohne Neu-Flashen:
  1. U-Boot-Prompt öffnen und nur lesend prüfen: `version`, `help`, `printenv`, `mmc list`, `mmc part`.
  2. Falls `ums` vorhanden ist: den eMMC als USB-Laufwerk freigeben und vollständig sichern.
  3. Aus der Sicherung eine Kopie von `boot.img` mit aktiviertem ADB bauen und nur in den RAM laden (`fastboot boot`). Auf den eMMC wird dabei nichts geschrieben.
  4. Per ADB den Kiosk-Browser installieren und als Startbildschirm festlegen.

### Nächster Schritt
- Adapter-TXD über einen 1-kΩ-Widerstand an Pin 2 (falls kein U-Boot-Prompt kommt: an Pin 4). Den Autoboot mit einem Tastendruck unterbrechen. Kein `saveenv`, nichts auf eMMC schreiben.

### Ablage
- Konsolenmitschnitt des Starts von 19:59 (U-Boot bis `sys.boot_completed=1`): `logs/konsole-2026-11-12-1959-start.log`

### U-Boot-Prompt erreicht (20:12 bis 20:16)
- Werkzeug am PC: ein Hintergrundprozess liest die Konsole mit und schickt genau ein Leerzeichen, sobald „Hit any key to stop autoboot“ erscheint.
- Adapter-TXD über 1 kΩ an Pin 2 (20:12): Das Leerzeichen ging bei „5“ raus, U-Boot hat weitergezählt. **Pin 2 ist nicht RX**, sehr wahrscheinlich VCC.
- Adapter-TXD über 1 kΩ an Pin 4 (20:14): U-Boot hält an, Prompt `=>`. **Pin 4 ist RX des Tablets.**
- Damit ist die Belegung vollständig:

| Pin | Funktion |
|---|---|
| 1 | GND |
| 2 | VCC 3,3 V (nicht anschließen) |
| 3 | TX des Tablets → Adapter-RXD |
| 4 | RX des Tablets ← Adapter-TXD über 1 kΩ |

- Nur lesende Befehle ausgeführt: `version`, `help`, `printenv`, `mmc list`, `mmc dev 2`, `mmc info`, `mmc part`. Kein `saveenv`, nichts geschrieben.
- Vorhandene Befehle (Auszug): **`ums`**, **`fastboot`**, `boota`, `usb`, `usbboot`, `ext4ls`, `ext4load`, `fatload`, `read`/`write`, `sf`, `bmode`, `setenv`, `saveenv`
- Umgebung (Standardwerte, nichts gespeichert): `bootcmd=boota mmc2`, `bootdelay=5`, `board_name=SABRESD`, `board_rev=MX6DL`, `fastboot_dev=mmc2`, `loadaddr=0x12000000`, `soc_type=imx6dl`
- eMMC (`mmc2`): Name DG400, MMC 5.1, 7,3 GiB Nutzbereich, zusätzlich Boot-Bereiche 4 MiB und RPMB 4 MiB
- Partitionen (GPT, Sektoren à 512 Byte):

| Nr. | Name | Start | Ende | Größe |
|---|---|---|---|---|
| 1 | boot | 0x00004000 | 0x00013fff | 32 MiB |
| 2 | recovery | 0x00014000 | 0x00023fff | 32 MiB |
| 3 | system | 0x00024000 | 0x00323fff | 1,5 GiB |
| 4 | cache | 0x00324000 | 0x00423fff | 512 MiB |
| 5 | misc | 0x00424000 | 0x00425fff | 4 MiB |
| 6 | datafooter | 0x00426000 | 0x00426fff | 2 MiB |
| 7 | metadata | 0x00427000 | 0x00427fff | 2 MiB |
| 8 | presistdata | 0x00428000 | 0x004287ff | 1 MiB |
| 9 | vendor | 0x00429000 | 0x00460fff | 112 MiB |
| 10 | userdata | 0x00461000 | 0x00dfdfff | 4,8 GiB |
| 11 | fbmisc | 0x00dfe000 | 0x00dfe7ff | 1 MiB |

- Protokoll: `logs/konsole-2026-11-12-2012-uboot.log`
- Das Tablet steht nach dieser Abfrage am U-Boot-Prompt. Mit `boot` oder einem Neustart startet es normal.

### eMMC-Sicherung über `ums` (20:19 bis 21:08)
- Ablauf: Am U-Boot-Prompt `ums 0 mmc 2` (Nutzbereich), danach `ums 0 mmc 2.1` (boot0) und `ums 0 mmc 2.2` (boot1). Am PC jeweils zuerst `blockdev --setro` auf Laufwerk und Partitionen, dann mit `dd` gelesen. Laufwerk über den eindeutigen Pfad `/dev/disk/by-id/usb-Linux_UMS_disk_0_SERIAL-TABLET-1-0:0` angesprochen (Seriennummer = `androidboot.serialno`).
- Am PC wurde nichts automatisch eingebunden (KDE). Das Micro-USB-Kabel überträgt Daten.
- Übertragungsrate im Bootloader nur ca. 3,7 MB/s, der Nutzbereich brauchte 35 Minuten.
- Danach `mmc dev 2 0` und `boot`: Das Tablet startet wieder normal.
- Hinweis: Eine leere Zeile am U-Boot-Prompt wiederholt den letzten Befehl. Einmal versehentlich passiert (`mmc part` noch einmal, harmlos).

Dateien in `emmc-sicherung/`:

| Datei | Inhalt | Größe | SHA-256 |
|---|---|---|---|
| `emmc-user-2026-11-12.img` | Nutzbereich mit GPT und allen 11 Partitionen | 7.820.083.200 Bytes | `43be79f27d732cd81b088668c0db7b219a6b06249312c391d6d61c956c48919e` |
| `emmc-boot0-2026-11-12.img` | Boot-Bereich 0 mit U-Boot | 4.194.304 Bytes | `20cb836eb28eb7a212c7d283f0058fafaf3bbd3b857bbf8eae221e9585a16140` |
| `emmc-boot1-2026-11-12.img` | Boot-Bereich 1, komplett leer (nur Nullbytes) | 4.194.304 Bytes | `bb9f8df61474d25e71fa00722318cd387396ca1736605e1248821cc0de3d3af8` |

Prüfung des Nutzbereichs:
- Größe entspricht genau `0xe90e80` Sektoren.
- GPT mit denselben Start- und Endsektoren wie in U-Boot.
- `boot` und `recovery` beginnen mit `ANDROID!`.
- system, cache, vendor, userdata: ext4, Zustand clean.
- Vor der ersten Partition liegt kein Bootloader.

Prüfung von boot0: i.MX-Startkopf `D1 00 20 40` bei Offset 0x400, enthält `U-Boot 2017.03-00007-g04277f4 (Mar 30 2021 - 11:45:54 +0000)`. U-Boot liegt also im Boot-Bereich 0 des eMMC.

Prüfsummen zusätzlich in `emmc-sicherung/emmc-user-2026-11-12.img.sha256` und `emmc-sicherung/boot-bereiche.sha256`. Das Konsolenprotokoll `logs/konsole-2026-11-12-2012-uboot.log` ist bis zum Neustart nach der Sicherung fortgeschrieben.

### ADB-Startabbild vorbereitet (21:08 bis 21:12, nur Dateien am PC)
- Ordner `boot-adb/`:
  - `boot-orig-partition.img`: Partition `boot` (32 MiB) aus der eMMC-Sicherung
  - `orig/`: entpackt (Kopf `header.json`, `kernel`, `ramdisk`, `second`)
  - `adb/`: dieselben Teile mit geänderter Ramdisk
  - `boot-adb.img`: neues Startabbild, SHA-256 `d4b644334d6574a278802874afee411cba7878ea0aef68aad3198ec67bd9ba69`
  - `default.prop.orig` / `default.prop.adb`: alte und neue Eigenschaften
  - `tools/bootimg.py`: Startabbild entpacken und packen (Kopf Version 0)
  - `tools/cpio_replace.py`: eine Datei in der Ramdisk ersetzen, alles andere bleibt unverändert
- Aufbau des Original-Startabbilds:
  - Kopf Version 0, Seitengröße 2048, `os_version` = Android 8.0.0, Patchstand 2022-08
  - kernel: zImage, 9.956.880 Bytes
  - ramdisk: gzip-cpio, 2.032.091 Bytes
  - second: Device Tree, 48.021 Bytes
  - Kommandozeile wie im Startprotokoll
- Build-Kennung aus `default.prop`: `Android/roomscreen_v2/roomscreen_v2:8.0.0/8.4.6/Condec07211623:user/dev-keys`
- Prüfungen der Werkzeuge:
  - Original entpacken und wieder packen ergibt ein bitgleiches Abbild.
  - Ramdisk ohne Änderung neu aufbauen ergibt eine bitgleiche Ramdisk.
  - Im neuen Abbild sind kernel und Device Tree identisch, in der Ramdisk unterscheidet sich nur `default.prop`.
- Änderungen in `default.prop`:

| Eigenschaft | alt | neu |
|---|---|---|
| `ro.secure` | 1 | 0 |
| `ro.adb.secure` | 1 | 0 |
| `ro.debuggable` | 0 | 1 |
| `persist.sys.usb.config` | none | adb |

- Erwartete Wirkung: ADB über Micro-USB ohne Freigabe am Bildschirm, `adbd` läuft als root. `init.rc` startet bei `ro.debuggable=1` zusätzlich die Shell auf der seriellen Konsole (Benutzer shell).
- Befund aus der userdata-Sicherung (mit `debugfs` gelesen, nicht eingebunden):
  - In `/data/property/` liegt kein `persist.sys.usb.config`. Es gilt also der Wert aus `default.prop`.
  - `adb_enabled` steht in `settings_global.xml` auf 0.
  - `persist.sys.timezone` = Europe/Brussels
- Geplanter Start: Am U-Boot-Prompt `fastboot 0`, am PC `fastboot boot boot-adb.img`. Das Abbild wird nur in den RAM geladen, die Partition `boot` auf dem eMMC bleibt unverändert.

### ADB-Zugang erreicht und Gerät ausgelesen (21:12 bis 21:30)
- `fastboot boot boot-adb.img` startet das geänderte Abbild aus dem RAM, die `boot`-Partition auf dem eMMC bleibt unverändert.
- Erster Versuch: ADB meldete sich als `unauthorized`. Grund: Dieses adbd verlangt trotz `ro.adb.secure=0` einen Schlüssel. Zusätzlich war der eingefügte `/adb_keys`-Eintrag zunächst mit falschem Dateimodus (ohne Regular-File-Bit), deshalb vom Kernel verworfen.
- Lösung: `/adb_keys` mit dem öffentlichen Schlüssel des PCs (`~/.android/adbkey.pub`) und Modus 100644 in die Ramdisk eingefügt (`tools/cpio_add.py`). Danach ist ADB ohne Bildschirm-Freigabe autorisiert.
- Neustart in den Bootloader geht bequem über die serielle Shell mit `reboot bootloader`: U-Boot erkennt den Grund („Fastboot: Got bootloader commands!“) und geht direkt in fastboot, ohne manuelles Stromziehen und ohne Autoboot-Abfangen.
- Serielle Konsole: Mit `ro.debuggable=1` läuft auf ttymxc0 eine Shell (Benutzer `shell`). Darüber lassen sich Befehle absetzen, auch ohne ADB.
- `boot-adb.img` (mit `/adb_keys`): SHA-256 `20609d48214ac833e14b34613770aa504ce07c8f7f209bd865addfcd65675aba`.

Auslesung über ADB (alles nur lesend):
- Gerät: product `roomscreen_v2`, model `SABRESD_MX6DQ`, Android 8.0.0 (SDK 26)
- ADB-Benutzer: `shell` (uid 2000), in Gruppe `adb`. Kein root über ADB (`ro.secure=0` betrifft adbd, die Shell bleibt `shell`).
- **Startbildschirm (Home/Launcher) ist die Condeco-App** `Condeco.Connectv2` (Activity `WaitingForCalendarSettingsView` = „Warten auf Kalendereinstellungen“).
- Installierte relevante Pakete: `Condeco.Connectv2`, `com.condecosoftware.connectv2install`, `com.android.webview`. **Kein Browser, kein Chrome.**
- **Kein Device Owner und kein Profile Owner**, keine aktiven Device-Admins. Der Startbildschirm lässt sich also frei ändern, kein Kiosk-Lock.
- WLAN ist eingeschaltet (`wifi_on=1`), aktuell keine aktive Netzverbindung erkannt.
- Wichtig: Per ADB installierte Apps landen in `/data` und bleiben auch nach einem normalen Start (Original-Ramdisk ohne ADB) erhalten, weil `/data` die echte eMMC-Partition ist.

### Offene Entscheidung: Weg zum HA-Dashboard
Zugang ist vollständig vorhanden. Nächster Schritt wäre, einen Kiosk-Browser zu installieren und als Startbildschirm zu setzen. Zu klären: welcher Browser (z. B. Fully Kiosk) und welche Dashboard-URL. Noch nichts installiert oder umgestellt.

### Fully Kiosk installiert und konfiguriert (21:30 bis 21:40)
- Entscheidung des Nutzers: Kiosk-Browser **Fully Kiosk**, Dashboard-URL **https://ha.example.lan**.
- APK offiziell von fully-kiosk.com geladen: `Fully-Kiosk-Browser-v1.61.4.apk`, 7.395.749 Bytes, SHA-256 `42df2da1ef35074611159e1b07c7d16a442ba72079b652d1dd7d5168aa43dec7`. Unterstützt Android 6–17.
- Per `adb install` installiert als `de.ozerov.fully` 1.61.4.
- Einrichtung per ADB (screencap + input, Display und Touch funktionieren, 1280x800):
  - Start-URL auf `https://ha.example.lan` gesetzt
  - Fullscreen Mode an, Kiosk Mode vorerst aus (damit Einrichtung bedienbar bleibt)
  - „Start using Fully" bestätigt
- Fully startet im Vollbild, zeigt aber **„Waiting for Network Connection…"**.
- Netzwerkbefund über ADB: keine IP auf irgendeiner Schnittstelle, kein Ethernet-Link an eth0, WLAN ist zwar eingeschaltet, aber nicht verbunden. Gespeicherte WLANs kann der shell-Benutzer nicht auslesen (braucht root).
- Fully ist noch nicht als Startbildschirm gesetzt und „Launch on Boot" ist noch nicht aktiviert.

### Offen
- Das Gerät muss ins Netz, damit `ha.example.lan` (intern) erreichbar ist: entweder LAN-Kabel an die RJ45-Buchse oder WLAN einrichten.
- Achtung: Früher löste eine Netzverbindung (PoE) sofort ein Condeco-Update aus. Vor dem Verbinden mit einem Netz mit Internet überlegen, ob die Condeco-App (`Condeco.Connectv2`, Installer `com.condecosoftware.connectv2install`) deaktiviert werden soll (`pm disable-user`). Das verhindert das Update und nimmt Condeco zugleich die Rolle als Startbildschirm.
- Danach: Fully als Startbildschirm setzen und „Launch on Boot" aktivieren, dann normalen Start testen.

### Launcher Lawnchair + Condeco deaktiviert (21:40 bis 22:05)
- Nutzerwunsch: ein richtiger, bedienbarer Launcher (nicht Fully als Kiosk-Home), und Condeco/Update komplett abschalten.
- Lawnchair 1.2 (klassisch, Launcher3-basiert, leicht) gewählt. Moderne Lawnchair 12–15 brauchen vermutlich Android 10+.
  - APK offiziell von GitHub `LawnchairLauncher/lawnchair`, Tag `1.2.0.1884`: `Lawnchair-1.2.0.1884.apk`, 4.252.894 Bytes, SHA-256 `47525c98210fe738414ec2d77d170a51f0ced55ed624499ae2ab9cf804d4865d`. Keine nativen Bibliotheken (reines Dex, ABI-unabhängig).
  - Installiert als `ch.deletescape.lawnchair`, per `cmd package set-home-activity ch.deletescape.lawnchair/.Launcher` als Startbildschirm gesetzt. Läuft und ist bedienbar (App-Liste mit Suche).
- Update-Auslöser per `pm disable-user --user 0` deaktiviert (persistent in /data, reversibel):
  - `Condeco.Connectv2` (die Condeco-App, war vorher Home)
  - `com.condecosoftware.connectv2install` (ConnectV2 Installer-/Updater-Dienst)
  - `com.fsl.android.ota` (Freescale System-OTA)
- Kein Google Play/GMS auf dem Gerät (nur 45 Pakete), also keine weitere Auto-Update-Quelle.
- Verbliebene startbare Apps: Lawnchair, Einstellungen, Fully Kiosk, `com.example.stuartmorton.testapplication` („RoomScreen Test App", harmlose Test-App, kann bei Bedarf auch deaktiviert werden).
- Wichtig: Diese Änderungen (Home = Lawnchair, Condeco/OTA disabled) liegen in `/data` und bleiben auch nach einem normalen Start (Original-boot.img) erhalten. Der ADB-Zugang dagegen besteht nur im RAM-gebooteten `boot-adb.img`; nach normalem Start ist ADB wieder aus.

### Problem: Anzeige hochkant
- Das LVDS-Panel meldet Hochkant (800x1280) als Grundausrichtung. Fully und Condeco laufen im Querformat, weil sie es aktiv anfordern. Lawnchair folgt der Grundausrichtung und bleibt hochkant.
- `settings put system user_rotation 1` und Lawnchairs „Screen rotation"-Schalter ändern nichts, weil kein nutzbarer Lagesensor vorhanden ist.
- Sauberer, dauerhafter Querformat-Fix nur über eine System-Eigenschaft `ro.sf.hwrotation` (90 oder 270) im Boot-Image der Ramdisk. Das betrifft die gesamte Anzeige ab dem Start.

### Offene Entscheidungen
1. Orientierung: dauerhaftes Querformat über `ro.sf.hwrotation` im Boot-Image, oder vorerst so lassen.
2. Dauerhafter Betrieb: Original-boot.img behalten (ADB nur bei Bedarf über `fastboot boot`, Setup bleibt über /data erhalten) oder ein angepasstes boot.img fest auf die boot-Partition schreiben (dauerhaft ADB und ggf. Querformat, schreibt eMMC, Sicherung vorhanden).
3. Netzwerk: Jetzt gefahrlos möglich (Update-Quellen deaktiviert) — LAN-Kabel oder WLAN einrichten, um `ha.example.lan` in Fully zu laden.

### Querformat gelöst, LAN verbunden, WebView zu alt (22:05 bis 22:30)
- Querformat: In Lawnchair unter Behavior „Screen rotation" aktiviert, dazu `settings put system accelerometer_rotation 0` und `user_rotation 0` (0 = Querformat 1280x800 bei diesem Panel). Lawnchair läuft jetzt im Querformat. Werte liegen in /data, bleiben beim normalen Start erhalten.
- LAN: Kabel angeschlossen, eth0 hat per DHCP <tablet-ip>/24, Gateway <gateway-ip> erreichbar. DNS löst `ha.example.lan` → <proxy-ip> (anderes Subnetz, Routing über Gateway vorhanden).
- Dashboard in Fully geladen: Home Assistant antwortet, zeigt aber **„This browser is too old to run Home Assistant."**
  - System-WebView ist **Chromium 58.0.3029.125 (2017)**. HA braucht eine moderne Engine (ca. Chromium 90+).
  - Einziger erlaubter WebView-Provider ist `com.android.webview` (Whitelist im Build). Ein moderneres WebView als Provider einzuhängen ist damit praktisch blockiert, ohne /system zu ändern.
  - CPU-ABI: nur `armeabi-v7a,armeabi` (32-bit). Jede App muss armeabi-v7a mitbringen.
- Navigationsleiste fehlt: `qemu.hw.mainkeys` ist leer, der Build blendet die Leiste per Ressource aus. Fix: `qemu.hw.mainkeys=0` ins Boot-Image (ohnehin geplant), dann erscheint die Software-Navigationsleiste. Statusleiste ließ sich nicht herunterziehen (vermutlich derselbe Kiosk-Build-Hintergrund; mit Navigationsleiste erneut prüfen).

### Knackpunkt: moderne Browser-Engine nötig
Fully nutzt das alte System-WebView und fällt damit für HA aus. Optionen:
1. Moderner Standalone-Browser mit eigener Engine (armeabi-v7a, Android 8): z. B. Cromite (Chromium-Fork) oder Firefox (Gecko). Rendert HA. Kiosk/Autostart danach separat lösen (ein reiner Browser hat kein „Launch on Boot" wie Fully).
2. System-WebView aktualisieren: durch die Provider-Whitelist (nur com.android.webview) praktisch blockiert, nicht empfohlen.

### Analyse: Custom ROM möglich? (2026-11-12)
Fakten: SoC i.MX6 DualLite, 1 GB RAM, 8 GB eMMC, LVDS Hannstar 1280x800, Touch FocalTech (fts_ts), FEC-Ethernet, Realtek-USB-WLAN im Kernel. Bootloader U-Boot 2017.03, **offen**: er bootet unsignierte Images (unser boot-adb.img lief), `secure: no`, fastboot/ums/mmc/usb vorhanden. Vollständige eMMC-Sicherung liegt vor.
- Der offene Bootloader ist die Grundvoraussetzung und ist erfüllt: eigene Images lassen sich booten und flashen.
- Neues Android (12/13/LineageOS): für i.MX6 praktisch nicht verfügbar. NXPs Android-Support endete bei Android 9 (Pie). i.MX6 ist zu alt/schwach. Es gibt kein fertiges modernes ROM für dieses Condeco-Board.
- Gerätespezifisch sind Panel (LVDS-Timings), Touch (FocalTech) und Board-IO. Ein fremdes Image (z. B. Boundary) bringt den falschen Device Tree mit → Display/Touch gingen nicht. Jedes ROM braucht einen an dieses Board angepassten Kernel/Device Tree. Die Condeco-Firmware hat genau diesen.
- Realistische Wege, falls man weg von Android 8 will:
  1. NXP/Boundary Android 9 mit angepasstem Device Tree (Panel/Touch dieses Boards). Mittlerer Aufwand, immer noch altes System.
  2. Schlankes Mainline-Linux (Buildroot/Yocto, Debian) mit i.MX6-Support und modernem Chromium (Wayland/X). Mainline unterstützt i.MX6 DualLite, LVDS und `edt-ft5x06`-Touch, aber Panel-Timings und Touch müssen im Device Tree konfiguriert werden. Höherer Aufwand, dafür moderne Engine.
- Fazit: technisch möglich (offener Bootloader, bekannter SoC, Backup vorhanden), aber kein fertiges ROM; es wäre ein BSP-/Device-Tree-Projekt. Für das Ziel „HA-Dashboard" ist der Verbleib auf Android 8 mit modernem Browser deutlich weniger Aufwand. Custom-Linux-Kiosk ist ein mögliches späteres Projekt.

### Analyse: Serielle Verbindung zwingend? Lötfrei für weitere Geräte? (2026-11-12)
- Seriell war nur für die Erst-Erkundung nötig (U-Boot sehen, Autoboot unterbrechen, bestätigen dass er offen ist). Für das Nachziehen auf weitere Geräte ist seriell **nicht zwingend**.
- Lötfreier Einstieg existiert: Der DIP-Schalter (schon genutzt) versetzt den i.MX6 in den USB-Download-Modus (Gerät meldet sich als 15a2:0061), ganz ohne Löten. Darüber lässt sich mit NXP `uuu` bzw. `imx_usb_loader` ein U-Boot in den RAM laden (wir haben den passenden U-Boot aus `emmc-boot0`), der dann fastboot/ums über Micro-USB bereitstellt.
- Danach ohne Serial replizierbar: fastboot flash des vorbereiteten boot-Images → ADB → Skript (APKs installieren, Condeco deaktivieren, Launcher/Rotation setzen). Für ein bereits laufendes Gerät geht der Weg in den Bootloader auch per `reboot bootloader` aus Android (kein Serial).
- Noch nicht getestet und vor dem Ausrollen zu verifizieren: dass `uuu`/`imx_usb_loader` auf diesem Board tatsächlich ein U-Boot lädt (Format SPL + u-boot bzw. flash.bin). Das Enumerieren im Download-Modus ist bestätigt, das Laden selbst noch nicht.
- Fazit: Für die weiteren Geräte ist weder Serial noch Löten nötig. Arbeitsablauf: DIP-Download-Modus → uuu lädt U-Boot → fastboot flash boot-adb.img → adb-Skript. Einmalig den uuu-Ladeschritt verifizieren.

### Browser-Engine gelöst: Cromite 138 rendert Home Assistant (22:40 bis 23:00)
- Cromite neueste (v153, Chromium 153) verlangt Android 10 (minSdk 29) → Installation auf Android 8 scheitert (`INSTALL_FAILED_OLDER_SDK #29`).
- Chromium 138 war die letzte Version mit Android-8-Unterstützung (ab 139 ist Android 10 Pflicht).
- **Cromite v138.0.7204.97 (Chromium 138, armeabi-v7a)** installiert: `arm_ChromePublic.apk`, 137.951.206 Bytes, Paket `org.cromite.cromite`. Quelle GitHub `uazo/cromite`.
  - Erststart: „Automatic checks for Cromite app updates" bewusst AUS gelassen (kein Auto-Update).
- `https://ha.example.lan` in Cromite geöffnet: **Home Assistant lädt vollständig**, keine „too old"-Meldung mehr, zeigt die Anmeldeseite („Welcome home!", Benutzer/Passwort, „Keep me logged in" aktiv).
- Die alte inkompatible `cromite-arm.apk` (v153) wurde wieder entfernt.

### Offen / nächste Schritte
- HA-Login: muss der Nutzer selbst am Gerät eingeben (Zugangsdaten). „Keep me logged in" ist an → Sitzung bleibt in Cromite (/data) erhalten.
- Fully Kiosk ist für die Anzeige überflüssig geworden (nutzt nur das alte WebView). Kann deinstalliert werden, oder bleibt ungenutzt.
- Kiosk/Autostart: Cromite ist ein Browser ohne Kiosk-Modus. Optionen: HA als PWA „Zum Startbildschirm hinzufügen" (Vollbild ohne Browserleiste) + Autostart beim Booten, oder eine kleine Autostart-Lösung. Noch zu klären.
- Boot-Flash (geplant): `qemu.hw.mainkeys=0` für die Navigationsleiste, optional dauerhaftes ADB. Rotation ist bereits über /data gelöst.

### Dauerhaftes Boot-Image geflasht und verifiziert (12.11., spät)
- Fully deinstalliert (für die Anzeige überflüssig). Verbliebene Nicht-System-Apps: Cromite, Lawnchair.
- Angepasstes Boot-Image `boot-adb/boot-perm.img` gebaut und per `fastboot flash boot` dauerhaft auf die boot-Partition geschrieben (eMMC). Vollständige Sicherung liegt vor.
- Inhalt des Images (gegenüber Original-boot):
  - `default.prop`: `ro.secure=0`, `ro.adb.secure=0`, `ro.debuggable=1`, `persist.sys.usb.config=adb` (dauerhaftes ADB), `qemu.hw.mainkeys=0`.
  - `/adb_keys`: öffentlicher ADB-Schlüssel des PCs (adbd verlangt trotz ro.adb.secure=0 einen Schlüssel).
  - `init.freescale.rc`: Autostart-Dienst in die bestehende `on property:sys.boot_completed=1`-Aktion eingefügt.
- **Wichtige Erkenntnisse beim Autostart (Android-8-init):**
  - Jeder init-Dienst braucht ein `seclabel`, sonst wird er nicht registriert („service X does not have a SELinux domain defined"). Gelöst mit `seclabel u:r:shell:s0`.
  - SELinux ist auf diesem Build **enforcing**, obwohl die Kernel-Kommandozeile `androidboot.selinux=disabled` sagt. Die shell-Domain darf Rootfs-Dateien nicht lesen → ein Skript in der Ramdisk-Wurzel schlägt fehl (`avc denied`, Exit 127).
  - Lösung: Kein Rootfs-Skript, sondern Befehl inline per `sh -c` (sh liegt in /system, für shell lesbar). Autostart-Dienst:
    `service ha_autostart /system/bin/sh -c "sleep 20; am start -a android.intent.action.VIEW -d https://ha.example.lan -n org.cromite.cromite/com.google.android.apps.chrome.Main"` mit `user shell`, `group shell log`, `seclabel u:r:shell:s0`, `oneshot`, `disabled`, gestartet in der boot_completed-Aktion.
- Verifizierter normaler Start vom eMMC:
  - ADB meldet sich automatisch (dauerhaftes ADB) ✓
  - `init.svc.ha_autostart=running`, Autostart öffnet Cromite mit dem Dashboard ✓
  - Vordergrund = `org.cromite.cromite` mit HA ✓
  - Auflösung 1280x800 (Querformat) ✓
  - Condeco deaktiviert ✓

### Offen: Navigationsleiste
- `qemu.hw.mainkeys=0` zeigt KEINE System-Navigationsleiste — dieser Build ignoriert die Eigenschaft (config_showNavigationBar im Framework fest auf false).
- Sauberer Fix: ein RRO-Overlay (APK), das `config_showNavigationBar=true` für das Paket `android` überschreibt, per `cmd overlay enable` aktivieren. Das braucht `aapt2`/Android-SDK zum Bauen (hier nicht vorhanden) und kann später ohne erneutes Flashen per ADB installiert werden.
- Alternativen: eine On-Screen-Navigations-App (Overlay/Accessibility, Rechte per ADB) oder vorerst Lawnchair-Gesten (Home + App-Liste über das Dock).
- Die Statusleiste existiert (lässt sich per `cmd statusbar expand-notifications` ausklappen); das Wisch-Verhalten hängt mit der fehlenden Navigationsleiste/dem Kiosk-Build zusammen.

### Optionaler Feinschliff (nach HA-Login)
- HA als PWA „Zum Startbildschirm hinzufügen" → Vollbild ohne Browserleiste; Autostart dann auf die PWA statt auf Cromite mit Adressleiste umstellen.

### Provisionierungs-Skript für weitere Geräte (12.11., spät)
- Ordner `provision/` mit interaktivem Skript `provision.sh` (menügesteuert) und README.
- Kopierte, dauerhafte Artefakte (vorher nur im Scratchpad): `provision/apks/lawnchair.apk`, `provision/apks/cromite.apk`, `provision/images/boot-adb.img`, `provision/images/uboot.imx` (= emmc-boot0), `provision/images/adbkey.pub`.
- Stufen: A) ADB verschaffen (USB-Download via imx_usb/uuu → fastboot → RAM-Boot von boot-adb.img; oder vorhandenes fastboot/ADB), B) Update-Quellen deaktivieren (pm disable-user), C) Launcher + Browser installieren + Querformat, D) Autostart-Image mit frei wählbarer URL bauen (reuse boot-adb/tools) und RAM-testen oder flashen. Plus Verifikation.
- Die Image-Bau-Funktion wurde offline getestet (eigene URL korrekt im init.freescale.rc, Props und adb_keys vorhanden). Das Skript ist über `PROVISION_NO_MAIN=1` sourcebar für Funktionstests.
- **Noch zu testen (am 2. Gerät): der USB-only-Einstieg.** Offen ist, ob das über USB geladene U-Boot einen fastboot-Kanal über USB anbietet oder direkt Android bootet. Nötige Pakete dafür: `imx-usb-loader` oder `uuu` (AUR), derzeit nicht installiert.

### USB-only-Test mit imx_usb (12.11., spät)
- Werkzeuge installiert: `imx-usb-loader-git` (Befehl `imx_usb`) und `uuu`. udev-Regel `provision/99-imx-condeco.rules` (15a2 + 18d1, Gruppe uucp) nach /etc/udev/rules.d/ → Zugriff ohne sudo.
- Download-Modus **per Software** ausgelöst: am U-Boot-Prompt `bmode usb` → Gerät rebootet in SDP (lsusb `15a2:0061`). Funktioniert (kein DIP nötig, solange man ans U-Boot kommt). Bei fabrikfrischen Geräten bleibt der DIP der Einstieg, weil dort kein Zugang besteht.
- `imx_usb provision/images/uboot.imx` geladen: DCD/DDR-Init ok, Binary nach RAM (0x177ff000), Sprung zu 0x177ff400, rc=0. **imx_usb funktioniert einwandfrei.**
- ABER: Das geladene **Stock-U-Boot führt seinen `bootcmd=boota mmc2` aus und bootet Android** (per Serial bestätigt: boot_completed, Autostart lief). Es geht NICHT in fastboot.
- Folge: Auf einem frischen Gerät (stock Condeco im eMMC) käme so nur Condeco hoch, kein ADB. **USB-only zum Flashen braucht ein U-Boot, das in fastboot geht.**
- Versuch, den Default-`bootcmd` im Image von `boota mmc2` auf `fastboot 0` zu patchen (gleich lang): Der String steht NICHT als Klartext im Image (Default-Env wird nicht contiguous gespeichert / anders aufgebaut). In-place-Patch damit nicht trivial.

### Bewertung / Wege für die Flotte
- **Serial** ist der bewährte, sofort funktionierende Einstieg (U-Boot unterbrechen → fastboot/ums). Nachteil: Drähte an den kleinen Stecker.
- **USB-only (DIP → imx_usb → fastboot)** wäre am bequemsten, braucht aber ein **fastboot-fähiges U-Boot** (z. B. eigenes U-Boot für i.MX6DL bauen und die vorhandene DCD/DDR-Init aus dem Stock-Image wiederverwenden; oder ein NXP/Boundary-U-Boot mit passender DDR). Das ist ein eigenes kleines Projekt.
- `uuu` hat dasselbe Problem: auch seine Flash-Skripte setzen ein U-Boot voraus, das nach SDP in fastboot/FBK geht.
- Zwischenweg: Ist ein Gerät einmal erreichbar (U-Boot per Serial ODER bereits ADB), geht `reboot bootloader`/`bmode` ohne DIP.

### fastboot-U-Boot dokumentiert (12.11., spät)
- Eigene Doku: `fastboot-uboot.md`.
- Kernbefund: `bootcmd` wird zur Laufzeit aus dem Formatstring `boota mmc%d` gebaut (Datei-Offset 0x6bbd1 in `uboot.imx`). Deshalb stand `boota mmc2` nicht als Klartext im Image.
- Empfohlene Variante ohne Kompilieren: Den Formatstring auf `fastboot 0\0\0` patchen (gleiche Länge, 12 Bytes) und das gepatchte Image nur per imx_usb in den RAM laden. Noch nicht umgesetzt, Test am Folgetag.
- Alternativen: Reboot-Modus-Flag in SNVS_LPGPR (0x020CC068, zu verifizieren) per SDP setzen, oder U-Boot selbst bauen.
- Offene Frage für den Weg ohne Serial: wie man ohne Serial eine eMMC-Sicherung macht. Idee: Patch-Variante mit `ums 0 mmc 2`.

## Verlauf 2026-11-13

### Download-Modus an Gerät #1: per Software, nicht per DIP
- Der DIP-Schalter von Gerät #1 steht auf **normalem Boot**. Beim USB-only-Test am 12.11. bin ich per Software in den Download-Modus gegangen: `adb reboot bootloader` → U-Boot → über die Serial-Konsole Autoboot gestoppt → `bmode usb`.
- Heute habe ich das vergessen und dich 12V geben lassen. Das Gerät bootete normal Android (zusätzlich war das Micro-USB-Kabel am Hub ausgeschaltet). Danach DIP umgestellt, dann kam `15a2:0061`.
- Für künftige Tests an Gerät #1: wieder den ADB-Weg nehmen. Der DIP-Schalter ist nur bei fabrikneuen Geräten ohne ADB nötig.

### Test Variante A: gepatchtes U-Boot über USB (fastboot-uboot.md)
- Patch erzeugt: `provision/images/uboot-fastboot.imx`, 10 Bytes geändert (`boota mmc%d` → `fastboot 0`). SHA-256 `b286606422f0e91d9fdc2dfb37bbe4a98cbe8f30d76e836862732dab1c747fdb`. Original `uboot.imx` unverändert (`20cb836e…`).
- `imx_usb uboot-fastboot.imx`: DCD und Binary geladen, Sprung ok.
- **Ergebnis: fastboot über USB funktioniert.** Nach dem 5-s-Countdown meldet sich `18d1:0d02`, `fastboot devices` zeigt `SERIAL-TABLET-1 Android Fastboot`. Ohne Tastendruck, ohne Serial.
- Serial-Log: `logs/serial-usbonly-20261113-170113.log`.

### Problem 1: U-Boot aus USB hält die SD-Karte für das Boot-Medium
- Im Log: `MMC: no card present`, `Block device mmc 1 not supported`, `read_bootctl … failed`. Die Zeile `flash target is MMC:2` fehlt.
- `fastboot getvar all` listet **keine Partitionen**. `fastboot flash` würde in diesem Modus vermutlich nicht auf den eMMC schreiben (nicht ausprobiert).

### Problem 2: `fastboot boot boot-perm.img` startet Android nur halb
- `fastboot boot` klappt (`Booting OKAY`), der Kernel startet, adbd kommt hoch (`adb devices` zeigt das Gerät).
- Aber U-Boot hängt `androidboot.storage_type=sd gpt` an statt `emmc`. Dadurch lädt init `init.freescale.sd.rc` statt `init.freescale.emmc.rc`.
- `sd.rc` verlinkt `/dev/block/by-name` auf den SD-Controller `2198000.usdhc`, `emmc.rc` auf den eMMC-Controller `219c000.usdhc` (Kernel sieht den eMMC als `mmcblk3`, 11 Partitionen).
- Folge: `fs_mgr` findet `/dev/block/by-name/system`, `userdata`, `cache`, `vendor` nicht, nichts wird gemountet. `adb shell` scheitert mit `exec '/system/bin/sh' failed`.
- Auf den eMMC wurde nichts geschrieben. Nach Strom aus/an bootet das Gerät normal aus dem eMMC.

### Lösungsideen (noch nicht umgesetzt)
1. Im Boot-Image `init.freescale.sd.rc` durch den Inhalt von `init.freescale.emmc.rc` ersetzen. Die Geräte booten nie von SD, das ist also ohne Nebenwirkung. Danach müsste der RAM-Boot vollständig hochlaufen.
2. Flashen und Sichern dann nicht über U-Boot-fastboot, sondern über ADB (adbd läuft als root, `ro.secure=0`): `adb exec-out dd if=/dev/block/mmcblk3` für die eMMC-Sicherung, `dd` auf `/dev/block/by-name/boot` zum Flashen. Das wäre auch die Antwort auf die offene Frage „eMMC-Sicherung ohne Serial“.
3. Alternativ U-Boot weiter patchen, damit es `emmc` und `mmc2` meldet. Aufwendiger.

### Lösungsidee 1 umgesetzt: `init.freescale.sd.rc` im Boot-Image ersetzt (17:10 bis 17:20)
- Neues Image `boot-adb/boot-perm-sdfix.img` (SHA-256 `04d2dfe47ec40ded828d34191c494a0c44e5adfc036f0dd958cc578b9dd5450d`), gebaut aus `boot-perm.img`. Einzige Änderung: Inhalt von `init.freescale.sd.rc` = `init.freescale.emmc.rc` (330 Bytes). Kernel, Dateiliste und übrige Einträge unverändert.
- In den Download-Modus: Der DIP steht jetzt auf Download, daher reicht `adb reboot` → `15a2:0061`. (Warmstart liest die Boot-Pins neu.)
- Ablauf: `imx_usb provision/images/uboot-fastboot.imx` → fastboot nach 5 s → `fastboot boot boot-adb/boot-perm-sdfix.img`.
- **Ergebnis: Android läuft vollständig aus dem RAM-Image.** `sys.boot_completed=1`, `/dev/block/by-name` zeigt auf `219c000.usdhc` (eMMC), `/system` (mmcblk3p3), `/data` (p10), `/cache` (p4), `/vendor` (p9) gemountet. Lawnchair kam hoch, nach dem Autostart-Delay Cromite im Vordergrund.
- `ro.boot.storage_type` bleibt `sd`, stört aber nicht mehr.
- `adb shell` läuft als `uid=2000(shell)`, nicht als root. Für Sicherung/Flashen per `dd` (Lösungsidee 2) braucht es root (`adb root`, noch nicht probiert).
- Damit ist der USB-only-Weg bis zum laufenden Android ohne Serial belegt. Serial lief nur zum Mitlesen mit: `logs/serial-usbonly-sdfix-20261113.log`.
- Auf den eMMC wurde nichts geschrieben.
- Hinweis: Solange der DIP auf Download steht, landet das Gerät bei jedem Neustart im Download-Modus. Für normalen Betrieb zurückstellen.

### Test: root per ADB für eMMC-Sicherung (Lösungsidee 2) – geht nicht
- `adb root` meldet `restarting adbd as root`, danach ist die Shell weiterhin `uid=2000(shell)`, SELinux `u:r:shell:s0`.
- Properties: `ro.secure=0`, `ro.debuggable=1`, `service.adb.root=1`, aber `ro.build.type=user`, `getenforce` = `Enforcing`.
- Ursache: adbd ist für einen user-Build kompiliert und gibt seine Rechte immer ab, egal was die Properties sagen. **Korrektur zur Lösungsidee 2 oben:** Die Annahme „adbd läuft als root, weil `ro.secure=0`“ war falsch.
- Die Blockgeräte sind nur für root lesbar (`brw------- root root … mmcblk3boot0`). Eine eMMC-Sicherung per `adb exec-out dd` ist so nicht möglich. Es wurde nichts gelesen oder geschrieben.
- Partitionstabelle per ADB gelesen (`/dev/block/by-name`): p1 boot, p2 recovery, p3 system, p4 cache, p5 misc, p6 datafooter, p7 metadata, p8 presistdata, p9 vendor, p10 userdata, p11 fbmisc, `bootloader` → `mmcblk3boot0`.

### Nächste Idee (noch nicht umgesetzt): U-Boot-Patch auf `ums 0 mmc 2`
- Gleicher Patch-Ort wie Variante A (0x6bbd1, 12 Bytes): `boota mmc%d\0` → `ums 0 mmc 2\0` (genau 12 Bytes, kein Formatzeichen).
- Über `imx_usb` geladen, würde U-Boot nach dem Countdown den eMMC als USB-Massenspeicher anbieten. Wie bei der Sicherung am 12.11., nur ohne Serial.
- Damit ginge die Sicherung per `dd` am PC und auch das Flashen der boot-Partition, ohne root in Android.

### Test: eMMC-Sicherung ohne Serial über `ums`-U-Boot – funktioniert
- Patch: `provision/images/uboot-ums.imx`, an 0x6bbd1 `boota mmc%d\0` → `ums 0 mmc 2\0` (7 Bytes geändert). SHA-256 `3d7a38d08a61f94da403f086d2abcadf5525061b8d29775cdd602aa215dd31aa`.
- Ablauf: `adb reboot` (DIP auf Download) → `15a2:0061` → `imx_usb uboot-ums.imx` → nach dem Countdown erscheint am PC `/dev/sdb` „UMS disk 0“, 7.820.083.200 Bytes, alle 11 Partitionen mit GPT-Namen. Nichts wurde automatisch eingehängt.
- Lesen braucht root (`/dev/sdb` gehört `root:disk`): `sudo dd if=/dev/sdb bs=4M status=progress > emmc-sicherung/emmc-user-2026-11-13-ums-usb.img`.
- Geschwindigkeit: ca. 3,8 MB/s. Eine volle Sicherung dauert so rund 35 Minuten.
- Für den Test nach ca. 180 MB abgebrochen und verglichen mit `emmc-user-2026-11-12.img`:
  - 0 bis 8 MiB (GPT und Lücke): identisch
  - recovery (p2): identisch
  - system (p3), erste 100 MB: identisch
  - boot (p1): identisch mit `boot-adb/boot-perm.img` (so am 12.11. geflasht)
- **Ergebnis:** Der Weg liefert ein byte-genaues Abbild des eMMC-Hauptbereichs, ohne Serial und ohne root in Android. Damit ist die offene Frage „eMMC-Sicherung ohne Serial“ beantwortet.
- Einschränkung: `boot0` (U-Boot) ist so nicht erreichbar. Dafür bräuchte es `ums 0 mmc 2.1`, das passt nicht in die 12 Bytes. Unkritisch, weil U-Boot ohnehin aus der Datei geladen und `boot0` nie beschrieben wird.
- Die Teildatei `emmc-sicherung/emmc-user-2026-11-13-ums-usb.img` ist unvollständig und nur ein Testrest.

### provision.sh auf den USB-only-Ablauf umgebaut (17:25 bis 17:45)
- Neue **Stufe 0: eMMC-Sicherung** über `images/uboot-ums.imx`: Laufwerk „UMS disk 0" suchen (genau eins), prüfen, dass nichts eingehängt ist, `sudo dd` nach `emmc-sicherung/emmc-user-<Datum-Uhrzeit>.img`, Größe prüfen, `.sha256` schreiben.
- **Stufe A** lädt jetzt `images/uboot-fastboot.imx` und bootet `boot-adb-usb.img` (= `images/boot-adb.img` mit sd.rc-Fix, wird beim Aufruf gebaut). Das unveränderte `uboot.imx` nutzt das Skript nicht mehr.
- **Stufe D**: `build_perm_image` ersetzt jetzt auch `init.freescale.sd.rc`. RAM-Test über `uboot-fastboot.imx`. Dauerhaft flashen nicht mehr per `fastboot flash`, sondern über `uboot-ums.imx`: Partition mit PARTLABEL `boot` suchen, Größe prüfen, `sudo dd … conv=fsync`, mit `iflag=direct` zurücklesen und vergleichen.
- Wechsel zwischen den Stufen: Mit DIP auf Download führt `adb reboot` bzw. `fastboot reboot` in den Download-Modus. Aus dem ums-Zustand fragt das Skript nach einem Strom-Neustart.
- **Fehler gefunden und behoben:** Ohne `--serial` sprach das Skript „das einzige ADB-Gerät" an. Am PC hängt aber auch dein Handy per WLAN-ADB (`adb-tls-connect`), das hielt das Skript für das Tablet. Mit dem neuen `adb reboot` wäre das Handy neu gestartet worden, Stufe C hätte Lawnchair auf dem Handy installiert. Jetzt werden nur Geräte mit `ro.hardware=freescale` (ADB) bzw. product `NXP i.MX` (fastboot) angesprochen; bei mehreren Tablets bricht es ab und verlangt `--serial`.
- Offline getestet: Syntax, `check_tools`, Zustandserkennung am angeschlossenen Gerät (meldet korrekt `ums`, Handy ignoriert), `build_adb_usb_image` und `build_perm_image` (sd.rc = emmc.rc in beiden). Das Skript-Image unterscheidet sich vom getesteten `boot-perm-sdfix.img` nur in der Autostart-Zeile (dort steht noch das Debug-Log nach `/data/local/tmp/ha.log`).
- **Noch nicht am Gerät getestet:** Flashen per `dd` über ums und der Gesamtablauf im Skript.
- README neu geschrieben. Sicherungen der alten Fassungen im Scratchpad.

### Skripttest an Gerät #1 (17:30 bis 18:00)
- Ohne Stufe 0 (Sicherung vom 12.11. vorhanden, 35 Minuten gespart). Serial lief zum Mitlesen: `logs/serial-provision-test-20261113.log`.
- **Stufe A** (per Skript, aus dem Download-Modus nach Strom-Neustart): Image `boot-adb-usb.img` gebaut, `uboot-fastboot.imx` geladen, fastboot erkannt, RAM-Boot, Android hochgefahren, ADB erkannt. Ohne Eingriff.
- **Stufe B und C**: laufen durch (auf #1 schon erledigt, also ohne Änderung): drei Pakete `disabled-user`, Lawnchair und Cromite neu installiert, Querformat.
- **Stufe D** im Terminal-Tab mit deinen Eingaben (sudo braucht den FIDO-Stick): Image `boot-perm-generated.img` gebaut, `adb reboot` → Download-Modus → `uboot-ums.imx` → `/dev/sdb`, nichts eingehängt, Ziel `/dev/sdb1` (PARTLABEL boot) → `sudo dd` geschrieben (12.042.240 Bytes, 2,8 MB/s).
- **Fehler im Skript:** Die Prüfung danach meldete „abweichend“. Ursache: `set -o pipefail` + `dd … | head -c … | cmp`. `head` schließt die Pipe, `dd` bekommt SIGPIPE (Rückgabe 141), die ganze Pipe zählt als fehlgeschlagen. Behoben: Rücklesen mit `iflag=direct` in eine temporäre Datei, dann `cmp -n`. Die korrigierte Prüfung ist noch nicht am Gerät gelaufen.
- Unabhängige Prüfung von Hand: `sudo dd if=/dev/sdb1 … iflag=direct` + `cmp -n 12042240` → **identisch** mit `boot-perm-generated.img`.
- Nach dem Flashen DIP zurück auf normal. Beim ersten Versuch stand er noch auf Download, das Gerät kam wieder als `15a2:0061`. Nach dem Umstellen normaler Start.
- **Verifikation (Skript, Normalstart aus dem eMMC):** Serial `boota mmc2`, `ro.boot.storage_type=emmc`, ADB `device`, `init.svc.ha_autostart=running`, 1280x800, alle drei Update-Pakete deaktiviert, Cromite im Vordergrund.
- Gerät #1 läuft jetzt mit dem vom Skript gebauten Image. Unterschied zum vorherigen `boot-perm.img`: keine Debug-Ausgabe nach `/data/local/tmp/ha.log` mehr, dazu der sd.rc-Fix (beim Start aus dem eMMC ohne Wirkung).
- Kleinigkeiten fürs Skript: Die Zeile „Vordergrund:“ in der Verifikation bleibt leer (die grep-Suche nach `mCurrentFocus` greift auf diesem Build nicht). Die Verifikation wartet im Download-Modus erst den ADB-Timeout ab, statt den falschen DIP zu melden.
- **Damit ist der USB-only-Ablauf von Sicherung bis Flashen einmal komplett am Gerät gelaufen.** Offen: Test am fabrikneuen Gerät.

### Verifikation: zwei Kleinigkeiten behoben (18:00)
- „Vordergrund:“ liest jetzt `dumpsys activity activities` (`mResumedActivity`) statt `mCurrentFocus`. Getestet: zeigt Cromite.
- Steht das Gerät im Download-Modus, in ums oder in fastboot, meldet die Verifikation das sofort mit Anleitung (DIP auf normal), statt vier Minuten auf ADB zu warten. Getestet mit simuliertem Download-Modus.
- Regel festgehalten: Skripte (Code, Kommentare, Ausgaben) auf Englisch. `provision.sh` war komplett deutsch.

### Neue Toolbox `provision/condeco-toolbox.sh` (Weg B), ersetzt `provision.sh` (18:00 bis 18:35)
- Englisch, Menü mit Untermenüs, dazu Direktaufrufe (`status`, `backup`, `adb`, `updates`, `apps`, `mods`, `autostart`). Optionale `toolbox.conf` (Vorlage `toolbox.conf.example`): APK-Ordner, Datenordner, Backup-Ordner, ADB-Schlüssel, Autostart-Verzögerung, Update-Paketliste. Keine fest eingebaute URL, kein fester Browser oder Launcher mehr. APK-Download bewusst weggelassen.
- **Weg B:** Alle Boot-Images werden aus der eigenen boot-Partition des Geräts gebaut (`devices/<Seriennummer>/boot-original.img`, wird nie überschrieben). Änderungen: `default.prop` (ADB), `adb_keys` aus `~/.android/adbkey.pub` des jeweiligen PCs, sd.rc-Fix, optional Dienst `toolbox_autostart`. Einzige Abhängigkeit von Gerät #1: die beiden gepatchten U-Boot-Dateien.
- Geräte-ID: Das ums-Laufwerk meldet die Seriennummer des Geräts (`udevadm`: `ID_SERIAL_SHORT=SERIAL-TABLET-1`, gleich wie ADB/fastboot). Geprüft mit dem eigenen U-Boot von #1 (über Serial `ums 0 mmc 2`) und mit `uboot-ums.imx` aus dem RAM.
- Menü: 1) Backup/read device (boot-Partition + Firmware-Info per `debugfs` immer, volles Backup optional), 2) Get ADB access, 3) Updates (Status, alle aus/an), 4) Apps (Installieren aus `apks/` oder Pfad, Deinstallieren, Liste), 5) Mods (Ausrichtung, Launcher mit Erkennung über HOME-Activities), 6) Autostart (App oder URL in wählbarem Browser, Verzögerung; RAM-Test oder Flashen über ums mit Seriennummer-Abgleich und Rücklesen), s) Status/verify.
- Build-Tools nach `provision/tools/` kopiert, die Toolbox ist damit unabhängig von `boot-adb/`.
- Autostart-URL wird geprüft: keine Leerzeichen, Anführungszeichen, Backslashes, Backticks, `$` (sie landen in einem init-Dienst mit `sh -c`).

### Tests der Toolbox an Gerät #1
- Offline: Aus dem Stock-Boot-Image von #1 (aus `emmc-user-2026-11-12.img`, Offset 8 MiB, 32 MiB) gebautes ADB-Image hat denselben Hash (`4e110260…`) wie das heute schon vollständig gebootete `boot-adb-usb.img`. Autostart-Image: nur der Dienst kommt dazu.
- Download-Modus für die Tests über Serial: ums beenden (Strg+C), `bmode usb`. DIP blieb auf normal.
- **1) Backup/read device** (im Terminal mit FIDO): `uboot-ums.imx` geladen, `/dev/sdb` Seriennummer erkannt, nichts eingehängt, boot-Partition gelesen (= geflashtes `boot-perm-generated.img`), Warnung „already modified, not stored as original“ korrekt. Firmware-Info: `ro.build.display.id=8.4.6`, Android 8.0.0, Build vom 21.07.2025, Fingerprint `Android/roomscreen_v2/roomscreen_v2:8.0.0/8.4.6/Condec07211623:user/dev-keys`. Volles Backup übersprungen.
- Für #1 `devices/SERIAL-TABLET-1/boot-original.img` von Hand aus der Sicherung vom 12.11. angelegt (Stock, vor jedem Flashen).
- **2) Get ADB access**: Download-Modus → `uboot-fastboot.imx` → Image aus dem Original gebaut (`4e110260…`) → RAM-Boot → ADB, boot completed.
- **3/4/5**: Status, Update-Liste, App-Liste, Installation (Lawnchair erneut), Deinstallation bis zur Rückfrage (abgebrochen), Launcher-Erkennung und -Setzen, Ausrichtung: funktioniert.
- **6) Autostart** mit URL + Cromite: Image gebaut (`b66377aa…`), RAM-Test: `toolbox_autostart` lief, Intent `VIEW dat=https://ha.example.lan pkg=org.cromite.cromite`, Cromite im Vordergrund. Neu: `am start … -p <browser>` statt fester Activity, funktioniert.
- Gefundene und behobene Fehler: (1) `adb shell` las die Standardeingabe des Skripts und verschluckte folgende Antworten, jetzt bekommen alle adb/fastboot-Aufrufe `/dev/null` als Eingabe. (2) Das Autostart-Menü braucht ADB, der RAM-Test kam von dort aber nicht zu fastboot. Jetzt `adb reboot bootloader`: mit DIP auf normal startet das eigene U-Boot fastboot, mit DIP auf Download lädt die Toolbox `uboot-fastboot.imx`. (3) Status zeigte leeren Autostart-Wert, jetzt „not defined“.
- **Nicht getestet:** Flashen über die Toolbox (Weg wie beim `provision.sh`-Test, dort geprüft), volles Backup über die Toolbox, Gesamtablauf an einem fabrikneuen Gerät.
- Gerät #1 läuft gerade aus dem RAM-Autostart-Image. Nach Strom aus/an startet es wieder mit `boot-perm-generated.img` aus dem eMMC.
- `provision.sh` gelöscht (Kopien im Scratchpad). README neu auf Englisch.
- Aufgeräumt (auf deinen Wunsch): gelöscht `provision/boot-adb-usb.img`, `provision/boot-perm-generated.img` (Kopie des auf #1 geflashten Images bleibt als `devices/SERIAL-TABLET-1/boot-read-20261113-181434.img`), `provision/images/boot-adb.img`, `provision/images/adbkey.pub`, `provision/condeco-toolbox.sh.bak`. `boot-adb/` bleibt.

### Recherche: Download-Modus ohne DIP-Schalter? (18:25 bis 18:40)
- **Tasten:** Der Kernel-Device-Tree (aus `boot-original.img`, `second`) hat keinen `gpio-keys`-Knoten. Einzige Taste ist die Power-Taste am SNVS des i.MX6 (`fsl,sec-v4.0-pwrkey`, Keycode 116). Keine Volume-Tasten.
- **U-Boot:** Kennt eine Recovery-Taste („Recovery key pressed“, „Fastboot: Got Recovery key pressing or recovery commands!“). Auf dem NXP-Referenzboard ist das Volume-Down an einem GPIO. Auf diesem Board gibt es die Taste nicht. Sonst wertet U-Boot nur den Reboot-Wunsch aus Android aus (BCB in `misc` bzw. SNVS_LPGPR: `bootonce-bootloader`, `boot-recovery`). Fastboot-Befehle des Stock-U-Boot (Strings): u. a. `continue`, `erase`, `reboot`, `unlock`, kein `oem`/`ucmd`.
- **Kernel:** Kein `reboot-mode`-Knoten, also kein `adb reboot <mode>` in den Download-Modus. `bmode usb` braucht U-Boot-Zugang (Serial), `/dev/mem` bräuchte root.
- **Init-Keychord:** Nur der Dienst `bugreport` hat `keycodes 114 115 116` (Volume-Down + Volume-Up + Power), die Volume-Tasten fehlen.
- **Netzwerk-ADB:** `build.prop` (8.4.6) enthält keine adb-/tcp-Einstellungen. Stock-`default.prop`: `persist.sys.usb.config=none`, `ro.adb.secure=1`.
- **Test Power-Taste** (DIP auf normal, Serial + `udevadm monitor` mitgeschnitten: `logs/serial-powerkey-20261113.log`, `logs/usb-monitor-powerkey-20261113.log`):
  - Taste beim Einstecken ca. 5 s gehalten: U-Boot startet normal (`Reset cause: POR`, `SNVS_HPSR : 80000B00`, `Fastboot: Normal`), im Autoboot-Countdown bei „5“ geht das Gerät aus. Kein neues USB-Gerät. Das ist die Hardware-Abschaltung des SNVS bei langem Tastendruck (Standard 5 s), kein Sondermodus.
  - Taste nur kurz: normaler Start, `SNVS_HPSR` gleich, danach meldet sich nur ADB (`18d1:4ee7`) unseres geflashten Images.
  - U-Boot fragt die Power-Taste beim Start nicht ab.
- **Ergebnis:** Bei einem fabrikneuen Gerät gibt es keinen Weg in den Download-Modus ohne DIP-Schalter (und ohne Serial). Das Gehäuse muss für den ersten Zugang einmal geöffnet werden.
- **Aber:** Nach der ersten Einrichtung ist der DIP nicht mehr nötig, solange das Gerät mit unserem Image läuft: `adb reboot bootloader` startet das eigene U-Boot in fastboot (mit Partitionstabelle, `storage_type=emmc`). Damit gehen RAM-Tests und auch `fastboot flash boot` (am 12.11. so geflasht). Nur ums (Backup, Flashen über USB-Laufwerk) braucht den Download-Modus und damit den DIP.

### Toolbox: Flashen per fastboot ohne DIP (18:45 bis 19:00)
- Eigenes U-Boot von #1 in fastboot (über `adb reboot bootloader`, DIP auf normal): `getvar partition-size:boot` = `0x2000000`, `partition-type:boot` = `raw`, `partition-size:system` = `0x60000000`. Das gepatchte USB-U-Boot listet keine Partitionen (Test vom Vormittag, `getvar all`). Daran unterscheidet die Toolbox die beiden.
- Neu in `6) Autostart > Flash permanently`: Aus ADB `adb reboot bootloader`. Erscheint fastboot mit boot-Partition (DIP auf normal) → `fastboot flash boot`, Seriennummer- und Größenprüfung vorher, danach `fastboot reboot` und Prüfung, ob `toolbox_autostart` definiert ist (fastboot kann nicht zurücklesen). Erscheint der Download-Modus (DIP auf Download) → wie bisher über ums mit Rücklesen.
- Hilfsfunktionen `reboot_to_bootloader` (meldet fastboot oder Download-Modus) und `fastboot_boot_partition_bytes`. `enter_fastboot` nutzt jetzt `reboot_to_bootloader`.
- Getestet an #1 mit DIP auf normal: Weg bis zur Bestätigungsfrage (Image gebaut, `adb reboot bootloader`, fastboot erkannt, Ziel `boot` 33.554.432 Bytes, Seriennummer passt), dort abgebrochen. **Das eigentliche Schreiben über fastboot aus der Toolbox ist noch nicht getestet.** Nicht direkt getestet: dass `getvar partition-size:boot` beim gepatchten USB-U-Boot fehlschlägt (nur aus `getvar all` geschlossen).
- Die Warnung „No full eMMC backup“ erscheint für #1, weil dessen Sicherung in `emmc-sicherung/` liegt, nicht in `provision/backups/`.
- README ergänzt (Abschnitt „Later changes without opening the case“).
- **Echter Test (19:05), DIP auf normal, Gehäuse zu:** `6) Autostart` mit URL `https://ha.example.lan` in Cromite, `Flash permanently` → `adb reboot bootloader` → eigenes fastboot → `fastboot flash boot devices/SERIAL-TABLET-1/boot-autostart.img` (12.042.240 Bytes, `b66377aa…`) → Neustart → „Boot partition verified after reboot: toolbox_autostart defined“.
- Status danach: Start aus dem eMMC (`emmc`), `toolbox_autostart stopped` (oneshot gelaufen), alter Dienst `ha_autostart` nicht mehr vorhanden, Cromite im Vordergrund, Intent `VIEW dat=https://ha.example.lan… pkg=org.cromite.cromite`, Updates deaktiviert.
- Gerät #1 läuft jetzt dauerhaft mit dem Toolbox-Image, gebaut aus seinem eigenen Original.
- README, Ablauf für neue Geräte: vor Schritt 6 den DIP im laufenden Betrieb auf normal stellen. Dann gehen RAM-Test und Flashen über das eigene fastboot (an #1 getestet, ohne sudo). Bleibt der DIP auf Download, flasht Schritt 6 über ums.
- Bereit für den Test am zweiten Gerät (macht der Nutzer selbst mit der Toolbox).

### Gerät 2 (`SERIAL-TABLET-2`) und Navigationsleiste (19:20 bis 19:40)
- Du hast Gerät 2 selbst mit der Toolbox eingerichtet. Es läuft mit ADB, Firmware `8.4.6 dev-keys` (wie #1), Lawnchair als Launcher. Steht noch im Hochformat (800x1280).
- Du kamst aus den Einstellungen nicht zurück. Per `adb shell input keyevent KEYCODE_HOME` zurück zu Lawnchair.
- Befund Gerät 2: kein Navigationsleisten-Fenster, `qemu.hw.mainkeys` leer, `user_setup_complete=1`, `device_provisioned=1`, Statusleiste nicht gesperrt (`mDisabled1=0x0`). Overlay-Dienst aktiv (`cmd overlay list` zeigt `com.android.systemui.theme.dark`).
- Optionen besprochen: A) Navigations-App über Bedienungshilfe, B) RRO-Overlay `config_showNavigationBar` (Experiment, braucht aapt2, vermutlich wirkungslos, weil schon `qemu.hw.mainkeys=0` nichts brachte), C) Tasten per ADB. Umgesetzt: A und C.
- Toolbox, `5) Mods`:
  - `n) Navigation buttons`: listet installierte Bedienungshilfe-Dienste (`cmd package query-services -a android.accessibilityservice.AccessibilityService`), aktiviert/deaktiviert den gewählten in `enabled_accessibility_services` + `accessibility_enabled`, erlaubt `SYSTEM_ALERT_WINDOW` per `appops`.
  - `k) Send key`: Zurück, Home, Übersicht. Zusätzlich Direktaufruf `./condeco-toolbox.sh key back|home|recents`.
  - Status zeigt die aktiven Bedienungshilfe-Dienste.
- Getestet an Gerät 2: Send key (Menü und Direktaufruf), Dienst-Liste (noch keiner installiert, Meldung korrekt), Status-Zeile. **Nicht getestet:** Aktivieren eines echten Dienstes (es ist noch keine Navigations-App installiert).
- Kandidat: VirtualSoftKeys 0.2.0.180212.1 von F-Droid, `https://f-droid.org/repo/tw.com.daxia.virtualsoftkeys_10.apk`, 1,8 MiB, ab Android 4.4, Apache-2.0, Stand Feb. 2019.

### VirtualSoftKeys auf Gerät 2, Hochformat-Problem (19:40 bis 19:55)
- VirtualSoftKeys von dir über die Toolbox installiert, Dienst über `5) Mods > n` aktiviert. Zunächst keine Touch-Fläche: Die Toolbox hatte den Dienst vor der Overlay-Erlaubnis eingeschaltet, der Dienst legt seine Fläche beim Start an. Toolbox korrigiert (erst `appops … SYSTEM_ALERT_WINDOW allow`, dann Dienst einschalten). Nach Aus/Ein funktioniert die Leiste (unten: Zurück, Home, Übersicht).
- **Neues Problem:** Lawnchair startet im Hochformat, Bild und Touch passen dann nicht zusammen.
- **Ursache:** Der Touchcontroller `fts_ts` hat in `/system/usr/idc/fts_ts.idc` `touch.orientationAware = 0` (`dumpsys input`: `OrientationAware: false`). Die Touch-Koordinaten drehen sich nie mit dem Bild. Nur die Grundausrichtung (Querformat 1280x800, `user_rotation 0`) passt. Jede App, die Hochformat erzwingt, macht die Bedienung unbrauchbar.
- Zum Herauskommen: `am start -n ch.deletescape.lawnchair/.settings.ui.SettingsActivity`. Die Einstellungen öffnen sich im Querformat (`cur=1280x800`), dort `Behavior > Screen rotation` einschalten (wie bei #1).

### Touch dreht sich mit dem Bild: Lösung gefunden (Tablet 2, RAM-Test, 20:00 bis 20:20)
- Ziel: `fts_ts.idc` mit `touch.orientationAware = 1` statt `0`, ohne `/system` zu verändern. Originale Boot-Images von Tablet 1 und 2 sind identisch (gleiche Firmware 8.4.6).
- **Versuch 1 (gescheitert):** init kopiert die geänderte Datei aus der Ramdisk nach `/data/system/toolbox/` (`on post-fs-data`) und bind-mountet sie über `/system/usr/idc/fts_ts.idc`. SELinux verbietet das: `avc: denied { mounton } … scontext=u:r:init:s0 tcontext=u:object_r:system_file:s0 tclass=file`. Dein Test bestätigte: Touch im Hochformat weiter falsch.
- Sackgasse: Android sucht idc-Dateien zuerst nach Vendor/Product-ID, und dabei auch in `/data/system/devices/idc/`. Der Touch `fts_ts` hat aber Vendor/Product `0000/0000`, also nur Suche nach Namen, und da gewinnt `/system`.
- **Versuch 2 (funktioniert):** init kopiert alle 9 Dateien aus `/system/usr/idc/` nach `/data/system/toolbox/idc/`, legt dort `fts_ts.idc` mit `orientationAware = 1` ab und bind-mountet den **Ordner** über `/system/usr/idc`. Für Ordner erlaubt SELinux das. Ergebnis: Mount aktiv (Datei kommt von `mmcblk3p10`), EventHub lädt `/system/usr/idc/fts_ts.idc`, `dumpsys input`: `OrientationAware: true`. **Du hast getestet: Touch passt jetzt auch im Hochformat.**
- Nebenwirkung: Die Shell darf `/system/usr/idc/*` nicht mehr lesen (Label `system_data_file`), system_server schon.
- rc-Block (in `init.freescale.rc` angehängt): `on post-fs-data`, `mkdir /data/system/toolbox[/idc] 0755 system system`, je Datei `copy /system/usr/idc/<f> /data/system/toolbox/idc/<f>`, `copy /toolbox_fts_ts.idc …/fts_ts.idc`, `chmod 0644`, `mount none /data/system/toolbox/idc /system/usr/idc bind`. Die geänderte Datei liegt als `/toolbox_fts_ts.idc` in der Ramdisk.
- Unterwegs Toolbox-Fehler behoben: Mit gesetzter Seriennummer wartete `fastboot -s <SN> getvar` ewig, wenn das Tablet nicht in fastboot war. `FB()` prüft jetzt zuerst `fastboot devices`.
- Tablet 2 läuft gerade aus dem RAM-Testimage, auf dem eMMC ist nichts geändert. Noch nicht in die Toolbox eingebaut.

### Touch-Fix in die Toolbox eingebaut (20:20 bis 20:45)
- Neue Einstellung `TOUCH_ROTATION_FIX=1` (Standard, abschaltbar in `toolbox.conf`). Jedes gebaute Boot-Image (ADB und Autostart) bekommt den `post-fs-data`-Block mit Ordner-Bind-Mount.
- Allgemein statt nur `fts_ts`: Jede idc-Datei mit `touch.orientationAware = 0` wird mit `1` in die Ramdisk gelegt (`/toolbox_idc_<name>`), alle anderen werden aus `/system/usr/idc` kopiert. Hat keine Datei `0`, entfällt der Block mit Hinweis.
- Dateiliste und Inhalte: Schritt 1 liest `/usr/idc` aus der system-Partition per `debugfs` (`ls -p`, `cat`) nach `devices/<serial>/idc/`. Fehlt das (Geräte, bei denen Schritt 1 früher lief), holt `6) Autostart` die Dateien per ADB. Achtung: Läuft schon ein Image mit Fix, darf die Shell `/system/usr/idc` nicht mehr lesen, dann nur über Schritt 1.
- Status zeigt „Touch: follows display rotation“ bzw. „fixed to the base orientation“.
- Tests: `debugfs`-Auslesen aus der system-Partition der Sicherung vom 12.11. (#1): 9 Dateien, nur `fts_ts.idc` hat `0`, die anderen Touch-Configs (eGalax, Novatek, HannStar) haben schon `1`. Image ohne Fix = getestetes ADB-Image (`4e110260…`). Image mit Fix (`ff37c63c…`) per RAM-Boot auf Tablet 2: Status „Touch: follows display rotation“, `OrientationAware: true`.
- Nicht getestet: Schritt 1 mit dem neuen idc-Auslesen am Gerät (gleiche debugfs-Befehle wie im Offline-Test, dort aus einer Image-Datei statt `/dev/sdX3`), Nachladen per ADB.
- Weder Tablet 1 noch Tablet 2 haben den Fix bisher im eMMC. Tablet 2 läuft gerade aus dem RAM-Image mit Fix.
- README und `toolbox.conf.example` ergänzt.
- **Schritt 1 mit idc-Auslesen am Gerät getestet** (Tablet 2, 20:03, im Terminal mit FIDO): `adb reboot` → Download-Modus → ums → boot-Partition (identisch mit `boot-original.img`, Tablet 2 hat also noch das Stock-Boot-Image im eMMC), Firmware 8.4.6, „Touch config read: … (9 files)“. Alle 9 Dateien byte-gleich mit denen aus der Sicherung von #1, nur `fts_ts.idc` mit `0`. Image aus den eigenen Daten von Tablet 2 gebaut = RAM-getestetes Image (`ff37c63c…`).
- Tablet 2 hängt jetzt als ums-Laufwerk. Nicht getestet bleibt das Nachladen der idc-Dateien per ADB.
- Meldung am Ende von Schritt 1 umformuliert (war missverständlich): „The eMMC stays attached as a USB disk until the tablet loses power.“ / „Next: disconnect 12V and reconnect it (DIP stays on download), then '2) Get ADB access'.“ Die passende Rückfrage in Schritt 2 lautet jetzt gleich: „The eMMC is still attached as a USB disk. Disconnect 12V and reconnect it (DIP stays on download).“
- Entscheidung: Einmalige Wege (Nachladen der idc-Dateien per ADB, nur für Tablet 1) werden nicht getestet. Getestet wird, was für weitere Geräte gebraucht wird.

### Recherche: Status-LED unten (20:05 bis 20:20)
- **Hardware** (Kernel-Device-Tree, `pwmleds`): RGB-LED an drei PWM-Kanälen, je `max-brightness = 255`, Periode 50 µs. Linux: `/sys/class/leds/pwm-red-light/brightness`, `pwm-green-light`, `pwm-blue-light`.
- **Rechte:** `init.freescale.rc` (Stock) setzt `chown system system` und **`chmod 0666`** auf alle drei `brightness`-Dateien. SELinux-Label `sysfs_leds` (`plat_file_contexts`). Ob die Shell bzw. Apps `sysfs_leds` schreiben dürfen, ist offline nicht geprüft (kein `sesearch` installiert).
- **Wie Condeco sie steuert** (aus der System-Partition der Sicherung vom 12.11.):
  - App `/system/app/ConnectV2` ist eine Xamarin-App. `Condeco.Connect.Screen.Android.Core.dll` hat `JavaScriptLightbarInterface` (`SetLightbarRGBColourAsync`, `EnableLightbarAsync`, `DisableLightbarAsyc`): Die Web-Oberfläche der App setzte die LED per JavaScript-Brücke. Die Assemblies sind LZ4-gepackt (`XALZ`), mit eigenem Mini-Entpacker gelesen.
  - `Condeco.Connect.Screen.Android.Hardware.dll` ruft `com.condeco.connect.CondecoLightBar.SetLightBar(int, int, int)` (R, G, B). In der App nur ein Stub, die echte Klasse kommt aus der System-Bibliothek `com.condeco` (`/system/etc/permissions/condeco-extended.xml`, Code in `/system/framework/oat/arm/com.condeco.vdex`).
  - Diese ruft den System-Dienst **`conrgbledsys`** (`android.os.IConRGBLEDsysService`, einzige Methode `setrgb`), implementiert in system_server (`com.android.server.ConRGBLEDService`, Log „Condeco RGBLED Service : setrgb“, mit `PowerSaveModeListener`). SELinux-Label des Dienstes: `conble_service` (`nonplat_service_contexts`).
- **Am Gerät zu testen** (braucht ein Tablet mit ADB): (1) `echo 255 > /sys/class/leds/pwm-red-light/brightness` als Shell, (2) `service call conrgbledsys 1 i32 255 i32 0 i32 0`.
- **LED-Tests an Tablet 2** (RAM-Boot über Toolbox-Schritt 2, ohne Handgriff außer Strom-Neustart):
  - Direkt schreiben als Shell: verboten (`avc: denied { search } … scontext=u:r:shell:s0 tcontext=u:object_r:sysfs_leds:s0 tclass=dir`). Die Shell darf `/sys/class/leds` nicht einmal betreten.
  - Dienst `conrgbledsys` (Nr. 41 in `service list`): Die Shell darf ihn aufrufen. `setrgb` nimmt **eine** Zahl `0xRRGGBB`. Mit drei Zahlen kam nur die erste an (0 = aus).
  - `service call conrgbledsys 1 i32 16711680` → Log `conrgbledsyshw: SETRGB: 255 0 0 (FF0000)`, ebenso `65280` → `0 255 0`, `255` → `0 0 255`, `0` → aus. Ob die LED sichtbar leuchtete, bestätigst du.
  - **Von dir bestätigt: Die LED leuchtete rot, grün und blau.** Steuerung per ADB-Shell funktioniert damit ohne Änderung am System.

### LED-App, Stufe 1 und Machbarkeit (20:30 bis 21:00)
- Auftrag: kleine App zur LED-Steuerung, lokal am Gerät und mit API für HA. Deine Wahl: MQTT **und** HTTP, lokale Oberfläche mit Farbwähler und Schnellfarben.
- Projekt `led-app/` (Paket `org.roomscreen.led`, „Room Screen LED“, minSdk/targetSdk 26), Bau ohne Gradle mit `build.sh`: aapt2 → javac (JDK 8, `-bootclasspath android-34/android.jar`) → d8 → `aapt add` → zipalign → apksigner (Debug-Key). APK ca. 17 KB.
- Klassen: `LedController` (holt `conrgbledsys` per Reflection über `android.os.ServiceManager`, schreibt Interface-Token + `0xRRGGBB`, Transaktion 1), `LedState` (an/aus, Farbe, Helligkeit; Ausgabe = Farbe × Helligkeit), `LedManager` (einziger Weg zur LED, speichert, benachrichtigt), `MainActivity` (Schalter, R/G/B/Helligkeit-Regler, 8 Schnellfarben, Aus, Vorschau).
- **Test auf Tablet 2:** App installiert, Schalter gedrückt → `avc: denied { find } for service=conrgbledsys … scontext=u:r:untrusted_app … tcontext=u:object_r:conble_service:s0 tclass=service_manager`. **Eine normale App darf den LED-Dienst nicht aufrufen.** (Die Condeco-App lief als System-UID.)
- **Machbarkeit Ausweichweg:** Testklasse `ShellProbe` aus derselben APK per `CLASSPATH=$(pm path org.roomscreen.led | cut -d: -f2) app_process /system/bin org.roomscreen.led.ShellProbe FF8000` als Shell gestartet: LED auf Orange gesetzt, Port 8099 auf 0.0.0.0 geöffnet. Code aus unserer APK kann also als Shell-Prozess die LED schalten und einen Server betreiben.

### LED-App fertig: Dienst als Shell, HTTP-API, MQTT, Boot-Start (21:00 bis 21:50)
- Dein Go: Oberfläche wie in Stufe 1, ohne Scrollen, einfache Authentifizierung.
- **Aufbau** (`led-app/`, Version 0.2): Die APK enthält einen **Dienst** (`org.roomscreen.led.daemon.Main`), der per `app_process` als Shell läuft und die LED schaltet, und die **App** als Oberfläche, die den Dienst über `127.0.0.1:8765` anspricht. Dienst-Daten in `/data/local/tmp/roomscreen-led/` (`config.properties`, `state.properties`), letzter Zustand wird beim Start wiederhergestellt.
- **HTTP-API** Port 8765: `GET/POST /api/led` (JSON `on`, `rgb`, `r/g/b`, `brightness`; Farbe ohne `on` schaltet ein), `GET /api/status`, `GET/POST /api/config` (nur vom Tablet selbst). **Authentifizierung:** Token (24 Hex-Zeichen, zufällig, in der App unter Settings sichtbar und erneuerbar), von außen als `Authorization: Bearer …` oder `?token=…`. Von 127.0.0.1 kein Token nötig.
- Getestet über WLAN (`<tablet-ip>`): ohne/falscher Token 401, mit Token Grün/Helligkeit 128 gesetzt (Ausgabe `008000`), Einstellungen von außen 403.
- **App:** zweispaltig im Querformat (links Schalter, Regler R/G/B/Helligkeit, rechts 8 Schnellfarben + Off), im Hochformat gestapelt, kein Scrollen, keine Titelleiste. Abfrage alle 2 s. Settings-Dialog: Token, MQTT-Status, MQTT an/aus, Host, Port, Benutzer, Passwort, neuer Token. Test: Knopf „Orange“ → Dienst `FF8000`.
- **MQTT** (eigener Minimal-Client 3.1.1, QoS 0, keine Fremdbibliothek): HA-Discovery als Licht mit JSON-Schema, `roomscreen/<serial>/led/set|state|status`, Last Will `offline`, erneute Anmeldung bei `homeassistant/status` = `online`.
  - Erst kein Verbindungsaufbau: Tablet im **Guest**-Netz (`vlan0.10`, `<guest-net>`), Broker `<broker-ip>:1883` gesperrt. Deine Regel „test mqtt“ hatte 1883 als **Quell**port, nach deiner Korrektur (Zielport 1883) verbunden. (`nc` auf dem Tablet ist als Test unbrauchbar, meldete auch erlaubte Ziele als geschlossen.)
  - HA: `light.room_screen_SERIAL-TABLET-2_status_led`, Zustand stimmte. Schalten aus HA von dir bestätigt.
- **Bau-Details:** toybox 0.7.3 kennt `xargs -I` nicht, daher `CLASSPATH=` mit `pm path`. Ein per `adb shell … &` gestarteter Dienst stirbt mit der ADB-Sitzung.
- **Boot-Start in der Toolbox:** Option `LED_SERVICE=1` (Standard). Jedes Boot-Image bekommt den init-Dienst `toolbox_led` (Shell, `group shell log inet`, `seclabel u:r:shell:s0`, Schleife mit 30 s Pause), gestartet bei `sys.boot_completed=1`. Im init-Skript steht ein doppeltes Dollarzeichen vor `(pm path …)`, init macht daraus ein einfaches. **RAM-Test auf Tablet 2:** `init.svc.toolbox_led=running`, Dienst gestartet, MQTT sofort verbunden. Status der Toolbox zeigt „LED daemon: toolbox_led …“.
- APK als `provision/apks/room-screen-led.apk` abgelegt, installierbar über „4) Apps“. README `led-app/README.md` (englisch), Toolbox-README und `toolbox.conf.example` ergänzt.
- Tablet 2 läuft gerade aus dem RAM-Image mit LED-Dienst und Touch-Fix. Im eMMC hat es noch das Stock-Boot-Image.
