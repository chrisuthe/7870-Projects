# Car Survey: a guided capture app for someone else's car

**Status:** draft, awaiting the owner's approval.

"The owner" below is the repo owner. "The tester" is the person whose car it is.

## Intent

The tester has another FYT UIS7870 unit (first one: a 2011 Cadillac CTS-V,
Phoenix 10.4" 768x1024 portrait, Android 13, MCU
`AYI_53_L7870_N32P48F64_3G_E60_V1.0`) and asked for help with touch HVAC, CAN
data, TPMS, audio and stability. We cannot see the car. Car Survey is one APK
that walks the tester through every capture on screen, with no ADB, computer,
root or reflash, and leaves a file to send back. We use that file to find out
what their decoder box can do, and then to build an app that controls their
HVAC.

**Success:** from one returned file, without another message, we can answer:

1. Which canbus id, box version and vendor software they have, and how that
   differs from ours.
2. Which physical control changes which signal, under each CAN setting.
3. Whether a touch command moves the real HVAC, control by control.
4. Whether the box sends road speed, RPM, tyre values and a °F flag.
5. Which speaker or RCA output each channel, fade and balance setting reaches.
6. When apps closed or the unit restarted, if they grant usage access.

## Goals

- Usable by a careful non-developer sitting in the car. One instruction per
  screen, large targets, every step skippable, stop and resume at any point.
- Any screen size, portrait or landscape, 768x1024 first.
- As much data as possible from one sitting.
- Useful on other FYT cars too: everything except the touch tests is generic.

## Non-goals (pass 1)

- Controlling HVAC day to day. That is the app this capture lets us build.
- Touch tests on anything but the two ids below. XP stays read-only.
- Uploading anything, or reading the system log (needs ADB).
- OBD/Bluetooth adapters, root, changing any head unit setting.
- Settling blackout causes, a dead sub output that is wiring, or box firmware.

## Anti-goals (a failure even if it works)

- **Sending anything outside the allowlist.** In particular, `cmd(1000, ..)` on
  module 7 rewrites the head unit's CAN id (`k0.st` -> `rt.L`), and code 6, which
  our WK2 scripts send, is a different message on this handler. There is no
  free-form command, no broadcast receiver that can trigger a send, and no
  exported component other than the launcher activity.
- **Leaving a button held.** A press whose release never goes out.
- **Touching climate power, defrost, MAX A/C, AUTO, seats or airflow.**
- **Sending while moving, or on the wrong CAN id.**
- **Collecting private data** (see the privacy filter).
- **Losing a capture.** Killing the app at any moment loses at most 2 s.

## Evidence

From `com.syu.ms` and `com.syu.canbus` as pulled from our truck. SHA-256 of ours:

- `com.syu.ms`: `2171900b8fe50b4ce2598e06813d4b15c0f25fc24d9dc1770615fb4e1484d8f1`
- `com.syu.canbus`: `f4effc8672a23f18653c5167c27228ed693cf677aea2702c05f9eeccd7e87b63`
- `com.syu.air`: we no longer hold a copy.

Read from code unless marked. Nothing here has been tried on a CTS.

- IPC is as in `probe/` and the wiki (The IPC Framework): bind action
  `com.syu.ms.toolkit` in `com.syu.ms`; toolkit `getRemoteModule` = 1; module
  `cmd` = 1, `get` = 2, `register` = 3, `unregister` = 4; callback `update` = 1;
  register flag 1. One callback per module, held strongly. **Verified on the WK2.**
- Registering adds the client to a list and returns the current value. It sends
  nothing to the car. Registering module 7 code 1019 switches on publishing of
  raw frames, which we want.
- A module-7 registration below 1000 goes to the current car handler. The
  handlers of interest answer codes 0-206.
- Module 7 code 1000 is the CAN id: low 16 bits base, high 16 bits type. Code
  1005 is the box's version string. Both arrive in callbacks.
- `CAR_BNR_XP1_CTS_L` = 1507707 (base 379, type 23) and `CAR_BNR_XP1_CTS_H` =
  1573243 (base 379, type 24). Both use handler `k0.jc`, which tells the box the
  car at start (box frame `E2`, payload 16 or 17).
