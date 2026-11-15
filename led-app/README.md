# Room Screen LED

Controls the RGB status LED of a Condeco V2 room screen, reports the cards read
by its card reader, switches the display off and on and sends a Bluetooth iBeacon:
locally on the tablet, over an HTTP API and over MQTT as Home Assistant entities
(light, card sensor, switches for the screen, "wake screen on touch", the beacon
and the card types, a screen brightness slider, beacon UUID, major and minor).

## Why there is a daemon
The firmware drives the LED through its own binder service `conrgbledsys`
(`android.os.IConRGBLEDsysService`, method `setrgb(int 0xRRGGBB)`, transaction 1)
in system_server. SELinux lets only system processes and the shell call it, a
normal app gets `avc: denied { find } … untrusted_app … conble_service`.

So the APK contains two parts:
- **Daemon** (`org.roomscreen.led.daemon.Main`): runs as the shell user via
  `app_process`, switches the LED and the display, reads the card reader, serves the HTTP API and
  the MQTT bridge, keeps settings, LED state and the last card in
  `/data/local/tmp/roomscreen-led/`, restores the last state at start.
- **App** (`MainActivity`): the local UI. It talks to the daemon on
  `127.0.0.1:8765`, the same API Home Assistant can use.

The daemon is started at boot by the init service `toolbox_led` that the
Condeco Toolbox adds to its boot images (`LED_SERVICE=1`, default). By hand:
```bash
adb shell 'CLASSPATH=$(pm path org.roomscreen.led | cut -d: -f2) app_process /system/bin org.roomscreen.led.daemon.Main'
```

## Card reader
The reader (TI TRF7970A with an NXP LPC1752) is run by the firmware daemon
`rfidmanagerd`. It puts every card as `$[ID]` and every command answer into a
queue that the binder service `conrfidsys` (`android.os.IConRFIDsysService`)
exposes: transaction 2 `read_timed(size, timeoutMs)`, transaction 3
`write("$<command>\r\n")`. The daemon reads this queue, drops what collected
before it started, and reports a card once per presentation (the reader repeats a
card about every 0.5 to 2 s while it lies on the reader; repeats within 3 s count
as one).

- **Where to hold cards:** on the screen just above the blue LED. The antenna sits
  behind the lower edge of the display, not in the bar with the logo.
- **Card types:** stored in the reader's own flash (reader command `M`, bits
  `0x01` HID Prox 125 kHz, `0x02` HID iClass, `0x04` ISO 14443A, `0x08` ISO 15693).
  **If cards are not detected, enable only the types in use.** On one screen, with
  all four enabled (factory setting `0F`), the reader detected phones but no cards
  until only ISO 14443A was left. Later both screens read cards with all four
  enabled; the cause is unknown. If in doubt, test with a phone first: if the
  reader detects it, the reader itself works. With only ISO 14443A it reads Mifare
  Classic, DESFire and NTAG cards. The reader loses this setting at every boot
  (`rfidmanagerd` seems to reload its firmware), so the daemon stores the chosen
  types (`rfid.card_types` in `config.properties`) and sets them again at start.
- **Phones** are detected too, with a new random ID (`08…`) each time.
- **Reader not responding:** once, after a boot, the reader answered nothing and
  detected neither cards nor phones. It hung in reset: the firmware's init script
  exports GPIO 203 (`RFID_RESET`) and 204 (`RFID_LOADER`) as outputs, which sets
  both to 0 (reset, boot loader), and `rfidmanagerd` sets them to 1 only if it runs
  after that export (a race at boot). Setting 204 and then 203 to 1 (root) brought it
  back. The daemon asks the reader again every 60 s until it answers; the UI shows
  "Card reader: not responding" meanwhile.
- Only one process should read the queue. The preinstalled Condeco test app and the
  Condeco app also read it while they run.

## Screen off
The firmware emptied `PowerManagerService$BinderService.goToSleep`: it only checks
the event time and returns, so the power key, `KEYCODE_SLEEP` and apps cannot put
Android to sleep. The screen timeout inside the power manager is untouched (with
`stay_on_while_plugged_in` 0 and a short `screen_off_timeout` the tablet sleeps,
and `input keyevent KEYCODE_WAKEUP` wakes it), but the daemon does not use that
yet. The backlight in sysfs is closed to the shell, but the shell holds
`ACCESS_SURFACE_FLINGER`. The daemon therefore switches the display through
SurfaceFlinger (`SurfaceControl.setDisplayPowerMode`, 0 = off, 2 = on). Android
itself stays awake.

