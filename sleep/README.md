# Sleep: what the head unit does when the truck is parked, and the controls

How the unit goes from "ignition off" to suspended, what it switches off on the way, and the controls that exist for
running something while the truck is parked. It brings together the cellular work ([../cellular/](../cellular/README.md):
the modem can wake the unit, and an SMS could too) and the dash cam work (SyuBridge, an LSPosed hook inside
`com.syu.ms`).

Sources: the decompiled `com.syu.ms` and `com.android.settings` (private, `fyt-vendor`), and the unit's own logs from
2026-12-07 (private, `7870-cellular-debug`). Wiki page 13 ("Installing a bar replacement") already covers the app kill
and its timing from the climate bar's side. This page adds the MCU handshake, the radio switch-off and the knobs.
**Verified** means seen in the unit's logs. **Code** means read in the decompiled source but not exercised.
**Untested** means it is an idea.

## The short version

Android never decides to sleep on this unit. The **vehicle MCU** (the N32 on `ttyS2`) decides, and `com.syu.ms` follows
its lead:

```
ACC off ──(MCU waits 5 min)──► 0x89 0x53 ×5 ──► 0x89 0x54 ──► 0x89 0x55 ──► kill apps ──► goToSleep
                                 │                                            │
                                 ├─ 3rd: LCD off, "sleep in", airplane ON      └─ every 51st sleep: reboot instead
                                 └─ Wi-Fi off, then ack
ACC on ──► MCU presses the power key ──► wake ──► "sleep out", airplane OFF, Wi-Fi back
```

The cellular radio goes off at sleep because of **one vendor setting, "sleep airplane"**. It is on by default and
can be switched off from an ordinary app over the toolkit bus (MAIN command 48). As long as it is on, no SMS reaches the
parked unit.