- **The touch command:** module 7 `cmd(10, {N, 1})`, then `cmd(10, {N, 0})`
  100 ms later. `k0.jc` turns these into box frames `E0 N 1` and `E0 N 0`. The
  `N` values used below agree across `k0.jc`'s own key handler (its A/C,
  temperature and fan keys), the vendor climate screen `YLAirControlAct_BNR`, and the
  `Car_0379_BNR_GM` table extracted from `com.syu.air`. Recirculation (25) is in
  the last two only; `k0.jc`'s key handler uses 34/35 for it.
- Signals on module 7 at base 379: 11 A/C, 12 recirculation, 21 fan, 27/28
  left/right temperature in tenths of °C (sentinels -1, -2, -3), 10 power, 16
  rear defrost, 65 and 15 front defrost, 1031 speed, 1032 RPM, 138-141 four one-byte
  values (tyre candidates). MAIN: 12 reverse, 40 outside temperature, 50 ignition.
  Units of 1031 are unverified.
- XP GM (base 25, `k0.y`) has no code 10 and no version frame, but publishes 37,
  a temperature unit flag. The vendor's XP climate screen sends code 1, which
  other vendor screens use for car *settings*. Hence read-only.
- Box frame type `0x08` carries a phone number on `k0.jc` (published as code 115).

## Approaches

1. **Extend `probe/`.** Fastest. Rejected: no tests, accepts any command over a
   broadcast, and its purpose is an engineer at a shell.
2. **A module in wk2-climate.** Tests and CI exist. Rejected: its bus layer knows
   only the Jeep signal set, and this is not a climate app.
3. **A new app in 7870-Projects, `survey/`** (chosen by the owner). Copies the
   probe's binder code, adds unit-tested send rules, plain Views.

## Build and delivery

- `survey/` is its own Gradle project with wrapper: Kotlin, plain Android Views,
  no third-party runtime dependencies. Versions as in wk2-climate (Gradle 9.1.0,
  AGP 9.0.1, JVM 17, compileSdk 36, minSdk 26, targetSdk 33).
- Two modules: `:core`, pure Kotlin/JVM with no Android imports (send rules, step
  model, privacy filter, log encoding, report), JUnit 4; and `:app`.
- applicationId `com.chrisuthe.carsurvey`, label "Car Survey". Not inside
  `com.android.*`: it does not need to outlive a head unit sleep.
- Signed with the machine's debug keystore, like the climate app's test builds.
- **Out:** a GitHub pre-release on 7870-Projects, tag `survey-v0.1.0`. Publishing
  waits for the owner's go-ahead.
- **Back:** the tester puts the files on a file-sharing service and sends the
  owner the link privately. Size is therefore not a constraint. The app says not
  to attach them to a public GitHub issue.
- A GitHub Actions workflow runs the `:core` tests and assembles the APK when
  `survey/**` changes.

## Parts

- **VendorBus** (app): binds, registers, delivers `(module, code, ints, floats,
  strings)`. Its only write is a press or release produced by SendGate. Rebinds
  on disconnect.
- **SendGate** (core): the only thing that can produce a command. Input: what the
  app knows (id, connection, motion, confirmations, last press). Output: an
  allowed press or a reason. VendorBus accepts only the gate's own type, so there
  is no raw `cmd` in the app.
- **Recorder** (app, with core encoding): a foreground service that owns
  VendorBus and appends every event to disk, flushed at least every 2 s. It also
  records between steps, so it keeps going while the tester changes the CAN
  setting in another app.
- **Steps** (core): the ordered steps of each run, and their results.
- **Screens** (app): one activity, one view per step.
- **Exporter** (app): builds the files to send back.
- **FakeBus** (debug source set only): a scripted BNR CTS, used when `com.syu.ms`
  is absent, so every screen can be run on an emulator. It answers presses, and
  can be told not to. The APK given to testers is the `release` build type
  (debug-signed), which has no FakeBus and says "this is not an FYT unit".

## What is registered

| Module | Codes |
|---|---|
| 0 MAIN | 1-57 except 28 (navigation app), 35 (MCU serial), 37, 49 (song title) |
| 1 RADIO | 0-60 |
| 4 SOUND | 1-120 except 82 (0, the spectrum, is never registered: it floods) |
| 7 CANBUS | 0-206 and 1000-1060 |
| 8 TPMS | 0-60 and 500 |
| 15 AMP | 0-60 |

Each registration has its own try/catch; a failure is recorded and the rest go
on. Never bound: 2 BT, 3 DVD, 5 IPOD, 9 DVR, 10 STEER, 14 CanUp, and everything else.
When code 1000 changes, the change is recorded and all module-7 codes are
registered again, because the handler was replaced. Registration is paced at 100
codes per 100 ms.

