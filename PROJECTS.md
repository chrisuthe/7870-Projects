<!-- GENERATED from projects.yaml by scripts/gen-index.py — do not edit by hand. -->
# WK2 / 7870 head-unit projects

Every head-unit project, its home, and its state. Source of truth: [`projects.yaml`](projects.yaml). Live work: [`ACTIVITY.md`](ACTIVITY.md). Agents start at [`HIVE-MIND.md`](HIVE-MIND.md).

| Project | Status | Visibility | Home | What it is |
|---|---|---|---|---|
| **7870-Projects (this hub)** | working | public | [link](https://github.com/chrisuthe/7870-Projects) | Reverse-engineering notes, hardware map, and the index + activity board for all WK2/UIS7870 head-unit work. |
| **7870 bus & hardware survey** | working | public | [link](https://github.com/chrisuthe/7870-bus-survey) | Enumeration scripts + hardware map for the UIS7870 platform. Raw on-device dumps are kept private (device identifiers). |
| **WK2 climate-bus app** | working | public | [link](https://github.com/chrisuthe/wk2-climate) | No-root app that reads and writes the vehicle climate bus (temp, fan, A/C, seat heaters) via the SYU toolkit. (jeepHVAC is a clone of this repo.) |
| **car-survey tester tooling** | wip | public | [link](https://github.com/chrisuthe/car-survey-truck) | Checklist + helper scripts for the car-survey app; app releases ship on 7870-Projects. |
| **FYT → Jeep cluster bridge** | wip | public | [link](https://github.com/chrisuthe/fyt-cluster-bridge) | Reads the vehicle cluster bus from an ordinary app via the SYU IRemoteModule/IRemoteToolkit AIDL. Foundation for cluster media display. |
| **FYT AK7738 DSP + audio/CAN RE** | wip | public | [link](https://github.com/chrisuthe/fyt-vendor-dsp) | The shareable slice of the vendor RE: the hudsp AK7738 room-correction app, the audio-platform findings, the AK7738 and CAN-bus protocol docs, the SYU LSPosed bridge, and the analysis scripts. Scrubbed fresh-history export of fyt-vendor's public subset. |
| **openCarLauncher** | wip | public | [link](https://github.com/chrisuthe/openCarLauncher) | Custom launcher / home UI for the head unit. |
| **WK2 ESPHome bridge** | wip | public | [link](https://github.com/chrisuthe/wk2-bridge) | ESPHome device bridging vehicle signals. Secrets kept local (!secret / secrets.yaml). |
| **WK2 dash cam** | wip | public | [link](https://github.com/chrisuthe/wk2DashCam) | Multi-camera loop recorder and reverse view: Camera2 previews, power-loss-safe fragmented MP4 segments, clip locking. The reverse view is driven by the SyuBridge module in fyt-vendor-dsp. |
| **Cluster media display app** | idea | unknown | `unknown — may build on fyt-cluster-bridge` | Media display on the instrument cluster. Relationship to fyt-cluster-bridge TBD. |
| **7870 cellular/modem debug (private)** | wip | private | `local/private` | Modem/RIL failure investigation. 200+ MB of radio/dmesg/ramoops logs carry device + SIM identifiers, so the logs stay private; findings may be summarized publicly. |
| **FYT/SYU vendor RE (private)** | wip | private | `gitea: registry.home.chrisuthe.com/chris/fyt-vendor` | Deep vendor RE: decompiled vendor binaries, APKs, device backups, OTA payloads and dumps. Private — ask Chris. The shareable subset (hudsp + findings) is public at chrisuthe/fyt-vendor-dsp. |
