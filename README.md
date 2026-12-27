# SignalLink SOS

An Android app that sends an SOS from phone to phone over Bluetooth after an
earthquake, when there is no internet or phone signal.

**[Download the APK](https://github.com/Jitu31415/SOS1/releases/latest/download/SignalLink-SOS.apk)**
· [Website](https://jitu31415.github.io/SOS1/)
· [Watch the 2-minute video](https://jitu31415.github.io/SOS1/#story)

[![A trapped person's SOS reaches a passer-by, whose phone repeats it](media/hero.jpg)](https://jitu31415.github.io/SOS1/#story)

A trapped person taps **SOS**. Their phone broadcasts a small Bluetooth message,
over and over, with the screen off. Every phone with SignalLink that hears it
repeats it, so it can travel much further than one phone can reach. There is no
pairing, account or server.

> **This is an early prototype. It has not been tested in rubble or by rescue
> teams.** Don't rely on it as your only way to get help. If you have any phone
> signal, call your emergency number first.

## What it does

**I need help**

- Sends an SOS about four times a second until you stop it
- Includes your last known position, how accurate and old it is, your battery
  level, how many people are with you, and whether you are trapped or injured
- Tells you when another phone has picked up your SOS
- Can sound a loud siren, and lets a rescuer in range sound it for you
- Gives short advice for someone who is trapped
- Carries on when the screen is locked, and restarts when Bluetooth comes back on

**I am searching**

- Lists every SOS phone in range, strongest signal first, and shows whether the
  signal is getting stronger or weaker as you walk
- Lists people further away whose SOS was passed on, with how many phones it came
  through, how old the news is, and the distance and direction
- Makes the trapped person's phone sound, even if they cannot answer
- If they sent no position, shows where the phone that heard them was
- Shares the list as text with the rest of the team

**Help SOS messages travel further**

- One switch on the home screen. The phone then listens in the background and
  repeats any SOS it hears.

## How many phones does it take?

If phones are scattered at random, one number decides whether an SOS spreads: the
average number of other phones in range of each phone, `k = density × π × range²`.
Percolation theory puts the tipping point at **k ≈ 4.5**. Below it an SOS stays on
a small island of phones. Just above it, it reaches almost everyone.

| Bluetooth range | Phones per km² at the tipping point | For a dependable mesh (k = 7) |
| --- | --- | --- |
| 10 m | 14,400 | 22,300 |
| 30 m | 1,600 | 2,500 |
| 50 m | 570 | 890 |

The app's own relay code behaves the same way in simulation. This is the share of
phones reached after 5 minutes, averaged over 12 random crowds of 400 phones:

| Others in range (k) | Nobody moves | 1 in 5 people walking |
| --- | --- | --- |
| 2 | 1% | 27% |
| 3 | 5% | 85% |
| 4 | 24% | 100% |
| **4.5** | **67%** | **100%** |
| 5 | 94% | 100% |
| 7 | 100% | 100% |

People who walk carry messages between islands, so the mesh can work well below
the tipping point. The simulated walkers go in straight lines with nothing in
their way, and real phones cluster in buildings, so treat all of this as a guide.

To repeat it: `python simulation/threshold.py` for the geometry, and
`ThresholdTest.kt` for the relay code.

## Limits

- **Each hop is short:** usually 10 to 50 metres, and less through concrete. An
  SOS goes further only where other phones have the app.
- **The mesh has not been tried on real phones yet.** It has been tested in
  simulations and between two emulated phones. Real range and battery use are
  unknown, and some phones may not relay with the screen off.
- **News takes time.** In simulation, one SOS crossed a line of 40 phones in about
  4 minutes. With 50 people sending at once across 10 phones, half arrived in
  11 minutes and the last took 51.
- **The trapped person has to start the SOS.**
- **Signal strength is not a distance.** The app shows "strong" or "weak" and
  never a made-up number of metres.
- **An empty list does not mean nobody is there.**
- **Messages are not private or verified.** Every phone in the mesh can read them,
  including the position. Someone could send a fake one.
- **Stopping an SOS does not recall it.** Copies fade out after about 10 hours, and
  always show how old they are.
- **Location must be on** for a phone to hear others. Android requires it. Sending
  an SOS works without it.
- **Android only.** iPhones don't let apps broadcast this kind of message.

## Why these features

- Relatives, neighbours and local people did the digging in 60% to 100% of the
  cases in a [review of earthquake rescues][kelman], so searching and helping need
  no training or special hardware.
- Search teams [call out, then go quiet and listen][fema]. The remote siren gives
  them something to hear when a person cannot answer.
- Official advice is to [knock or use a whistle instead of shouting][ready], which
  can make you breathe in dust. The SOS screen says so.

[kelman]: https://discovery-pp.ucl.ac.uk/10117355/12/Kelman_Search%20without%20rescue_%20Evaluating%20the%20international%20search%20and%20rescue%20response%20to%20earthquake%20disasters_VoR.pdf
[fema]: https://fema.gov/pdf/emergency/usr/appen_a.pdf
[ready]: https://www.ready.gov/earthquakes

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

Everything is a standard Bluetooth LE advertisement, which every phone with
Bluetooth LE can receive. One holds only 31 bytes, so messages are packed by hand.

| Message | Contents |
| --- | --- |
| SOS | Trapped and injured flags, random ID, position; then people, battery, accuracy, position age, short name |
| Relayed SOS | The same, slightly shortened, plus the number of hops and the age of the news |
| Ring | The ID of the phone that should sound its siren |

The mesh has no routes and no leader. Each phone keeps the freshest copy of every
SOS and repeats them in turn, 1.5 seconds each, with new people first. In a crowd,
a phone repeats an SOS less often if several others already do, but never stops,
because it may be the only link to someone further away.

Copies cannot circle for ever. Each carries the time since a phone last heard the
person's own phone. That age is only ever rounded up, and a copy replaces another
only if it is newer.

Relayed messages use their own IDs, so version 2.0 ignores them instead of
mistaking a relay's signal for the trapped person's. Version 2.0 phones can still
send an SOS to 3.0 phones and receive one directly.

To save battery, helper phones stop repeating below 15%, and phones sending their
own SOS stop below 30%. Their own SOS carries on.

| File in `android/app/src/main/java/com/signallink/sos` | Purpose |
| --- | --- |
| `Beacon.kt`, `Relay.kt` | The message formats |
| `MeshStore.kt` | The rules of the mesh, without any Bluetooth |
| `Mesh.kt` | Listens and repeats |
| `SosService.kt` | Broadcasts the SOS in the background |
| `HelperService.kt` | Repeats other people's SOS in the background |
| `RescueScanner.kt` | Feeds the search screen |
| `Ranging.kt` | Signal strength, trend and position rules |
| `Siren.kt` | The siren sound |
| `MainActivity.kt` | The screens |

`index.html` and `media` are the website. `video` holds the code that draws the
video: `python video/render.py`.

## The old web page

`old-web-mockup` is an earlier web mock-up. It never sent or received anything, and
its signals were made up. **Don't use it in an emergency.**
