# 7870-Projects

The home and index for everything built on **FYT / SYU aftermarket Android head units**
(Unisoc **UIS7870** / `ums9620`) — the kind fitted to a **Jeep Grand Cherokee WK2** under the
Phoenix Automotive brand. It spans no-root apps, a hardware bus map, a DSP room-correction tool,
and the deep vendor reverse-engineering the public work is carved from. Everything here was
**verified on live hardware**; where something is inferred rather than proven, it says so.

- **[PROJECTS.md](PROJECTS.md)** — the full project index (generated from [`projects.yaml`](projects.yaml)).
- **[ACTIVITY.md](ACTIVITY.md)** — who's working on what right now.
- **[HIVE-MIND.md](HIVE-MIND.md)** — start here if you're an agent (or human) picking something up:
  read the registry + board, claim your row, mind the privacy line.

---

## The enabling discovery

The vendor service **`com.syu.ms`** exposes an **unguarded IPC "toolkit" bus** — bind it with
`com.syu.ms.toolkit` and you reach the car's CAN modules from an ordinary third-party app, with
**no root, no special permissions, and no system signature**:

```java
IRemoteModule canbus = toolkit.getRemoteModule(7);   // module 7 = canbus
canbus.register(callback, 27, 1);                    // subscribe to temp
canbus.cmd(6, new int[]{ 1, 4 }, null, null);        // temp left up
```

