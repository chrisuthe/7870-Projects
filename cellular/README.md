# Cellular: why the modem sometimes stays offline, and a watchdog

Field notes from chasing "no cellular after the truck starts, until a reboot (sometimes several)". The unit is a UIS7870
head unit on Android 13 with Magisk root, modem firmware `5G_MODEM_V2_23A_W25.24.1`, and one SIM in slot index 1 (slot 0
empty, DSDS). The raw radio, kernel and modem logs carry device and SIM identifiers, so they stay private
(`7870-cellular-debug` in the [registry](../projects.yaml)). This page is the shareable summary.

There turned out to be **two different failures**, and from the driver's seat they look the same.

## Failure 1: the modem camps on the wrong network after boot

Where the home carrier has only one weak cell (about −116 dBm here), the modem's initial search at boot sometimes misses
it. It then camps in limited service on a stronger cell of another carrier (AT&T, Verizon, FirstNet were all seen). From
there it only runs a slow background search for the home network: one failed boot recovered by itself after about 23 min.
A reboot runs the initial search again, so "reboot until it works" is retrying a marginal search.

Ruled out from logs of five boots: an Android-side SIM/radio race (the RIL sequence is identical on good and bad boots), a
network reject (no reject cause, no registration attempt on the home network), a dead RF path, and "cold boot only" (the
failures were warm reboots).

Band support, from EngineerMode → `BandModeSetActivity` (read only, nothing changed):

| Mode | Bands |
|---|---|
| LTE FDD | 2, 4, 5, 7, 8, 12, 17, 19, 25, 26, 66 |
| LTE TDD | 38, 41 |
| WCDMA | 2, 4, 5, 8 |
| GSM | 850, 900, 1900 |

**No B71, B13 or B14.** T-Mobile's 600 MHz LTE layer, Verizon's main LTE band and FirstNet's band are not available on
this modem.

## Failure 2: the SIM is lost overnight while parked

On a later morning the unit woke with `gsm.sim.state=ABSENT,ABSENT`: the modem no longer saw the card at all. From the
logs of that night:

1. The truck parks, the radio turns off and the unit suspends.
2. About 7 hours later the **modem wakes the application processor through its mailbox interrupt** (the kernel's
   `[SPRD_PDBG] WAKEUP SCENE` names `64600000.mailbox`). With the radio off, the modem still powers and polls the SIM, the
   way a phone does. When the card stops answering, it reports it, and that report is a wake source. The full path,
   from the modem through the mailbox interrupt to the RIL, is traced in [modem-wake.md](modem-wake.md).
3. The modem logs a SIM error (`+SPERRLOG: 1,…`), and the RIL logs `onSimStatusChanged plug Out`; Android shows
   `CARDSTATE_ERROR`, then `ABSENT`.
4. The modem re-detects the card every 10 s for two minutes, then backs off (30 s, 2 min, 10 min), then **gives up**. Each
   try wakes the unit again (about 40 wake-ups that night).
5. In the morning the radio powers on with no SIM.

Recovery tests on the live failure:

| Step | Result |
|---|---|
| Airplane mode off and on (cellular only) | Does not recover it. The modem does not retry the card. |
| `cmd phone restart-modem` | Refused, also as root: the framework checks the caller's permission. |
| Forced modem assert, `AT+SPATASSERT=1` on a free AT channel | **Recovers it.** The modem auto-resets (`persist.vendor.sys.modemreset=1`), the SIM loads, and the unit is back in LTE service about 100 s later. No reboot. |

So the card and its contacts work from a fresh modem start; what fails is the modem's in-place recovery of the card in deep
sleep. Likely causes, not yet told apart: the SIM supply or interface glitching in deep sleep (battery sag overnight, or a
rail being cut), the card's contact in the tray (vibration, cold), or a worn card.

## The watchdog

[`90-sim-watchdog.sh`](90-sim-watchdog.sh) automates the modem restart for both failures. Magisk runs it as root at boot
from `/data/adb/service.d/`.

- After boot plus 120 s, it checks every 20 s. The loop pauses while the unit sleeps.
- **Failure 2 (SIM lost):** 3 checks in a row (1 min) with the SIM slot ABSENT in `gsm.sim.state`.
- **Failure 1 (limited service):** 9 checks in a row (3 min) with the SIM loaded and the slot's cellular packet
  registration `NOT_REG*` or `DENIED`. It reads the `domain=PS transportType=WWAN registrationState=` entry of the slot in
  `dumpsys telephony.registry`. The overall service state is no use here: with Wi-Fi calling, IWLAN reports IN_SERVICE
  while the modem is in limited service. Airplane mode, a powered-off radio (`POWER_OFF`) and `UNKNOWN` (seen while the
  radio powers on or off) are not counted.
- Then it writes `AT+SPATASSERT=1` to `/dev/stty_nr30`, but only if `persist.vendor.sys.modemreset` is 1 (otherwise the
  modem would stay down). For Failure 1 the restart does what a reboot does: the modem runs its initial search again.
- It waits up to 150 s for the SIM to load and register, then deletes the crash files that this restart wrote:
  `etb_*.log`, `md_*.dmp` and `minidump_*.mem` that were not there before, about 600 MB per restart. It keeps the modem's
  running `md_*.log` files.
- Limits for limited service: 10 min between restarts, and at most 4 restarts until cellular registration is HOME or
  ROAMING again, so an area without the home carrier does not crash the modem forever.
