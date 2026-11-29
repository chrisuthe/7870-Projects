# Car Survey: a guided capture app for someone else's car

**Status:** approved 2026-11-28.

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
- As generic as it can be while still answering this tester's email (owner,
  2026-11-28). Everything specific to a car lives in a **car profile** (below);
  adding a car means adding a profile, not changing the app.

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
- Box frame type `0x08` carries a phone number on both `k0.jc` and `k0.y`
  (published as code 115). `k0.jc` publishes one more string, code 202.
- Registering the same callback and code twice is harmless: the service keeps one
  entry per callback with a bit per code (`o1.y.m`).
- A CAN id change is handled inside the running service (`rt.K`): no restart or
  reboot. It **resets every module-7 value below 1000 to 0**, so a 0 does not mean
  the car reported 0.
- Raw bytes arrive on 1019 in two shapes, depending on the MCU path: chunks of
  `2E type len payload ck` (seen on the WK2), or one whole message starting at the
  type byte, `type len payload`, with bytes as signed ints and no checksum. A third
  MCU message publishes raw bytes on code 1052.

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
- Signed by GitHub Actions with a key of its own (0.1.0 still had the machine's
  debug key). A local build has the machine's debug key.
- **Out:** a GitHub pre-release on 7870-Projects, tag `survey-v0.1.0`. Publishing
  waits for the owner's go-ahead.
- **Back:** the tester puts the files on a file-sharing service and sends the
  owner the link privately. Size is therefore not a constraint. The app says not
  to attach them to a public GitHub issue.
- A GitHub Actions workflow runs the `:core` tests and assembles the APK when
  `survey/**` changes.

## Car profiles

Compiled-in data, never read from a file or the network, so nobody can add a
command without a code change and a review. A profile holds: a name; the CAN ids it
may press buttons on; the module-7 command code; the touch tests (index, expected
code, direction, undo index); the live-signal limits; the codes that stop testing;
the sentinel values; the confirmations to ask for; and the CAN settings to suggest
as runs. A command code must be below 1000 and may not be 6.

The first and only profile is **Cadillac CTS (BNR)**: ids 1507707 and 1573243,
command code 10, and the values in *Touch tests* below. It suggests the runs CTS_L,
CTS_H and XP. A car with no profile gets every capture, with no touch tests.

## Parts

- **VendorBus** (app): binds, registers, delivers `(module, code, ints, floats,
  strings)`. Its only write is a press or release produced by SendGate. Rebinds
  on disconnect.
- **SendGate** (core): the only thing that can produce a command. Input: what the
  app knows (id, connection, motion, confirmations, last press). Output: an
  allowed press or a reason. A refusal by a live signal names it. VendorBus accepts
  only the gate's own type, so there is no raw `cmd` in the app.
- **Recorder** (app, with core encoding): a foreground service that owns
  VendorBus and appends every event to disk, flushed at least every 2 s. It also
  records between steps, so it keeps going while the tester changes the CAN
  setting in another app. Connection changes and the app's own problems are recorded
  into the files too.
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
on. Never bound: 2 BT, 3 DVD, 5 IPOD, 9 DVR, 10 STEER, 14 CanUp, and everything
else. Whenever code 1000 reports an id different from the last one, **including the first
report of a connection**, every module-7 code except 1000, 1019 and 1052 is registered
again with the same callback, to get a fresh snapshot: values that came before the id
are forgotten, and a forgotten value cannot veto a press. 1019 and 1052 are registered
once per connection. Registration is paced at 100
codes per 100 ms.

A value counts as **live** only once it has changed, or arrived non-zero, since the
last id change or connection.

**When it records.** A recording starts when the tester starts a section and ends
when they finish or stop it, so it covers going to the CAN settings and back. It
stops by itself after 30 minutes without a tap. It does not resume by itself after
the unit sleeps: Home offers RESUME. Ordinary driving is never recorded.

## Privacy filter (core, applied before anything is written)