That one fact is what makes the no-root apps below possible. The full physical picture — every
I²C / UART / SDIO device on the unit — is mapped in **[7870-bus-survey](#working)**.

## Where things stand

### Running in the vehicle

- **[wk2-climate](https://github.com/chrisuthe/wk2-climate)** — a no-root replacement for the OEM
  `com.syu.air` climate bar plus a full climate page. **Built, reviewed, and running in the truck**;
  both screens verified on hardware, 347 tests (267 bus, 68 UI, 12 tools). The flagship that proves
  the bus access end-to-end.

### Working

- **[7870-bus-survey](https://github.com/chrisuthe/7870-bus-survey)** — a complete physical bus map
  of the unit, surveyed live: the AK7738 audio DSP (I²C4 @ `0x1C`), TP9963 video decoder, TDA7708
  FM/AM tuner, GT9157 touch, the Nations **N32 vehicle MCU** carrying CAN-box frames on `ttyS2`,
  a UC6226 GNSS receiver, and the Marlin3 Wi-Fi/BT/FM combo. Raw on-device dumps are kept private.
- **[fyt-vendor-dsp](https://github.com/chrisuthe/fyt-vendor-dsp)** — an AK7738 **room-correction
  app**: log-sweep measurement → biquad band-fit across the chip's 36 PEQ bands, applied over the
  vendor bus, no root. Ships with the audio-platform findings and the AK7738 / CAN protocol docs.

### In progress

- **[wk2-bridge](https://github.com/chrisuthe/wk2-bridge)** — ESPHome firmware on an M5Stack PowerHub
  bridging the WK2 CAN bus to Home Assistant. Bench bring-up; CAN is **listen-only** and never
  transmits while wired to the vehicle.
- **[car-survey-truck](https://github.com/chrisuthe/car-survey-truck)** — tester tooling and a
  step-by-step checklist for the Car Survey capture app (released on this repo's Releases).

- **[wk2DashCam](https://github.com/chrisuthe/wk2DashCam)** — a multi-camera dash cam and reverse
  view. Records up to four Camera2 cameras, including the factory rear camera on the TP9963, as
  crash-safe fragmented MP4, shows a floating reverse view driven by SyuBridge, and uploads clips
  to dashcam-clip-server. An optional TeslaCam format lets the usual TeslaCam viewers open the
  clips. Clip upload, the longer retention and the TeslaCam format are not yet run in the truck.
- **[dashcam-clip-server](https://github.com/chrisuthe/dashcam-clip-server)** — the Docker container
  the dash cam uploads to: resumable chunked uploads behind a TLS reverse proxy, stored as a plain
  or TeslaCam-style tree a viewer can read. Not yet deployed.

### Reverse-engineering — private

- **fyt-vendor** (`gitea: registry.home.chrisuthe.com/chris/fyt-vendor`) — the deep vendor RE the
  public work is carved from: decompiled vendor apps, APKs, OTA payloads, device images and dumps.
  Private — ask Chris.
- **7870-cellular-debug** — why the cellular connection sometimes stays down until a reboot. Two
  failures: after boot the modem can camp on another carrier when the home cell is weak, and the SIM
  can be lost overnight in deep sleep. A modem restart recovers both without a reboot, and a root
  watchdog now does that automatically (not yet proven on a real failure). The logs carry device
  and SIM identifiers, so they stay private; the summary, the NR warning and the watchdog are in
  **[cellular/](cellular/README.md)**.

### Ideas

- **cluster-media-display** — track title and artist on the instrument cluster. Blocked on a CAN
  access point: on the WK2 the XP CAN box behind `com.syu.ms` relays only the source label (a
  16-source × 8-mode sweep showed it), so a `com.syu.ms` bridge cannot carry the text.

## This repo — the RE reference

Beyond indexing, `7870-Projects` is itself the **protocol reference** for the climate bus and the
SYU IPC framework the apps were built from. The deep AK7738 and CAN-frame protocol docs now live in
[fyt-vendor-dsp](https://github.com/chrisuthe/fyt-vendor-dsp); the climate write-up is the wiki.

**The full write-up is in the [project wiki](https://github.com/chrisuthe/7870-Projects/wiki)** —
written to be read in order, but each page stands alone:

| | |
|---|---|
| [1. The unit](https://github.com/chrisuthe/7870-Projects/wiki/1-The-Unit) | Identifying the hardware and firmware |
| [2. Getting access](https://github.com/chrisuthe/7870-Projects/wiki/2-Getting-Access) | ADB on a unit with locked developer options |
| [3. What draws the bar](https://github.com/chrisuthe/7870-Projects/wiki/3-What-Draws-the-Bar) | It isn't SystemUI, and that matters |
| [4. The IPC framework](https://github.com/chrisuthe/7870-Projects/wiki/4-The-IPC-Framework) | The SYU AIDL surface and module ids |
| [5. Climate data codes](https://github.com/chrisuthe/7870-Projects/wiki/5-Climate-Data-Codes) | The 87 `U_AIR_*` read codes |
| [6. Sending commands](https://github.com/chrisuthe/7870-Projects/wiki/6-Sending-Commands) | The write recipe and the command table |
| [7. Screen space](https://github.com/chrisuthe/7870-Projects/wiki/7-Screen-Space) | Why the bar is 227px and why you can't grow it |
| [8. Root](https://github.com/chrisuthe/7870-Projects/wiki/8-Root) | What it costs, what it buys |
| [9. Method and mistakes](https://github.com/chrisuthe/7870-Projects/wiki/9-Method-and-Mistakes) | How this was found, including the wrong turns |

### A gotcha that bites every long-running app

`com.syu.ms` force-stops 27 packages on sleep through a hidden `ActivityManager` API, skipping only
names that match a regex compiled from an asset inside its own APK. `com.syu.air` is on that list;
yours will not be. Any third-party app that must survive sleep has to deal with this — it is not a
climate-only concern.

### Repo layout

```
probe/      HU Probe — an Android app that reads and writes the climate bus
survey/     Car Survey — a guided capture app for other cars
scripts/    shell helpers for driving a unit over ADB
cellular/   modem findings and the cellular watchdog
sleep/      what the unit does when parked, and the knobs for running things then
data/       extracted constant tables
docs/       pointer to the wiki, which holds the write-up
```

The wiki is a git repo in its own right:

```bash
git clone https://github.com/chrisuthe/7870-Projects.wiki.git
```

### Quick start

```bash
# find the unit (wireless debugging must be on)
adb mdns services
adb connect <ip>:<port>

# build and install the probe
cd probe && ./build.sh

# watch the climate bus
adb logcat -s HUPROBE:V
```

See [probe/README.md](probe/README.md) for the app, and [scripts/README.md](scripts/README.md) for
the helpers.

## Scope and safety

This touches the climate control of a moving vehicle. Everything here was done on a **stationary,
parked car**. The probe app defaults to read-only; writes happen only when you explicitly send one.

Two commands are worth knowing before you experiment:

- `N=16` turns the climate system **off**. On a vehicle with no physical HVAC controls, that leaves
  no way to change anything until you turn it back on.
- `N=12` and `N=15` are macros that toggle into each other and force recirculation on and
  temperatures to a minimum sentinel. Messy to unwind.

## Privacy

Public here: source, docs, tooling, RE write-ups, surveys. Kept private, by design: decompiled
vendor code, vendor APKs, OTA payloads, boot/partition images, raw modem/kernel logs, and anything
carrying device or SIM identifiers. See [HIVE-MIND.md](HIVE-MIND.md) for the hard line.

## Licence

Apache 2.0. See [LICENSE](LICENSE). Credit for the root procedure referenced in
[wiki: Root](https://github.com/chrisuthe/7870-Projects/wiki/8-Root) belongs to the XDA and 4PDA
communities; it is linked, not reproduced.