- Limits for an absent SIM: 4 quick restarts with no cooldown (after a fresh start the modem reads the card once and
  never retries if that read fails), then one every 15 min while the SIM stays absent. The loop pauses while the unit
  sleeps, so this never restarts the modem overnight while parked.
- It logs to `/data/adb/sim-watchdog.log` and to logcat with tag `SimWatchdog`.

Tradeoff: where the home carrier has no coverage but another carrier does, the state looks just like Failure 1. Driving
through such an area costs up to 4 restarts (about a minute without service each), then the watchdog waits.

`SIM_SLOT` and `AT_TTY` at the top of the script are specific to this unit; check yours (see the AT channel note below).

```sh
adb push 90-sim-watchdog.sh /data/local/tmp/
adb shell su -c 'cp /data/local/tmp/90-sim-watchdog.sh /data/adb/service.d/ && chmod 755 /data/adb/service.d/90-sim-watchdog.sh'
adb shell su -c 'sh /data/adb/service.d/90-sim-watchdog.sh'     # start now; otherwise it starts on the next boot
adb shell su -c 'cat /data/adb/sim-watchdog.log'
```

Start it by hand with its output detached (`sh … </dev/null >/dev/null 2>&1`), or the `adb shell` session stays open
because the loop holds its output.

The logic is tested as dry runs on the unit through the test hooks in the script header (faked SIM and registration
states, fake dump folder, no modem writes). Eleven cases pass: home and roaming service, modem mid-restart, airplane mode
or radio off, `UNKNOWN`, a short search (no restart), a long search (restart after 3 min, clean-up, stop after 4), SIM
lost (restart after 1 min, and back-to-back restarts that ignore the cooldown), the cooldown for limited service, and
registration back after a restart (try count resets). The registration parser read the live unit and the dump captured
during a real Failure 1.

### First real run

The next morning the SIM failed again, 37 s after the truck started (the card had already glitched once overnight,
about 7 h after parking, and recovered by itself in 7 s). The modem re-read the card every 10 s for 3 min and failed every
time. The watchdog's first restart, 4 min after the start, did not help: the fresh modem read the card once, failed, and
then never retried. Its second restart, 14 min after the start, read the card first time, and the unit was back in
service. The previous day's manual restart, 10 min after the start, had also worked. So the card reads fine a few minutes
after the start but not right away, which points at the SIM's supply or contact (hardware), not at the network or
Android. The truck is a diesel and parks outside. The unit's logged CPU temperature was at its lowest whenever the card
failed and had risen when it read again, so cold is a likely factor, with the intake heater's current draw after a cold
start as a second candidate for the mornings (not for the overnight faults, engine off). After this run the watchdog
dropped the cooldown for an absent SIM and kept retrying slowly after its quick tries.

## Do not enable NR (5G) on this unit

Adding NR to the allowed network types (`cmd phone set-allowed-network-types-for-users -s 1 …` with bit 19 set) makes the
modem assert in a loop, about once a minute:

```
drv_rfcom_nr.c line 2497 exp=uarfcn != 0 … PHY_WRONG_EARFCN: earfcn = 0
```

The NR RF driver has no valid frequency setup on this board. Each cycle also writes about 600 MB of crash files.

Reverting the network types in Android does **not** stop it, and neither does a reboot. The Unisoc RIL keeps the modem
work mode of each slot in `persist.vendor.radio.modem.workmode` (`<slot0>,<slot1>`). It was `6,6`; adding NR made it
`6,134` (134 = 0x80 NR flag + 6). The RIL applies it each time it powers the radio on, the assert follows about 3 s later,
and the RIL refuses `SET_ALLOWED_NETWORK_TYPE_BITMAP` while the radio is off. Recovery:

1. `settings put global airplane_mode_radios cell`, then `cmd connectivity airplane-mode enable`. The loop stops, because
   the radio is never powered. Limiting the radios matters: by default airplane mode also turns off Wi-Fi, which drops
   Wi-Fi ADB.
2. As root: `setprop persist.vendor.radio.modem.workmode 6,6`.
3. Restore `airplane_mode_radios` (`cell,bluetooth,wifi,nfc,wimax`), turn airplane mode off, and reboot. Restarting only
   the RIL (`ctl.restart vendor.ril-daemon`) left the SIM stuck in `NOT_READY`.

## Gotchas and useful facts

- **ylog** (Unisoc's logger) is installed but off by default. Enable it in `/data/ylog/ylog.conf` (CRLF line endings).
  `ylogctl` refuses to run on a user build. The modem PS log is enabled in LogManager → `ModemLogSwitchActivity` → PS Log;
  the "Normal" template is AP-only.
- **Pull binary files with `adb exec-out`.** `adb shell cat` goes through a pty and turns LF into CRLF.
- **`adb shell su -c 'a; b'` runs only `a` as root.** Push a script and run `su -c 'sh script'`.
- **AT channels:** the RIL holds `/dev/stty_nr0`–`5`, GNSS `21`, a vendor HAL `28` and `engpc` `31`. `30` was free and
  answers AT commands. Check with `ls -l /proc/*/fd | grep stty_nr` before using one.
- **Each modem assert writes about 600 MB** to `/storage/emulated/0/ylog/modem/` when `save_dump` is on: `md_<time>.dmp`
  (about 500 MB), `minidump_*_<time>.mem` (86 to 132 MB) and `etb_<time>.log`.
- **The slogmodem debug log** in `/data/ylog/slogdebug/` records every modem assert, reset and "alive" with a reason.
- In a boot's ylog journal, a boot clock at the epoch or `unknow_reboot` marks a cold boot, and `Reboot into normal` marks
  a warm reboot.