The MCU also enforces the sleep. If the processor refuses `0x55` (a SyuBridge hold), or agrees but keeps waking (radio
left on), the MCU **cuts power** after one to two minutes. See [test 1](#test-1-radio-left-on-while-parked-2026-12-08)
and [the hold, tried on 12-07](#the-hold-tried-on-12-07).

## The sequence, verified on the truck

From `com.syu.ms`'s own log lines on 2026-12-07 (two parking cycles, same timing both times):

| Time | Log (tag) | What it means |
|---|---|---|
| 13:27:53 | `accOn … sMcuOn : 1  sAccOn : 0` (Qin) | Ignition off. MAIN `U_ACC_ON` (50) → 0. The screen stays on. |
| 13:32:53 | `0x89 0x53 STEP2` (sleep) | **5 min 0 s later** the MCU starts asking to sleep, once a second. |
| 13:32:55 | `armSleepWakeup : 0` (Qin) | On the 3rd request: "sleep in". |
| 13:32:55 | `sleepAirplane:true` → `airPlaneMode value：1` (wake) | **Airplane mode on.** This is what turns the radio off. |
| 13:32:57 | `0x89 0x53 REVEIVER MCU` (sleep) | On the 5th request, with Wi-Fi off, `com.syu.ms` acks. |
| 13:32:57 | `0x89 0x54 STEP3` (sleep) | The MCU answers 26 ms later. `com.syu.ms` acks again. |
| 13:33:00 | `0x89 0x55 canSleep = true` (sleep) | 3 s later: the final step. |
| 13:33:01 | `gotoSleep 01` / `gotoSleep 02` (sleep) | Kill sweep, then `PowerManager.goToSleep`. |
| 14:46:28 | `accOn … sAccOn : 1`, `armSleepWakeup : 1`, `airPlaneMode value：0` | Ignition on: wake, "sleep out", airplane off. |

The kernel side (from [modem-wake.md](../cellular/modem-wake.md)) agrees: the morning wake was the power key, which is
how the MCU wakes the application processor.

## What each step does (code)

The handler is the `0x89` case of the MCU frame parser in `com.syu.ms` (`z.i.j`). Each reply goes back to the MCU
through `z.k.s(…)`, the same sender SyuBridge calls.

**`0x89 0x53` (request to sleep), repeated about once a second until acked:**

- Sets `sys.fyt.sleeping=1` and publishes MAIN code 103 = 1.
- If `sys.sleeptimes` (sleeps since boot) is over the limit, it **reboots instead** (`PowerManager.reboot`). The limit is
  50 by default; two hardware profiles lower it to 20. `sys.*` clears at boot, so this is "every 51st sleep without a
  reboot". Not seen in the logs yet. `getprop sys.sleeptimes` shows the count.
- On the 3rd request: may cut the LCD (it depends on the `ro.fyt.cutacc_lcdc` setting), and calls `armSleepWakeup(0)`. That
  broadcasts `android.intent.action.ACTION_MT_COMMAND_SLEEP_IN`, sets `sys.sleep=1` and publishes MAIN 43 (`U_ARM_SLEEP_WAKEUP`)
  = 0. A listener on that change turns **airplane mode on, if "sleep airplane" is set** (`Chip`, tag `wake`).
- Turns **Wi-Fi off** (it records that it did, so it can turn it back on at wake). It acks with `1, 0xAA, 0x5F` only
  after the 5th request, and only with Wi-Fi off.

**`0x89 0x54`:** acks with `1, 0xAA, 0x61`.

**`0x89 0x55` (final):** if `canSleep` holds, acks with `1, 0xAA, 0x62`, increments `sys.sleeptimes`, sets the amp,
runs the **kill sweep**, calls the hidden **`PowerManager.goToSleep`**, and clears `sys.fyt.sleeping`. On this platform
`canSleep` is just `sys.boot_completed=1`. The `sys.canSleep` property only matters on the RK PX3 and SOFIA platforms.

The platform comes from `ro.fyt.platform` = `6318`, which `com.syu.ms` maps to platform type 11 (`g.m`, built on
`Chip`). Several code paths differ by platform, so check this before you trust a path you found elsewhere in the
decompile.

### The kill sweep

Covered on wiki page 13. Some details that page does not have:

- It is gated on **`persist.lsec.cleanup_when_sleep`** (default true). Setting it false should skip the sweep entirely.
  The gate is only read when `com.syu.ms` has loaded its audio-chip module object, which is the normal case. It is a `persist.` property, so it needs root or uid 1000 to set.
- Besides `protected_app.txt`, the sweep skips **every package with a HOME activity** (an activity with an intent
  filter for `MAIN` + `HOME` + `DEFAULT`), not only the current launcher. It also skips wallpaper services, input
  methods and the embedded launcher (`persist.launcher.embedded_pkg` or `persist.launcher.packagename`). Untested as an
  escape: a second HOME app may make Android ask which launcher to use.
- How `protected_app.txt` is matched: a plain line is an exact package (`^pkg$` or `^pkg:`). A line that starts with
  `%` is a raw regex, searched anywhere in the name. That's why `com.android.wk2climate` is skipped.
- A force-stop also **cancels the app's alarms and jobs**. An app that gets swept cannot schedule its own wake for
  later. Surviving the sweep comes first for any timed action while parked.

## The controls

| Control | What it changes | Access | Status |
|---|---|---|---|
| **MAIN cmd 48** `{0}` off, `{1}` on, `{2}` toggle | "Sleep airplane": whether the radio goes off at sleep. Read back as MAIN code 76. Stored in `com.syu.ms`'s SharedPreferences (slot 152), default from `ro.fyt.sleep_airplane`, else on. | Any app, through the toolkit bus | **Verified**: switches at once and survives a power cut. **But see test 1: do not leave it off.** |
| **MAIN cmd 15** `{1}` sleep, `{0}` "outage" | The factory menu's **Sleep mode**: suspend at ACC off, or have the MCU cut power (cold boot every start). Sent to the MCU as option bit 6; read back as MAIN 38 (`U_MCU_POWER_OPTION`). | Any app; the factory menu (`3368`) | Code |
| `persist.lsec.cleanup_when_sleep=false` | Skips the kill sweep entirely. | Root | Code |
| Package name matching `protected_app.txt` | Skips that one app in the sweep (`com.android.*`). | No root | **Verified** (wk2-climate) |
| A HOME activity in the app | Skips that one app in the sweep. | No root | Untested |
| LSPosed hook in `com.syu.ms` (SyuBridge) | Anything above, plus delaying or vetoing the handshake. | Root + LSPosed | **Tried 12-07**: vetoing the last step gets the unit about 1 minute before the MCU cuts power. See [SyuBridge](#syubridge-the-build-on-the-unit). |

### Events an app can listen for

- **MAIN 50 `U_ACC_ON`** over the toolkit bus, or the broadcast with action `com.syu.ms` and int extra `cmd.acc`. This
  is the 5-minute warning.
- **MAIN 43 `U_ARM_SLEEP_WAKEUP`** (0 at sleep, 1 at wake), or the broadcasts
  `android.intent.action.ACTION_MT_COMMAND_SLEEP_IN` / `_SLEEP_OUT`, or the property `sys.sleep`. This arrives about
  6 s before suspend.
- **MAIN 103** and `sys.fyt.sleeping`: 1 while the handshake runs.

The broadcasts are implicit, so on Android 13 only a receiver registered at runtime gets them, not one in the manifest.

## The vendor DVR precedent

The vendor also had to solve this, for its own DVR app. On the SOFIA platform's sleep path, airplane mode is **not**
turned on at sleep when `sys.fyt.dvr` is true and a SIM is present. The design intent: a parked DVR keeps its cellular
link. That branch is not on this unit's platform. Here the same thing is the "sleep airplane" setting (MAIN 48). The
vendor's own `com.syu.dvr` is also in `protected_app.txt`, so its process survives the sweep.

Our dash cam has no sleep handling yet: it records in a foreground service while the unit is awake. A foreground
service does not survive the sweep (wiki page 13). What it brings is **SyuBridge**. It runs inside `com.syu.ms`,
already records every raw MCU frame (`z.i.b`) into the ring its `rx` command returns, and can send frames to the MCU
(`tx`). That's the tool for the open questions below. The build on the unit does a lot more than any committed copy:
see [SyuBridge](#syubridge-the-build-on-the-unit).

## What this means for running things while parked

Today, after the truck is parked: from minute 0 to 5 everything runs. Then the radio and Wi-Fi go off, most apps are
force-stopped, and the unit suspends. Only the modem's mailbox (SIM events) and the MCU's power key wake it after that.

An SMS-triggered action needs all four of these:

1. **The radio on during sleep:** MAIN cmd 48 `{0}`. Cost: the modem stays registered, so paging and cell changes can
   wake the unit more often, and the idle draw goes up. Not measured.
2. **The listener survives the sweep:** a protected package name, `cleanup_when_sleep=false`, or SyuBridge.
3. **The listener takes its own wake lock** within about 3 s of `SMS_RECEIVED` (see
   [modem-wake.md](../cellular/modem-wake.md)).
4. **It works without Wi-Fi,** or turns Wi-Fi on itself: the handshake turns Wi-Fi off whatever the airplane setting.

Timed actions (an alarm every N hours) need 2. They also need the RTC alarm to wake the unit from this sleep, which has
not been tested.

## The parked test app

[`sleeptest/`](sleeptest/) is a small app for testing all of this on the truck: `com.android.wk2sleeptest`. The
package name gets it past the kill sweep. It:

- holds the unit awake on any incoming SMS: 30 s, or `hold N` seconds for a text containing `hold N` (up to 900).
  It logs a tick every 5 s and makes one HTTPS connectivity check (`generate_204`);
- keeps an exact `RTC_WAKEUP` alarm chain (every 15 min by default). Each alarm logs how late it was, holds for 10 s
  and checks the network;
- logs MAIN codes 2, 3, 38, 43, 50, 76 and 103, the vendor sleep and ACC broadcasts, screen and airplane mode changes,
  and boots. A boot in the middle of a test means a reboot or a power cut;
- sends MAIN cmd 48 on request, from adb.

Each log line has `el` (`elapsedRealtime`) and `slept` (total time suspended since boot). If `slept` grew between two
lines, the unit was asleep in between. The log never records the sender or the text of an SMS.

```sh
cd sleep/sleeptest
./build.sh
./st.sh setup     # install, grant RECEIVE_SMS, start, sleep airplane off, RTC every 15 min
./st.sh status    # the last log lines and the unit's state
./st.sh log       # pull the whole log (git-ignored)
./st.sh restore   # sleep airplane back on, RTC off, app stopped
```

`st.sh` refuses any device whose `ro.fyt.platform` is not `6318`. Other Android devices share the LAN.

## Test 1: radio left on while parked (2026-12-08)

Sleep airplane off (MAIN cmd 48 `{0}`), RTC alarm every 15 min, truck parked about 35 min, three texts sent while it
was parked. Sources: the test app's log, and the ylog kernel and Android logs of the boot (private).

| Time | What happened |
|---|---|
| 10:58:13 | ACC off. |
| 11:03:12 – 11:03:21 | The handshake as mapped above (`sleeping` ×5, `SLEEP_IN`, screen off). **No airplane mode**: cmd 48 worked. |
| 11:03:21 – 11:05:17 | The unit **never stayed asleep**: 46 suspend attempts in 2 min, each suspend about 2 s. Wake reasons: the RTC (`sc27xx-rtc`) 15 times, the modem mailbox 3 times. 11 attempts aborted on `25220000.sipa` (the modem's IP data path), and 16 times `alarmtimer` refused to suspend (a kernel alarm due within 2 s). Every Android alarm set in this window was the non-waking type, so no app asked for these wakes. Network traffic kept running: the vendor GNSS assist service, Home Assistant, Google services. |
| 11:05:17 | Resume from suspend. |
| **11:05:19** | **Power cut.** The logs stop in the middle of a line. |
| 11:32:52 | Truck started: **cold boot** (ylog: boot clock at the epoch, `unknow_reboot`). |
| 11:33:18 | All three texts arrive at once, 26 s after boot. The network had held them. The holds ran, the network check passed, and `sleep_airplane` still read 0. |

For comparison, the 12-07 parking with airplane mode **on**: 3 suspend attempts, then **one 73-minute suspend** until
the power key.

What follows:

- **With the radio on, the unit does not stay asleep, and about 2 minutes after the handshake it loses power.** The
  likely cause is the MCU cutting power because the processor did not settle into suspend. That is inferred from one
  run: the MCU side was not observed.
- **The MCU did not ask again.** After `0x55` and `gotoSleep` at 11:03:20, `com.syu.ms` logged no further `0x89`
  frames, although the processor woke 46 times. It gave no warning before the cut either. In the other direction,
  `com.syu.ms` kept talking to the MCU on every brief wake: clock sync, and its CPU temperature report (`1, 125, °C`,
  for fan control, every few seconds while awake). So for 2 minutes after "going to sleep", the processor kept sending
  frames. SyuBridge's power log (below) has both directions up to 11:05:18.7, 0.6 s before the cut:
  - **From the MCU: nothing.** Before the sleep it sent three status frames (`17 00`, `00 20`, `D1 xx`) every 11 s.
    The last frame from it is `89 55` at 11:03:19.6. Its regular frames stopped too.
  - **To the MCU: about 150 frames** in the 2 minutes: the clock every second (73), the temperature report (31),
    `1, 0, 208` (11), `1, 170, 85` every 10–15 s (10), two CAN-box frames (10 each) and 2 time syncs. These are the same
    frames as when the unit is awake.

  So after agreeing to sleep, the processor kept talking to an MCU that had gone quiet. Whether that traffic is what
  the MCU reacts to is not known.
- **SMS wake and RTC wake were not tested.** The unit was off, not asleep, when the texts and the 11:10 alarm came.
- So "radio on while parked" is not usable as it is. Sleep airplane was put back on straight after the test. Before
  trying again, the background traffic has to go, or the MCU's tolerance has to be known.

## SyuBridge: the build on the unit

SyuBridge is our LSPosed module that runs inside `com.syu.ms` (package `com.chrisuthe.syubridge`). The build on the
unit is version 0.1, last updated **2026-12-07 13:00**. Its source is **not committed anywhere**: the copies in
`fyt-vendor`, `fyt-vendor-dsp-app` and the public `fyt-vendor-dsp` are the early 169-line raw-frame bridge, and no
other project on this machine has it. What follows was read from the installed APK (`dexdump`) and from its logs.

**Recover the source into a repo before anything else.** If the unit is reset, this is the only copy, and the dash cam
depends on it.

### What it hooks

| Hook in `com.syu.ms` | What it does |
|---|---|
| `z.i.b(byte[])` | Every frame from the MCU: kept in a ring for `rx`, and the interesting ones logged as `MCU_RX`. |
| `k0.ec.U2(byte[], int, int)` | CAN-box frames. |
| `u0.d.C(int)` | Reverse gear changes: sends `com.chrisuthe.dashcam.REVERSE` to the dash cam, which answers `REVERSE_SHOWN`. If the dash cam's view isn't confirmed, it turns the stock reverse view (`persist.syu.backui3rd`) back on. |
| `u0.d.m0(String, boolean)` | Blocks `com.syu.ms` from re-enabling `com.syu.doublecamera` while the stock view is off. |
| `z.i.j` (the sleep handshake) | Logs each step: `controller sleep step 0x53`. Logging only. |
| `a.i.f` (Wi-Fi off) | Logs `wifi-off requested` with the caller. **During a hold, skips it**: Wi-Fi stays on. |
| `o1.r0.l` (the final "can sleep" check) | Logs `final sleep check`. **During a hold, returns false**: no kill sweep, no `goToSleep`, no ack. |
| `o1.r0.b` | Logged only. |
| `z.k.s(int...)` | Resolved, not hooked: the sender for `tx`. |

It also watches Wi-Fi state, logs every frame `com.syu.ms` sends to the MCU (`MCU_TX`), and on ACC off starts a logcat
capture (`keyoff_<MMDD_HHMMSS>.log`).

### Its server

On `127.0.0.1:7870`, inside the unit. Commands: `ping`, `rx` (recent MCU frames), `pwr` and `pwrlog` (the power log),
`volt` (battery voltage), `hold [seconds]`, `cap on|off` (the logcat capture), `tx <b0> <b1> ...` (send a frame to the
MCU).

### Files

In `/data/data/com.syu.ms/files/` (root to read):

- `syubridge_pwr.log` and `.log.1`, about 256 KB each, rotated: ACC, sleep steps, hold decisions, Wi-Fi, `MCU_RX`,
  `MCU_TX`. **The most useful record of a parked run we have.** It survives a power cut up to about the last second.
- `syubridge_hold`: the armed hold in seconds. Kept across boots.
- `keyoff_<MMDD_HHMMSS>.log`: the logcat capture from each ACC off, about 5–8 MB each.

### The sleep hold

`hold 600` arms a 600-second hold, saved to `syubridge_hold`. `hold 0` clears it. At each hooked step, the hold is
active if:

- a hold is armed;
- the battery reads 11.8 V or more (below that it logs `No hold: battery … V` and lets the unit sleep);
- less than the armed time has passed since the first sleep request.

The time limit is measured from the first `0x53`, and the hold stays armed for later parkings until cleared.

### The hold, tried on 12-07

On 12-07 a 600 s hold was armed (`hold 600` at 11:47), the truck was parked at 12:14, and the power log recorded this:

| Time | What happened |
|---|---|
| 12:19:20 | The handshake starts: `0x53`. Wi-Fi off is skipped (`Holding sleep at wifi-off, 600 s left`). The `0x53` acks still go out, so the MCU moves on. |
| 12:19:24 | `0x54`. |
| 12:19:27 | `0x55`. The final check returns false: `Holding sleep at final check, 592 s left`. Nothing is acked. |
| 12:19:27 – 12:20:21 | **The MCU repeats `0x55` every 3 s**: 19 times. |
| ~12:20:22 | **The log stops.** The next entry is `com.syu.ms` starting fresh (`Sleep hold restored`): the unit had gone down. |

So the MCU's answer to an unacked `0x55` is to ask every 3 s, then cut power about **55 s** later (about 1 min after
the first `0x53`). A hold buys about a minute, not ten. The hold was cleared at 12:54.

With test 1 this gives two cases where the MCU cut power, and one where it didn't:

| Case | What the processor did after `0x55` | Result |
|---|---|---|
| 12-07, airplane on (the baseline above) | Acked, suspended and stayed suspended | One 73-minute suspend, woke on the key |
| 12-07 12:19, hold | Never acked, stayed awake | Power cut after ~55 s |
| 12-08 11:03, radio on | Acked, suspended, but woke 46 times and kept sending frames | Power cut after ~2 min |

The MCU seems to want the processor asleep and quiet within a minute or two of `0x55`. What it actually measures (UART
traffic, a sleep-status pin, or a plain timer that a real suspend stops) is not known. Its firmware would say; see
below.

## The MCU firmware

The question: can we read the MCU's code to see what makes it cut power? **Not its source.** It is the vendor's
closed firmware. MAIN 34 (`U_MCU_VER`) reports `2025.06.18 10:19:25 AYI_53_L7870_N32P48F64_3G_E60_V:1.0`: a Nations N32
part (Nations' N32 chips are Arm Cortex-M). No source has been published for it.

**The binary isn't here either:**

- The unit has no MCU image. A root search of the whole file system found no `/system/mcu`, `/oem/mcu` or similar,
  only `/system/bin/mcu_command`.
- The OTA (`fyt-vendor/6318_1.zip`) is an A/B `payload.bin` of the Android partitions, with no separate MCU file.

**Where an image would come from.** The vendor's own code shows how MCU updates work:

- The factory settings code looks for `/system/mcu/McuUpdateAll.bin` or `McuUpdateAllM32.bin` (or under `/oem/mcu`).
- `com.syu.ms` has a message for an incomplete MCU program: reflash with an `Stm32.bin` file.
- The updater reads update packages from `/sdcard/lsec_update`.
- `mcu_command` (11 KB) opens `/dev/ttyS2` and, by its strings, sends "update info" at 38400 baud: switching the MCU to
  its loader.

So MCU images come in separate vendor update packages, not in the Android OTA.

**Ways to see the firmware, best first:**

1. **Get an MCU update file** for this exact version (`AYI_53_L7870_N32P48F64`) from the seller or the vendor, then
   disassemble it in Ghidra as Cortex-M. It may be encrypted or packed for the loader. **Do not flash anything.**
2. **Read the flash over SWD**: open the unit, find the pads, use a debug probe. N32 parts usually ship with read
   protection on, which blocks this and can't be lifted without erasing the chip.
3. **Black box, from the processor side**: what we already do. SyuBridge sees every frame both ways. More parked runs
   under control (a hold with Wi-Fi off, a suspend with the temperature and clock frames stopped) can narrow down what
   the MCU watches without its code.

For the sleep question, 3 is the practical path. 1 is worth asking the seller for.

## Still open

- **What the MCU watches** before it cuts power (see [the hold, tried on 12-07](#the-hold-tried-on-12-07)): UART
  traffic from the processor, a sleep-status line, or a timer. That decides whether anything can keep the unit awake
  past a minute after `0x55`.
- **Recover the SyuBridge source** into a repo.
- **Where the 5-minute grace lives.** It is not in `com.syu.ms`, so it's likely an MCU setting. No command for it found
  yet.
- **Why the MCU cut power** 2 minutes into the radio-on sleep, and what it watches: the processor's suspend state, a
  time limit, or something else. Also what was programming the RTC every 2 s (an `alarmtimer` user below Android's
  AlarmManager).
- Whether an **RTC alarm** wakes the unit from a normal sleep (airplane on), and how long the unit may stay awake after
  one before the MCU cuts power.
- Whether SMS still arrives with the radio on but **mobile data off**. That would remove the `sipa` data wakes.
- Whether the HOME-activity exemption works without making Android ask which launcher to use.
