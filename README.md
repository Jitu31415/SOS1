# SignalLink SOS

An Android app that sends an SOS from phone to phone over Bluetooth after an
earthquake, flood or cyclone, when there is no internet or phone signal. In English
and Bangla (বাংলা).

**[Download the APK](https://github.com/Jitu31415/SOS1/releases/latest/download/SignalLink-SOS.apk)**
· [Website](https://jitu31415.github.io/SOS1/)
· [Watch the video](https://jitu31415.github.io/SOS1/#story)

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
- Gives short advice for someone who is trapped, or caught in a [flood or cyclone][floods]
- In a flood or cyclone, tells rescuers with one tap that you are on a roof, in the
  water, or that the water is rising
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

**Extra reach**

- **Long range:** phones with Bluetooth 5 long range also send and listen on it.
  Only phones that both have it benefit; the normal signal carries on as before.
- **Wi-Fi shouts:** every 15 minutes, phones that carry an SOS call one out over
  Wi-Fi for 40 seconds, and the others listen. It needs Wi-Fi switched on, but no
  network.

**If you cannot reach your phone**

- **SOS by itself:** if the phone lies still and feels strong shaking, it sounds for
  a minute and asks "Are you OK?". Without an answer it sends the SOS, and tells
  rescuers that nobody has confirmed it. This needs no internet. You turn it on.
- While there is internet, it also checks the public [USGS][usgs] earthquake list
  every 15 minutes, and asks if you are OK after a strong one nearby. The list is
  compared on your phone, so your position is never sent. It never starts an SOS.
- **Medical card:** blood group, allergies, whom to call. It stays on your phone.
  During an SOS, helpers can read it on the lock screen.

**A longer SOS**

- Below 30% battery the SOS goes out once a second instead of four times. The
  position is checked once an hour when it is already good, and the motion sensor
  is switched off during an SOS.
- If you allow it in the accessibility settings, SignalLink turns on the phone's
  battery saver when an SOS starts. It can only see the settings app. It never
  picks an "ultra" or "extreme" mode, because those can stop SignalLink too.
- If the phone kills the app, an alarm starts the SOS again. Xiaomi, Redmi and POCO
  phones need two switches for that, **Autostart** and **No restrictions**, and the
  home screen takes you to both.

**Made for Bangladesh**

- One button on the home screen switches the whole app to Bangla.
- In Bangladesh, a **999** button opens the dialler with the number filled in. It is
  free, but it needs phone signal.
- A name in Bangla has room for 9 letters, as in English.

**Updates**

- Once a day on Wi-Fi, the app checks this repository for a new release, and
  installs it only if it is signed with the same key. It never installs during an
  SOS. You can turn this off.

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

### And with Wi-Fi?

The tipping point is the same 4.5 phones in range, but Wi-Fi may reach further, so it
takes fewer phones. If nobody can move, and Wi-Fi shouts were the only link:

| If Wi-Fi reaches | Phones per km² at the tipping point |
| --- | --- |
| 50 m | 570 |
| 100 m | 140 |
| 200 m | 36 |
| 300 m | 16 |

**The real reach of a shout is not measured**, least of all through rubble. It is also
slow: phones call once every 15 minutes. This is the share of 400 trapped phones
reached by Wi-Fi alone after 12 hours, averaged over 12 random crowds:

| Others in Wi-Fi range | All phones in step | 1 in 5 clocks wrong |
| --- | --- | --- |
| 4 | 18% | 9% |
| **4.5** | **52%** | 20% |
| 5 | 77% | 40% |
| 6 | 99% | 83% |
| 8 | 100% | 96% |

Wi-Fi helps most by joining islands of phones that Bluetooth cannot. With 3 others in
Bluetooth range, Bluetooth alone reached 5%. With Wi-Fi reaching twice as far, 78% to
85% were reached within 3 hours. To repeat it, run `WideTest.kt`.

## In step, like fireflies

A Wi-Fi shout is only heard by phones that listen at that moment, and leaving Wi-Fi
scanning on would empty the battery. So all phones have to wake together, without
a leader or a network. Some fireflies solve the same problem: each one shifts its
rhythm towards the flashes it sees.

Every 30 seconds, phones that carry an SOS, search or send one flash a tiny
Bluetooth message: "my next slot is in this many seconds". A phone that hears one
moves its own slot part of the way there. The size of the step is random, because
equal steps can cancel out for ever when phones stand in a ring. Phones that know
the exact time from GPS or a time server keep to it, and pull the others in.

In simulation, with 150 phones, 8 others in range of each, and 12 crowds per row:

| Phone clocks | Time to fall into step, median | Slowest |
| --- | --- | --- |
| 4 in 5 right | 15 min | 48 min |
| All wrong, 1 in 10 phones knows the exact time | 26 min | 89 min |
| All wrong | 61 min | 5 h 16 min |

Most phones should start in step already, because they set their clocks from the
network. This works only between phones in Bluetooth range. Lone phones with a wrong
clock stay out of step, and hear a shout only by luck. To repeat it,
run `WifiTest.kt`.

## Limits

- **Each hop is short:** usually 10 to 50 metres, and less through concrete. An
  SOS goes further only where other phones have the app.
- **The mesh has not been tried on real phones yet.** It has been tested in
  simulations and between two emulated phones. Real range and battery use are
  unknown, also for long range and Wi-Fi, and some phones may not relay with the
  screen off.
- **Wi-Fi shouts are slow and rare.** Each carries one SOS, without the name.
  Sending needs Android 10 or newer with Wi-Fi Direct and Wi-Fi switched on.
- **News takes time.** In simulation, one SOS crossed a line of 40 phones in about
  4 minutes. With 50 people sending at once across 10 phones, half arrived in
  11 minutes and the last took 51.
- **The Bangla was written by an AI** and still needs checking by native speakers.
  Please report anything that is wrong or unclear.
- **The automatic SOS has only felt made-up earthquakes.** In 100 simulated quakes that
  peaked at 0.35 g it missed none and took about 8 seconds. It stayed quiet at 0.15 g
  and below, and in simulated walking, driving, ringing, knocks and falls. Version 3.1
  often went off when a phone was picked up. Since 3.1.1 it stays quiet in simulated
  pick-ups, except for about 2% of those where the phone is held almost flat in an
  unsteady hand while locked.
- **It only judges a phone that has been lying still for 2 minutes,** not one in a
  pocket or hand, and not one that is unlocked, because then someone is using it. It
  also gives up if the shaking leaves the phone tilted. Bluetooth must be on. Its
  battery use is not measured.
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
[floods]: https://www.ready.gov/floods
[usgs]: https://earthquake.usgs.gov/earthquakes/feed/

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
| SOS | Trapped, injured and started-by-itself flags, random ID, position; then people, battery and flood, accuracy, position age, short name |
| Relayed SOS | The same, slightly shortened, plus the number of hops and the age of the news |
| Ring | The ID of the phone that should sound its siren |
| Flash | Milliseconds until the sender's next Wi-Fi slot |

On long range both halves of an SOS travel in one packet. A Wi-Fi shout is the name
of an empty Wi-Fi Direct network, `DIRECT-SL` and 23 letters that hold a shortened
SOS, so an ordinary Wi-Fi scan can read it and nobody has to connect.

The mesh has no routes and no leader. Each phone keeps the freshest copy of every
SOS and repeats them in turn, 1.5 seconds each, with new people first. In a crowd,
a phone repeats an SOS less often if several others already do, but never stops,
because it may be the only link to someone further away.

Copies cannot circle for ever. Each carries the time since a phone last heard the
person's own phone. That age is only ever rounded up, and a copy replaces another
only if it is newer.

Version 3.0 and older ignore the flood choices, and drop them when they pass an SOS on.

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
| `LongRange.kt` | The extra signal on Bluetooth long range |
| `WifiShout.kt`, `Fireflies.kt` | Wi-Fi shouts, and keeping phones in step for them |
| `Quake.kt`, `QuakeService.kt` | Recognises strong shaking, and the automatic SOS |
| `KeepAlive.kt`, `SaverService.kt` | Coming back after a kill, and the battery saver |
| `Updater.kt` | Updates from GitHub releases |
| `SosService.kt` | Broadcasts the SOS in the background |
| `HelperService.kt` | Repeats other people's SOS in the background |
| `RescueScanner.kt` | Feeds the search screen |
| `Ranging.kt` | Signal strength, trend and position rules |
| `Siren.kt` | The siren sound |
| `Bangla.kt` | Every text in Bangla, and the choice of language |
| `MainActivity.kt` | The screens |

`index.html` and `media` are the website. `video` holds the code that draws the
video: `python video/render.py`.
