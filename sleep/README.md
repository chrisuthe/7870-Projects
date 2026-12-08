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
| **MAIN cmd 48** `{0}` off, `{1}` on, `{2}` toggle | "Sleep airplane": whether the radio goes off at sleep. Read back as MAIN code 76. Stored in the MCU config (slot 152), default from `ro.fyt.sleep_airplane`, else on. | Any app, through the toolkit bus | Code |
| **MAIN cmd 15** `{1}` sleep, `{0}` "outage" | The factory menu's **Sleep mode**: suspend at ACC off, or have the MCU cut power (cold boot every start). Sent to the MCU as option bit 6; read back as MAIN 38 (`U_MCU_POWER_OPTION`). | Any app; the factory menu (`3368`) | Code |
| `persist.lsec.cleanup_when_sleep=false` | Skips the kill sweep entirely. | Root | Code |
| Package name matching `protected_app.txt` | Skips that one app in the sweep (`com.android.*`). | No root | **Verified** (wk2-climate) |
| A HOME activity in the app | Skips that one app in the sweep. | No root | Untested |
| LSPosed hook in `com.syu.ms` (SyuBridge) | Anything above, plus delaying or vetoing the handshake. | Root + LSPosed | Untested |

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
(`tx`). That's the tool for the open questions below. Note: the SyuBridge source in `fyt-vendor`, `fyt-vendor-dsp-app`
and the public `fyt-vendor-dsp` is the early raw-frame bridge. The version the dash cam talks to (`REVERSE`,
`REVERSE_SHOWN`) is not committed in any of those repos.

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

## Still open

- **What the MCU does if `com.syu.ms` never acks `0x89 0x53`.** It may keep asking, or cut power after a timeout. That
  decides whether an LSPosed hook can hold the unit awake for a parked job. To find out with SyuBridge: park, let `rx`
  catch the `89 53` frames, and on a bench unit withhold the ack.
- **Where the 5-minute grace lives.** It is not in `com.syu.ms`, so it's likely an MCU setting. No command for it found
  yet.
- Whether an **RTC alarm** wakes the unit from this sleep.
- The battery cost of keeping the radio registered overnight.
- Whether the HOME-activity exemption works without making Android ask which launcher to use.