- Before switching off, the daemon opens the black page `ScreenOffActivity`. A
  touch on the dark screen lands on this page, not on the app behind it. The page
  asks the daemon to switch the display on and closes.
- **Wake screen on touch** (default on): when switched off, touching the dark
  screen does nothing; only Home Assistant or the HTTP API switch the display on.
  Stored in `config.properties` (`screen.wake_on_touch`).
- **Brightness:** Android's `screen_brightness` (10 to 255, manual mode), shown as
  1 to 100 %. The daemon sets it with the `settings` tool and checks every 10 s
  for changes made on the tablet.
- No timeout: the display goes off only on command. After a restart of the daemon
  or the tablet the display is on.

## Bluetooth beacon
A CSR1010 Bluetooth LE chip next to the card reader can send an iBeacon. The
firmware's binder service `conblesys` passes commands to the daemon `blemgr`, which
talks to the chip over `/dev/ttymxc2`; the shell may call the service.

| Transaction | Command |
|---|---|
| 1 | stop advertising |
| 2 | start advertising |
| 3 | set major, 4 hex digits (`0010` = 16) |
| 4 | set minor, 4 hex digits |
| 5 | set UUID, 32 hex digits without dashes |

- After a reboot the chip does not advertise. A start without new values sends
  its factory values (UUID `00014422-d102-11e1-9b23-00025b00a5a5`, major 3301,
  minor 0), and the Bluetooth address changes. So the daemon sets UUID, major and
  minor at every start and then starts or stops advertising.
- Default: off, a random UUID created at the first start, major 1, minor 1.
  Stored in `config.properties` (`beacon.enabled`, `beacon.uuid`, `beacon.major`,
  `beacon.minor`).
- Seen by a phone at about 2 m with -60 to -88 dBm; the chip reports -74 dBm at
  1 m. Transmit power and advertising interval cannot be set.
- Use: the Home Assistant app on a phone has a "Beacon Monitor" sensor that reports
  iBeacons nearby, so each screen can mark a room.

## Wallpaper
The shell may not set the wallpaper (no `SET_WALLPAPER`), a normal app may. The
app therefore has `WallpaperReceiver`, used by the Condeco Toolbox
("6) Mods > Wallpaper"):
```bash
adb shell am broadcast -n org.roomscreen.led/.WallpaperReceiver --es path /sdcard/Pictures/image.png
adb shell am broadcast -n org.roomscreen.led/.WallpaperReceiver --ez reset true
```
It sets the home and the lock screen wallpaper and answers with result code 1
(done) or 2 (failed) and a message. The image is scaled to cover the screen and
centred on a black canvas of the size Android wants: the launcher asks for
1920x1280 and Android never goes below 1280x1280, so a plain image would be
shown zoomed in. Only senders with the `DUMP` permission
(shell, system) may call it. Reading from `/sdcard` needs
`READ_EXTERNAL_STORAGE`, which the toolbox grants with `pm grant`.

## Local UI
On/off switch, sliders for red, green, blue and brightness, eight quick colours,
"Off", the last card and "Screen off", plus two status lines: "MQTT: connected /
disabled / not connected (reason)" and "Card reader: ready (card types) / not
responding", green when fine, red otherwise. Fits the screen without scrolling (two
columns in landscape, stacked in portrait). Changes from Home Assistant show up
within 2 seconds.

Both screens always keep the bottom 48 dp free for a navigation bar app such as
VirtualSoftKeys, whose bar is an overlay that Android does not report to apps.

"Settings" opens a second screen (fits without scrolling in landscape; it still
scrolls when the soft keyboard covers a field). Version and serial are shown under
the title.
- Appearance: dark mode (stored in the app).
- Screen: wake screen on touch.
- Home Assistant (MQTT): status (green/red), on/off, host, port, user, password,
  discovery prefix.
- Card reader: status (green/red) and the card types.
- Bluetooth beacon: status, on/off, UUID, major and minor.
- HTTP API: port, token, "Create new token".

