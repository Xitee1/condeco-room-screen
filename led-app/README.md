# Room Screen LED

Controls the RGB status LED of a Condeco V2 room screen and reports the cards read
by its card reader: locally on the tablet, over an HTTP API and over MQTT as a
Home Assistant light, a card sensor and switches for the card types.

## Why there is a daemon
The firmware drives the LED through its own binder service `conrgbledsys`
(`android.os.IConRGBLEDsysService`, method `setrgb(int 0xRRGGBB)`, transaction 1)
in system_server. SELinux lets only system processes and the shell call it, a
normal app gets `avc: denied { find } … untrusted_app … conble_service`.

So the APK contains two parts:
- **Daemon** (`org.roomscreen.led.daemon.Main`): runs as the shell user via
  `app_process`, switches the LED, reads the card reader, serves the HTTP API and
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
  **Enable only the types in use.** With all four enabled (factory setting `0F`)
  the reader detects phones but no cards. With only ISO 14443A it reads Mifare
  Classic, DESFire and NTAG cards.
- **Phones** are detected too, with a new random ID (`08…`) each time.
- Only one process should read the queue. The preinstalled Condeco test app and the
  Condeco app also read it while they run.

## Local UI
On/off switch, sliders for red, green, blue and brightness, eight quick colours,
"Off" and the last card. Fits the screen without scrolling (two columns in
landscape, stacked in portrait). Changes from Home Assistant show up within
2 seconds.

"Settings" opens a second screen:
- Appearance: dark mode (stored in the app).
- Home Assistant (MQTT): status, on/off, host, port, user, password, discovery prefix.
- Card reader: status and the card types.
- HTTP API: port, token, "Create new token".
- About: version and serial.

## HTTP API (port 8765)
| Request | Effect |
|---|---|
| `GET /api/led` | current state |
| `POST /api/led` | change state, JSON body, all keys optional: `on`, `rgb` (`"RRGGBB"`), `r`, `g`, `b`, `brightness` (0-255). A colour or brightness without `on` switches the LED on. |
| `GET /api/card` | last card: `{"id":"A1B2C3D4","time":"2026-11-13T22:50:09+01:00"}` (`null` values if none yet) |
| `GET /api/status` | version, serial, LED service error, MQTT status, card reader (`card_types`, error, last card) |
| `GET /api/config`, `POST /api/config` | settings, only from the tablet itself. Keys: `mqtt_enabled`, `mqtt_host`, `mqtt_port`, `mqtt_user`, `mqtt_password`, `mqtt_discovery_prefix`, `new_token` (true), `card_types` (bit mask, see above) |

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
Enable MQTT in "Settings" and enter the broker. The daemon uses MQTT 3.1.1, QoS 0,
and announces itself with MQTT discovery:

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

Home Assistant shows the device "Room Screen <serial>" with the light "Status LED",
the sensor "Last card" and the configuration switches "Card type …". The sensor's
state is the card ID, the attribute `time` the time of the presentation. Because
`time` changes with every presentation, a state trigger without `to:` also fires
when the same card is presented again.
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
| `src/org/roomscreen/led/daemon/` | `Main`, `Led`, `Rfid` (card reader), `Store`, `HttpApi`, `Mqtt`, `Log` |
| `build.sh` | build script |