- Before a run, the screen asks the tester to turn Bluetooth off on their phone.
- Module 7 codes 115 and 202: dropped. Strings are written only for MAIN 34 (the MCU
  version) and module 7 code 1005 (the box version). Every other string on every module
  becomes `<string N chars>`.
- Module-7 codes of 1000 and up, other than 1019 and 1052, with more than 4 values have
  them masked on every id: some carry raw bytes. Events for a module or code that is
  not in the registration table are dropped.
- Raw bytes (1019 and 1052) are parsed into frames before anything is written:
  first as `2E type len payload ck` with the checksum verified (wiki page 15),
  reassembling across chunks. A chunk that does not start with or continue such a
  frame is accepted as `type len payload` only if `len` is at least 1 and matches its length exactly.
  The shape is decided per id and per connection, by whichever comes first: 3 frames
  with a good checksum, or 8 exact `type len payload` chunks; until then frames are held
  in memory, at most 64 KB, and keep the time they arrived. Bytes that fit neither are
  counted, with a histogram of leading bytes, and not written. Whatever the shape, the
  number of chunks and bytes, and histograms of chunk sizes and first bytes, are written
  at the end of a section.
- **Known handlers** (bases 379 and 25): frames are written whole, except type
  `0x08` and `0x64` (code 202's text), which keep type and length only. Type `0x30`
  (box version) is kept whole on these handlers even though it is text.
- The id counts only once it was reported in the current connection. Until then everything
  is treated as another id, and the tick below has no effect.
- **Any other id:** only frame type, length, count and whether the payload changed
  are written, and value codes with more than 4 ints have their values masked. A
  tick shown before a run's first step (and again after a resume), off by default, says "include full raw data for this
  setting; it could contain phone or media text" and writes frames whole except
  `0x08`.
- In every other case, a payload with 8 or more consecutive printable ASCII or UTF-16
  characters keeps type and length only.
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

First launch explains what the app does and does not do, asks for each optional
permission with its reason, and asks which car it is: one entry per profile, or
"Another car". Home lists the sections, each with its finished steps ticked, in any
order: the runs, `Audio`, `Radio`, `Drive`, `Apps and restarts`, `Notes`, `EXPORT`.
The runs are `Current setting`, then the ones the chosen profile suggests, then any
the tester adds with ADD ANOTHER CAN SETTING (they type its name as the unit shows it).
`Current setting` is suggested first.

A run starts by showing the live CAN id. Every other run first asks the tester to write
down or photograph the current entry, then to choose the named entry in the head
unit's own CAN settings and come back. The app goes on as soon as code 1000 is the
expected id, including when it already is. If it is another id, the app says so,
records what it is, and offers to carry on read-only.

Ids of 0 or below are ignored everywhere. The **original id** is the first one ever seen after install, kept across restarts.
The end of every run but `Current setting`, and EXPORT, ask them to put the original entry back and check
that code 1000 matches it.

A suggested run names the ids or the base it expects (XP: base 25). Added runs expect
nothing. Whatever the run, touch tests are offered only when the live id belongs to a
profile.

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
- **Gate, checked at the tap and again in the sender** (all times are
  `elapsedRealtime`; the unit's clock jumps at boot):
  - connected, and the id reported in this connection is exactly one of the profile's;
  - a six-part confirmation: in Park with the brake on; engine running; climate on;
    AUTO off, set with the car's own button; fan in the middle of its range;
    temperature in the middle of its range. Given within 10 minutes, and since the
    last id change or disconnect. AUTO, fan and temperature are there so that a fan
    press cannot drop AUTO or switch the climate off;
  - live signals can only veto: code 49 (AUTO) is 0; 21 (fan) is 2 to 5; 27 is 180
    to 280 and not a sentinel; 10 (power) is 1. A signal that is not live does not
    veto, since a box with no feedback may still take commands;
  - GPS speed below 3 mph if there is a fix under 5 s old, and 1031 below 5 if live;
  - 2 s since the last press; no press open; not locked out; N in the table.
- **Release guarantee.** Press and release go out in order from one dedicated
  thread that does not depend on the screen:
  1. A journal line (N, id, boot count, time) is synced to disk.
  2. The gate is asked once more, and the press is sent as a blocking call, unless there
     was any connect, disconnect or id change since it was accepted, or shutdown began.
  3. 100 ms after it returns or throws, the release is sent. A release that throws
     is retried every 100 ms for 2 s.
  4. If the press has not returned after 1 s, a second thread sends a release
     anyway, and step 3 still sends its own when the press returns, so the last
     message to the box is always a release.
  5. After a release returns without throwing, the journal line is closed and synced.
  A clean shutdown waits for this sequence to finish. Only one sequencer per journal may
  exist in the process, until a shutdown has confirmed that nothing of it can still send.
- **Recovery.** If a press is open (retries ran out, `com.syu.ms` died, or the
  process was killed), the release alone is sent as soon as there is a connection
  whose id equals the journal's. It skips the confirmation, motion and spacing
  checks and never expires, because a release of a button that is not held does
  nothing we know of, and a held button is worse. The service is sticky:
  a killed process restarts by itself to do this, and stops again when nothing is open.
  While a press is open, the app never shuts its sender down in a live process.
- **Lockout.** If the id differs, or 10 s after connecting the release has not gone
  out, nothing more is sent, touch tests are locked, and the screen says "switch
  the car off and on before continuing". Any of these clears it: the release goes
  out; the boot count changes; MAIN 50 goes 1 to 0 to 1 on one connection (a 0 straight
  after connecting may only be the service starting up); or the tester taps "I switched the
  car off and on".
  A signal that comes while a send is still running waits for it to end. If that send
  was a press that returned after the signal and no release went out, the signal is
  dropped and the lockout stays: the box may have taken the press after the power cycle.
- After a press: watch 5 s, show the signal before and after, and ask "Did the
  car actually change?" YES / NO / NOT SURE, because a box can echo a change the
  car never made. Offer UNDO if the signal moved or they said YES. Undo is the
  press in the table, and is not held to the 21 and 27 range vetoes, which the press
  being undone may itself have crossed. Every other gate condition applies.
- **Stop rule**, judged only in the 5 s after a press: code 10, 15, 16, 49 or 65
  changed; or 27 or 21 moved the wrong way between two non-sentinel values (an UNDO's
  right way is the opposite of its test's). A/C and
  recirculation have no wrong way. A stop ends touch tests for this run and says to
  use the car's own controls. One UNDO of that press is still offered, through the
  same gate (with the undo exception above), unless code 10 changed.
- After two tests in a row with no signal change and an answer of NO, offer to stop.

### Audio

First they say how it is wired, with NOT SURE always offered: factory Bose amp or
other; which RCA outputs are connected and to what; where the sub lead goes; whether
the sub plays from another source. The app plays short tones itself, starting quiet, with the level theirs to raise:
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

`FOREGROUND_SERVICE`, `POST_NOTIFICATIONS`, `ACCESS_FINE_LOCATION` with `ACCESS_COARSE_LOCATION` (Android 12 and later ignore a request for FINE alone; speed only,
optional), `PACKAGE_USAGE_STATS` (optional), `QUERY_ALL_PACKAGES` (to find `com.syu.*` and
`com.fyt.*` packages we do not know about; no other package name is recorded by it).
No INTERNET, RECORD_AUDIO, CAMERA, contacts or phone.

## Verification

- `:core` unit tests: the gate refuses every wrong id, unknown N, stale or missing
  confirmation, motion, veto signal, lockout and too-soon press; the last message is
  always a release when the press blocks, either call throws, or on shutdown; journal
  recovery and lockout, including an id change and a dead service; the stop rule; both
  raw frame shapes and every privacy rule; step resume.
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