## HTTP API (port 8765)
| Request | Effect |
|---|---|
| `GET /api/led` | current state |
| `POST /api/led` | change state, JSON body, all keys optional: `on`, `rgb` (`"RRGGBB"`), `r`, `g`, `b`, `brightness` (0-255). A colour or brightness without `on` switches the LED on. |
| `GET /api/screen` | `{"on":true,"wake_on_touch":true,"brightness":59,"error":null}` |
| `POST /api/screen` | `{"on":false}` / `{"on":true}` switches the display, `{"wake_on_touch":false}` switches "wake screen on touch" off, `{"brightness":60}` sets the brightness in percent |
| `GET /api/beacon` | `{"on":false,"uuid":"…","major":1,"minor":1,"error":null}` |
| `POST /api/beacon` | change the beacon, all keys optional: `on`, `uuid` (32 hex digits, dashes allowed), `major`, `minor` (0 to 65535) |
| `GET /api/card` | last card: `{"id":"A1B2C3D4","time":"2026-11-13T22:50:09+01:00"}` (`null` values if none yet) |
| `GET /api/status` | version, serial, LED service error, MQTT status, card reader (`card_types`, error, last card), screen, beacon |
| `GET /api/config`, `POST /api/config` | settings, only from the tablet itself. Keys: `mqtt_enabled`, `mqtt_host`, `mqtt_port`, `mqtt_user`, `mqtt_password`, `mqtt_discovery_prefix`, `new_token` (true), `card_types` (bit mask, see above), `beacon_on`, `beacon_uuid`, `beacon_major`, `beacon_minor` |

Authentication: requests from other hosts need the API token, as header
`Authorization: Bearer TOKEN` or query parameter `?token=TOKEN`. Requests from
127.0.0.1 need none. The token is shown in "Settings" (and can be renewed there).

```bash
curl -H "Authorization: Bearer TOKEN" -d '{"rgb":"FF0000","brightness":128}' http://TABLET:8765/api/led
curl -H "Authorization: Bearer TOKEN" -d '{"on":false}' http://TABLET:8765/api/led
```

Response (state):
```json
{"on":true,"rgb":"FF0000","r":255,"g":0,"b":0,"brightness":128,"output":"800000","error":null}
```
`output` is the colour actually sent to the LED (colour scaled by brightness).

## MQTT / Home Assistant
Enable MQTT in "Settings" and enter the broker, or send the settings from the PC
with the toolbox ("6) Mods > Room Screen LED: MQTT", see `../provision/README.md`).
Spaces around host and user are removed when saving. The daemon uses MQTT 3.1.1,
QoS 0, and announces itself with MQTT discovery:

| Topic | Content |
|---|---|
| `homeassistant/light/roomscreen_<serial>/led/config` | discovery of the light (retained) |
| `homeassistant/sensor/roomscreen_<serial>/card/config` | discovery of the card sensor (retained) |
| `homeassistant/switch/roomscreen_<serial>/card_<type>/config` | discovery of one switch per card type: `iso14443a`, `iso15693`, `iclass`, `hid` (retained) |
| `roomscreen/<serial>/status` | `online` / `offline` (retained, last will) |
| `roomscreen/<serial>/led/state` | `{"state":"ON","brightness":128,"color_mode":"rgb","color":{"r":255,"g":0,"b":0}}` |
| `roomscreen/<serial>/led/set` | commands, same format |
| `roomscreen/<serial>/card/state` | last card `{"id":"A1B2C3D4","time":"2026-11-13T22:50:09+01:00"}` (retained) |
| `roomscreen/<serial>/card_types/state` | `{"iso14443a":"ON","iso15693":"OFF","iclass":"OFF","hid":"OFF"}` (retained) |
| `roomscreen/<serial>/card_types/<type>/set` | `ON` / `OFF` |
| `homeassistant/switch/roomscreen_<serial>/screen/config`, `…/screen_wake_on_touch/config` | discovery of the switches "Screen" and "Wake screen on touch" (retained) |
| `roomscreen/<serial>/screen/state`, `roomscreen/<serial>/screen/set` | `ON` / `OFF` |
| `roomscreen/<serial>/screen_wake_on_touch/state`, `roomscreen/<serial>/screen_wake_on_touch/set` | `ON` / `OFF` |
| `homeassistant/number/roomscreen_<serial>/screen_brightness/config` | discovery of the brightness slider (retained) |
| `roomscreen/<serial>/screen_brightness/state`, `roomscreen/<serial>/screen_brightness/set` | `1` to `100` |
| `homeassistant/switch/roomscreen_<serial>/beacon/config`, `homeassistant/text/…/beacon_uuid/config`, `homeassistant/number/…/beacon_major/config`, `…/beacon_minor/config` | discovery of the beacon switch, UUID text and major/minor numbers (retained) |
| `roomscreen/<serial>/beacon/state` | `{"on":"OFF","uuid":"…","major":1,"minor":1}` (retained) |
| `roomscreen/<serial>/beacon/on/set`, `…/beacon/uuid/set`, `…/beacon/major/set`, `…/beacon/minor/set` | `ON` / `OFF`, UUID, `0` to `65535` |
| `homeassistant/sensor/roomscreen_<serial>/<ip\|network\|wifi_rssi\|foreground_app\|last_boot>/config` | discovery of the diagnostic sensors (retained) |
| `roomscreen/<serial>/device/state` | `{"ip":"192.168.1.20","network":"Ethernet","wifi_rssi":null,"foreground_app":"de.ozerov.fully","last_boot":"2026-11-15T15:26:00+01:00"}` (retained) |