## Privacy filter (core, applied before anything is written)

- Module 7 codes 115 and 202: dropped. Every other module-7 string except 1005
  becomes `<string N chars>`. Radio strings (RDS text) likewise.
- Module 7 code 1019 raw chunks are reassembled into `2E type len payload ck`
  frames (wiki page 15) and written as frames. For type `0x08`, and for any frame
  whose payload has 8 or more consecutive printable ASCII characters, only type
  and length are written. Type `0x30`, the box version, is kept whole. Bytes that
  never form a valid frame are counted, not written. If nothing reassembles
  within 30 s, only counts and a histogram of leading bytes are written.
- GPS: speed and accuracy only. Coordinates, bearing and altitude are never
  written.
- No account, Wi-Fi, Bluetooth, contact, VIN or serial data is read. System
  properties: only names starting `ro.build.`, `ro.board.`, `ro.product.`,
  `ro.fyt.`, `ro.boot.verifiedbootstate`, `persist.fyt.`, `persist.syu.`,
  `persist.lsec.` or `sys.fyt.`, and never one with a dot- or
  underscore-separated word `serial`, `serialno`, `sn`, `imei`, `mac`, `addr`,
  `address`, `pass`, `password`, `key`, `token`, `wifi` or `bt`.
- Notes are free text. The screen asks them not to include names or addresses.

## Flow

Home lists the sections, each with its finished steps ticked, in any order:
`Run 1: current setting`, `Run 2: CTS_L`, `Run 3: CTS_H`, `Run 4: XP`, `Audio`,
`Radio`, `Drive`, `Apps and restarts`, `Notes`, `EXPORT`. Run 1 is suggested first.
First launch explains what the app does and does not do, then asks for each
optional permission with its reason.

A run starts by showing the live CAN id. Runs 2-4 first ask the tester to write
down or photograph the current entry, then to choose the named entry in the head
unit's own CAN settings and come back. The app waits for code 1000 to change. If
the id is not the expected one, it says so, records what it is, and offers to
carry on read-only. The end of runs 2-4 asks them to put the original entry back
and checks the id matches the one first seen.

Run 4 (XP) accepts any id with base 25, and any other id the tester says is the
XP entry they mean; they type its name as the unit shows it.

Every step writes START, the exact prompt shown, each tap, and END, so signals
can be matched to actions.

### Steps in a run

1. **Snapshot** (automatic, 20 s, hands off): everything the registrations
   return. Device details: build, display size and density, package versions,
   SHA-256 and version of every installed `com.syu.*` and `com.fyt.*` APK,
   filtered properties, camera ids and facing, audio output list and stream volumes.
2. **Physical climate buttons:** A/C, recirculation, AUTO, fan up, fan down,
   driver temp up and down, passenger temp up and down, each airflow mode, front
   defrost, rear defrost, sync, each heated and cooled seat button. "Press it once
   on the car", then which codes changed within 5 s, then "Did the head unit's
   climate display follow?" YES / NO / NOT SURE. NOT FITTED skips. The tester
   presses the car's own button; the app sends nothing.
3. **Temperature units:** read; they switch the car's own display between °F and
   °C; read; switch back; read. They also pick what the head unit's setting says.
4. **Climate off and on** with the physical control, 10 s each. They type what
   the head unit shows when off (the 31°F report).
5. **Doors, lights, reverse, rev:** each door; headlights on and off; reverse
   for 5 s with a foot on the brake, "Did the camera appear?"; back in Park, about
   2000 rpm for 10 s.
6. **Touch tests**, only if the gate allows.

### Touch tests

Order as listed. Each is offered once and can be repeated.

| Test | N | Code expected to change | Undo |
|---|---|---|---|
| Driver temp up | 3 | 27 | N=2 |
| Driver temp down | 2 | 27 | N=3 |
| Fan up | 10 | 21 | N=9 |
| Fan down | 9 | 21 | N=10 |
| A/C | 23 | 11 | N=23 |
| Recirculation | 25 | 12 | N=25 |

- One tap sends one press and its release. Nothing sends by itself (the one
  exception is the recovery release below), repeats on hold, or runs as a batch.
- **Gate, checked at the tap and again in the sender:**
  - connected, and the id reported in this connection is exactly 1507707 or 1573243;
  - a three-part confirmation (in Park with the brake on; engine running; climate
    on) given within 10 minutes, and since the last id change or disconnect;
  - GPS speed below 3 mph if there is a fix under 5 s old, and code 1031 below 5 if
    it has been reported in this run;
  - 2 s since the last press; no press open; N in the table.
