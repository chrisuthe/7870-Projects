# Activity board

Live coordination for everyone — human or agent — working the WK2 / 7870 projects.
**Claim a row before you start; clear or update it when you stop.** A taken row is a
collision warning: if the project you want already has an active owner, talk first.

This board is for *who is touching what right now*, not history — git already records
authorship. Keep it short. Stale rows are worse than no rows; if a row is yours and the
work is done, delete it.

## Active

| Project | State | Owner / agent | Since | Note |
|---|---|---|---|---|
| wk2DashCam | active | cc-session-dashcam | 2026-12-07 | Clip upload, longer retention and TeslaCam format merged; not yet run in the truck |
| dashcam-clip-server | active | cc-session-dashcam | 2026-12-07 | Split out of wk2DashCam; not yet deployed in Docker or behind the proxy |
| 7870-cellular-debug | active | cc-session-cellular | 2026-12-09 | Watchdog fired on a real SIM loss and recovered it; SIM hardware fault suspected |
| 7870-Projects (sleep/) | active | cc-session-sleep | 2026-12-08 | Mapped the MCU-driven sleep and its knobs; next: test MAIN cmd 48 and SMS wake |

## How to use it

- **Owner / agent**: a name a human recognizes — `chris`, or an agent label like
  `cc-session-dsp`. Not "Claude": say which effort it is.
- **State**: `active` while hands-on, `paused` if you've stepped away but aren't done.
- **Since**: the date you claimed it (`YYYY-MM-DD`).
- **Note**: one line — the slice you're on, or what you're blocked on.

Example of a claimed row:

```
| fyt-vendor | active | cc-session-dsp | 2026-12-07 | AK7738 room-correction pipeline |
```
