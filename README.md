# SignalLink SOS

An Android app that helps rescuers find people after an earthquake, when there is
no internet or phone signal.

A trapped person taps **SOS**. Their phone then broadcasts a small Bluetooth
message, over and over, with the screen off. Any phone nearby that is searching
with SignalLink picks it up. There is no pairing, account or server, and any
number of rescuers can receive the same SOS.

> **This is an early prototype. It has not been tested in rubble or by rescue
> teams.** Don't rely on it as your only way to get help. If you have any phone
> signal, call your emergency number first.

## What it does

**I need help**

- Sends an SOS about four times a second until you stop it
- Includes your last known position, how accurate and old it is, your battery
  level, how many people are with you, and whether you are trapped or injured
- Carries on when the screen is locked, and restarts when Bluetooth comes back on
- Can sound a loud siren for people nearby to follow
- Says plainly when the SOS is *not* being sent, and why

**I am searching**

- Lists every SOS phone in range, strongest signal first
- Shows whether the signal is getting stronger or weaker as you walk
- Shows the position they sent, with distance and direction, and opens it in a map
- Keeps phones on the list after their signal is lost
- Shares the list as text with the rest of the team

## Limits

- **Range is short:** usually 10 to 50 metres, and less through concrete.
- **Both phones need the app,** and the trapped person has to start the SOS.
- **Signal strength is not a distance.** The app shows "strong" or "weak" and
  never a made-up number of metres.
- **An empty list does not mean nobody is there.**
- **Messages are not private or verified.** Anyone in range can read them, and
  someone could send a fake one.
- **Android only.** iPhones don't let apps broadcast this kind of message.

## Build it

Open the `android` folder in Android Studio and press Run, or:

```bash
cd android
./gradlew assembleDebug
```

The app is then at `android/app/build/outputs/apk/debug/app-debug.apk`. It needs
Android 8.0 or newer, and a phone whose Bluetooth can broadcast (most can).

To run the tests: `./gradlew testDebugUnitTest`

## How it works

Each broadcast is a standard Bluetooth LE advertisement, which every phone with
Bluetooth LE can receive. It holds only 31 bytes, so the message is packed by hand
into two parts:

| Part | Contents |
| --- | --- |
| Advertisement | Trapped and injured flags, random ID, latitude, longitude |
| Scan response | People, battery, accuracy, position age, short name |

The first part is enough to find someone if the second is missed. The ID is random
and changes with each new SOS.

| File in `android/app/src/main/java/com/signallink/sos` | Purpose |
| --- | --- |
| `Beacon.kt` | The message format |
| `SosService.kt` | Broadcasts the SOS in the background |
| `RescueScanner.kt` | Listens for SOS phones |
| `Ranging.kt` | Signal strength, trend and position rules |
| `Siren.kt` | The siren sound |
| `MainActivity.kt` | The screens |

## The old web page

The files outside `android` are an earlier web mock-up. It never sent or received
anything, and its signals were made up. **Don't use it in an emergency.**