- **Release guarantee:** the release is scheduled before the press is sent, on a
  dedicated thread that does not depend on the screen, and is sent even if the
  press threw. A release that throws is retried every 100 ms for 2 s. A clean
  shutdown sends a pending release first. A journal line is synced to disk before
  the press and after the release. If the app starts and finds an open press, it
  sends that release only (same N, value 0, and only if the id still matches) and
  records it; otherwise it sends nothing and shows "switch the car off and on before
  continuing".
- After a press: watch 5 s, show the signal before and after, and ask "Did the
  car actually change?" YES / NO / NOT SURE, because a box can echo a change the
  car never made. Offer UNDO if the signal moved or they said YES. Undo is the
  press in the table, through the same gate.
- If the expected code moves the wrong way, or code 10, 15, 16 or 65 changes,
  touch tests stop for this run and the screen says to use the car's own controls.
- After two tests in a row with no signal change and an answer of NO, offer to stop.

### Audio

The app plays short tones itself, starting quiet, with the level theirs to raise:
left only and right only at 400 Hz, and both at 40 Hz for the sub. They set fade
and balance on the head unit's own screen (centre, full front, full rear, full
left, full right) and tap where they heard it (FL FR RL RR SUB NONE). The app
sends no sound command. It records SOUND 8 and the rest. A screen first asks them to turn
the volume down.

### Radio

They tune a station they know, let it play 30 s, tap clear / weak / nothing, and
add a note. Registration only.

### Drive

For a passenger, about 5 minutes, recording only. One large STOP. GPS speed is
recorded alongside 1031, 1032, 138-141 and all frames. Touch tests cannot be
reached from here.

### Apps and restarts

With usage access (optional, granted in Android settings): the last 7 days of
`UsageEvents` (activity resumed, paused and stopped, screen, keyguard, startup,
shutdown), package name and time only. Package names that are not `com.syu.*`,
`com.fyt.*` or `com.android.*` become `app1`, `app2`, ... unless a second box, off by
default, is ticked. Also our own process exit reasons, boot time and uptime.

### Export

- `carsurvey-<yyyyMMdd-HHmm>.zip` in Downloads, with SHARE (any file-sharing app
  installed) and SAVE A COPY (Android's file picker, for a USB stick). Contents:
  `report.txt` (readable summary), `steps.jsonl`, `events.jsonl`, `device.json`,
  `usage.jsonl` if granted, `crash.txt` if any.
- Before saving, a screen lists what is inside and its size, and says to send the
  link privately.
- **Vendor APKs, off by default:** a tick per package adds the complete APK of
  `com.syu.ms`, `com.syu.canbus` or `com.syu.air`, offered only when its hash is not
  one of ours (air always counts as different), to a second file,
  `carsurvey-vendor-<date>.zip`. Around 100 MB or more; the screen checks free
  space and shows the size. It says these are the unit maker's files, used only
  to compare, and not to post them publicly. We do not publish them either.
- Recording stops adding raw frames at 500 MB, or when free space falls below 500
  MB. Steps and value changes always continue.
- Nothing is sent automatically. The app has no INTERNET permission.

## Permissions

`FOREGROUND_SERVICE`, `POST_NOTIFICATIONS`, `ACCESS_FINE_LOCATION` (speed only,
optional), `PACKAGE_USAGE_STATS` (optional). `<queries>` for the vendor packages.
No INTERNET, RECORD_AUDIO, CAMERA, contacts or phone.

## Verification

- `:core` unit tests: the gate refuses every wrong id, unknown N, stale or missing
  confirmation, motion, and too-soon press; the release always follows the press,
  including when either throws and on shutdown; journal recovery; every privacy filter rule;
  step resume.
- A build check: one place in the app sends `cmd`, and the merged manifest has no
  INTERNET permission and one exported component.
- Emulator at 768x1024, 1080x1920 and 1024x600 with FakeBus: every screen, kill
  and resume mid-step, and the exported zip opened and read back.
- Our truck, before anything goes to the tester: snapshot and recording against
  the real `com.syu.ms`, and the gate refusing touch tests there (id 2687350).
- The touch path itself cannot be tried before the CTS-V. The release notes say so.

## Left to the builder

Visual styling, file and class layout, exact wording, JSON field names, and
thread choices beyond the stated guarantees.
