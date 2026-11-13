# Room Screen LED

Controls the RGB status LED of a Condeco V2 room screen: locally on the tablet,
over an HTTP API and as a Home Assistant light over MQTT.

## Why there is a daemon
The firmware drives the LED through its own binder service `conrgbledsys`
(`android.os.IConRGBLEDsysService`, method `setrgb(int 0xRRGGBB)`, transaction 1)
in system_server. SELinux lets only system processes and the shell call it, a
normal app gets `avc: denied { find } … untrusted_app … conble_service`.

So the APK contains two parts:
- **Daemon** (`org.roomscreen.led.daemon.Main`): runs as the shell user via
  `app_process`, switches the LED, serves the HTTP API and the MQTT bridge, keeps
  settings and state in `/data/local/tmp/roomscreen-led/`, restores the last
  state at start.
- **App** (`MainActivity`): the local UI. It talks to the daemon on
  `127.0.0.1:8765`, the same API Home Assistant can use.

The daemon is started at boot by the init service `toolbox_led` that the
Condeco Toolbox adds to its boot images (`LED_SERVICE=1`, default). By hand:
```bash
adb shell 'CLASSPATH=$(pm path org.roomscreen.led | cut -d: -f2) app_process /system/bin org.roomscreen.led.daemon.Main'
```

## Local UI
On/off switch, sliders for red, green, blue and brightness, eight quick colours
and "Off". Fits the screen without scrolling (two columns in landscape, stacked in
portrait). "Settings" shows the API token and the MQTT status and edits the MQTT
broker. Changes from Home Assistant show up within 2 seconds.

## HTTP API (port 8765)
| Request | Effect |
|---|---|
| `GET /api/led` | current state |
| `POST /api/led` | change state, JSON body, all keys optional: `on`, `rgb` (`"RRGGBB"`), `r`, `g`, `b`, `brightness` (0-255). A colour or brightness without `on` switches the LED on. |
| `GET /api/status` | version, serial, LED service error, MQTT status |
| `GET /api/config`, `POST /api/config` | settings, only from the tablet itself |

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
and announces itself with MQTT discovery as a light with the JSON schema:

| Topic | Content |
|---|---|
| `homeassistant/light/roomscreen_<serial>/led/config` | discovery (retained) |
| `roomscreen/<serial>/status` | `online` / `offline` (retained, last will) |
| `roomscreen/<serial>/led/state` | `{"state":"ON","brightness":128,"color_mode":"rgb","color":{"r":255,"g":0,"b":0}}` |
| `roomscreen/<serial>/led/set` | commands, same format |

Home Assistant shows the device "Room Screen <serial>" with the light "Status LED".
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
| `src/org/roomscreen/led/daemon/` | `Main`, `Led`, `Store`, `HttpApi`, `Mqtt`, `Log` |
| `build.sh` | build script |
