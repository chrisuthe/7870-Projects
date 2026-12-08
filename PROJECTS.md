<!-- GENERATED from projects.yaml by scripts/gen-index.py — do not edit by hand. -->
# WK2 / 7870 head-unit projects

Every head-unit project, its home, and its state. Source of truth: [`projects.yaml`](projects.yaml). Live work: [`ACTIVITY.md`](ACTIVITY.md). Agents start at [`HIVE-MIND.md`](HIVE-MIND.md).

| Project | Status | Visibility | Home | What it is |
|---|---|---|---|---|
| **7870-Projects (this hub)** | working | public | [link](https://github.com/chrisuthe/7870-Projects) | Reverse-engineering notes, hardware map, and the index + activity board for all WK2/UIS7870 head-unit work. |
| **7870 bus & hardware survey** | working | public | [link](https://github.com/chrisuthe/7870-bus-survey) | Enumeration scripts + hardware map for the UIS7870 platform. Raw on-device dumps are kept private (device identifiers). |
| **WK2 climate-bus app** | working | public | [link](https://github.com/chrisuthe/wk2-climate) | No-root app that reads and writes the vehicle climate bus (temp, fan, A/C, seat heaters) via the SYU toolkit. (jeepHVAC is a clone of this repo.) |
| **car-survey tester tooling** | wip | public | [link](https://github.com/chrisuthe/car-survey-truck) | Checklist + helper scripts for the car-survey app; app releases ship on 7870-Projects. |
| **Dash cam clip server** | wip | public | [link](https://github.com/chrisuthe/dashcam-clip-server) | Docker container that receives the dash cam's clips over HTTP in resumable chunks and stores them in a plain or TeslaCam-style tree. Sits behind a TLS reverse proxy. |
| **FYT AK7738 DSP + audio/CAN RE** | wip | public | [link](https://github.com/chrisuthe/fyt-vendor-dsp) | The shareable slice of the vendor RE: the hudsp AK7738 room-correction app, the audio-platform findings, the AK7738 and CAN-bus protocol docs, the SYU LSPosed bridge, and the analysis scripts. Scrubbed fresh-history export of fyt-vendor's public subset. |
| **WK2 ESPHome bridge** | wip | public | [link](https://github.com/chrisuthe/wk2-bridge) | ESPHome device bridging vehicle signals. Secrets kept local (!secret / secrets.yaml). |
| **WK2 dash cam** | wip | public | [link](https://github.com/chrisuthe/wk2DashCam) | Multi-camera dash cam and reverse view: up to four Camera2 cameras including the factory rear camera, a loop recorder writing crash-safe fragmented MP4, a floating reverse view driven by SyuBridge, an optional TeslaCam clip format, and clip upload to dashcam-clip-server. |
| **Cluster media display app** | idea | unknown | `none yet` | Track title and artist on the instrument cluster. Blocked on a CAN access point: on the WK2 the XP CAN box behind com.syu.ms relays only the source label (16-source × 8-mode sweep), so a com.syu.ms bridge cannot carry the text. The bridge experiment was retired. |
| **7870 cellular/modem debug (private)** | wip | private | `local/private` | Modem/RIL failure investigation. Two failures found: the modem camps on another carrier after boot when the home cell is weak, and the SIM is lost overnight in deep sleep. The logs carry device + SIM identifiers, so they stay private. The public summary and the watchdog (a Magisk boot script that restarts the modem on either failure) are in this hub's cellular/. |
| **FYT/SYU vendor RE (private)** | wip | private | `gitea: registry.home.chrisuthe.com/chris/fyt-vendor` | Deep vendor RE: decompiled vendor binaries, APKs, device backups, OTA payloads and dumps. Private — ask Chris. The shareable subset (hudsp + findings) is public at chrisuthe/fyt-vendor-dsp. |