Home Assistant shows the device "Room Screen <serial>" with the light "Status LED",
the sensor "Last card", the switches "Screen", "Wake screen on touch" and "Bluetooth beacon",
the slider "Screen brightness", the configuration entities "Card type …", "Beacon UUID",
"Beacon major" and "Beacon minor", and the diagnostic sensors "IP address", "Network",
"Wi-Fi signal", "Foreground app" and "Last boot". The sensor "Last card" has the
state card ID, the attribute `time` the time of the presentation. Because
`time` changes with every presentation, a state trigger without `to:` also fires
when the same card is presented again.
Device information: the device card shows "Firmware: <Condeco firmware>, LED app <version>"
(e.g. `8.3.14, LED app 0.11`) and the serial number; the MAC addresses of Ethernet and Wi-Fi
are sent as connections, so Home Assistant can link the device with other integrations
(router, device tracker). The diagnostic sensors are read every 60 seconds and sent on change:

- "IP address": IPv4 address of Ethernet, else of Wi-Fi
- "Network": `Ethernet`, `Wi-Fi` or `none`
- "Wi-Fi signal": signal in dBm, unknown when not on Wi-Fi
- "Foreground app": package of the app in front, e.g. `de.ozerov.fully` (shows when the
  kiosk app is gone and the launcher is in front)
- "Last boot": boot time, unknown while the tablet clock is not set

The shell may not read `/sys/class/net/<if>/address`, so the MAC addresses come from
`dumpsys ethernet` and `dumpsys wifi`.

When Home Assistant restarts (`homeassistant/status` = `online`), the daemon
announces itself again. The discovery prefix can be changed in
`/data/local/tmp/roomscreen-led/config.properties` (`mqtt.discovery_prefix`).

## Build
No Gradle. Needs JDK 8 and the Android SDK (build-tools 34, platform android-34):
```bash
./build.sh          # -> build/room-screen-led.apk, signed with ~/.android/debug.keystore
```
Install with the toolbox ("4) Apps"; the toolbox keeps a copy in `../provision/apks/`)
or `adb install -r build/room-screen-led.apk`.

## Files
| Path | Content |
|---|---|
| `src/org/roomscreen/led/LedController.java` | binder call to `conrgbledsys` |
| `src/org/roomscreen/led/LedState.java` | state, JSON, command merge |
| `src/org/roomscreen/led/MainActivity.java`, `ApiClient.java` | UI, client for the local API |
| `src/org/roomscreen/led/ScreenOffActivity.java` | black page in front of the dark screen |
| `src/org/roomscreen/led/WallpaperReceiver.java` | sets the wallpaper for the toolbox |
| `src/org/roomscreen/led/daemon/` | `Main`, `Led`, `Rfid` (card reader), `Screen` (display), `Beacon` (Bluetooth beacon), `Store`, `HttpApi`, `Mqtt`, `Log` |
| `build.sh` | build script |
