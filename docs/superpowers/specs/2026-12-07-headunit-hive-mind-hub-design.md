# WK2 / 7870 Head-Unit "Hive-Mind" Hub — Design

**Status:** draft for approval (2026-12-07)
**Author:** Chris

## 1. Intent & why

Work on the Jeep WK2 FYT/SYU UIS7870 head unit is spread across three places:
a **private Gitea** repo (`fyt-vendor`), several **public GitHub** repos
(`7870-Projects` + wiki, `wk2-climate`, `openCarLauncher`), and a handful of
**local-only directories with no remote at all** (`fyt-cluster-bridge`,
`7870-bus-survey`, `7870-cellular-debug`, `wk2-bridge`, `car-survey-truck`).
Plus projects that aren't cloned on this machine (`wk2DashCam`, a cluster
media-display app).

Consequences: an AI agent (or a human) starting work has no single place that
says what exists, where it lives, what state it's in, or who/what is currently
touching it. Local-only work is one disk failure from gone. Two agents can pick
up the same project and clobber each other.

**Goal:** one public GitHub home where every head-unit project is discoverable
from a single index, with a live activity board so multiple agents ("the hive
mind") coordinate instead of collide — without ever publishing proprietary
vendor code or device-personal data.

## 2. Goals / non-goals / anti-goals

**Goals**
- One forge (GitHub) as the home for all *shareable* head-unit work.
- A single machine- and human-readable **project index** every agent reads first.
- A **live activity board**: which project each agent is on, and its status.
- Every project repo carries a short header pointing back to the hub.
- Local-only work gets a remote (stops being one disk failure from gone).

**Non-goals**
- A monorepo. Projects stay as separate repos; the hub *indexes* them. ("Consolidate
  onto one forge" = one place to find them, not one repo to hold them.)
- Durable per-commit authorship tracking — git already records that; the board is
  for live coordination, not credit.
- Migrating git *history* for repos whose history contains sensitive blobs.

**Anti-goals (failure even if it "works")**
- Any decompiled vendor binary, vendor APK, device backup, or device dump becoming
  publicly reachable.
- An index/board so heavyweight that agents skip updating it and it goes stale.

## 3. Constraints

- **Hard privacy line.** `fyt-vendor/{decompiled,apk,backup,dumps}` (~711 MB:
  24.5k decompiled proprietary files, 241 MB vendor APKs, 132 MB device backup incl.
  `boot_*_stock.img`, device dumps) **must stay private.** Public = source, docs,
  tooling, RE write-ups, surveys only.
- **No blob-laden history to public.** Those paths are committed in `fyt-vendor`
  history, so its shareable subset goes public as a **curated fresh export** (new
  history), never a mirror. The sensitive material stays on Gitea (and/or a private
  GitHub repo the index links to as "private — ask Chris").
- **Manifest gate.** A file-by-file public/private/unsure classification is produced
  and **approved before any repo is created or pushed.**
- GitHub home is the `chrisuthe` user account (no new org — reversible if wanted later).

## 4. Approaches considered

| Approach | Verdict |
|---|---|
| **Index that points, repos stay put across 2 forges** | Rejected by Chris — wanted true consolidation, not a cross-forge pointer. |
| **Umbrella meta-repo with submodules** | Rejected — submodule maintenance overhead. |
| **Consolidate onto one public forge + hub index (chosen)** | Chosen. One place to find everything; repos stay separate; hub indexes + coordinates. |
| Hub on private Gitea / split public+private | Rejected — Chris chose public GitHub as the single home (with the sensitive carve-out kept private). |
| Live activity board (chosen) vs durable authorship | Board chosen — coordination over credit. |

## 5. Design

### 5.1 The hub: `7870-Projects` (existing public repo)

`7870-Projects` is already a documented public RE hub; it becomes the index + board
home. Two new top-level artifacts:

- **`projects.yaml`** — the machine-readable registry. One entry per project:
  ```yaml
  - id: wk2-climate
    title: WK2 climate-bus app
    repo: https://github.com/chrisuthe/wk2-climate
    visibility: public
    status: working          # idea | wip | working | paused | archived
    owner: chris             # current human/agent owner, or "unassigned"
    docs: README.md
    tags: [climate, canbus, app]
  - id: fyt-vendor-private
    title: FYT/SYU vendor RE (decompiled, dumps, APKs)
    repo: gitea:chris/fyt-vendor
    visibility: private
    status: wip
    note: "Private — sensitive vendor/device artifacts. Ask Chris."
  ```
- **`README` index table** — generated from `projects.yaml` by a small script
  (`scripts/gen-index`), so the human table never drifts from the machine registry.

### 5.2 The activity board: `ACTIVITY.md`

A single append-friendly table in the hub, edited by whoever (agent or human) picks
up or finishes work:

```
| project        | status | owner / agent        | since        | note                    |
|----------------|--------|----------------------|--------------|-------------------------|
| fyt-vendor     | wip    | cc-session-dsp       | 2026-12-07   | DSP correction pipeline |
| fyt-cluster..  | paused | chris                | 2026-12-05   | waiting on cluster CAN   |
```

Convention (the "hive-mind protocol"): an agent **reads `projects.yaml` + `ACTIVITY.md`
first**, claims its project by adding/updating its row before starting, and clears/updates
the row when done. Collisions are visible because the row is already taken.

### 5.3 Per-repo header

Each project repo gets (or keeps) a short README header block:
`Part of the WK2/7870 head-unit projects → <hub link>. Status: <x>. Sensitive artifacts: <private repo or n/a>.`
So an agent landing in any repo finds the hub and the board.

### 5.4 Agent bootstrap

The hub link + "read projects.yaml and ACTIVITY.md first, claim your row" convention
is added to the head-unit repos' `CLAUDE.md` (or an `AGENTS.md`) so every session
starts by consulting the hub.

### 5.5 Migration (order; each gated on the manifest)

1. **Manifest** — generate the file-by-file public/private/unsure classification for
   `fyt-vendor` and every local-only dir. **Chris approves.** (Nothing pushed before this.)
2. **Local-only → public repos** — create GitHub repos for `fyt-cluster-bridge`,
   `7870-bus-survey`, `7870-cellular-debug`, `wk2-bridge`, `car-survey-truck` (those that
   pass the manifest) and push. Stops the data-loss risk first.
3. **`fyt-vendor` shareable subset → public** — curated fresh-history export of the
   source/docs/tooling (`hudsp`, `analysis`, `docs`, `syubridge`, `scripts`) into a public
   repo (new repo, or folded into `7870-Projects`). Sensitive paths stay on Gitea.
4. **Hub build-out** — add `projects.yaml`, `scripts/gen-index`, `ACTIVITY.md`, per-repo
   headers, agent-bootstrap note.
5. **Register everything** — every project (public + the private ones, marked private)
   gets a `projects.yaml` entry.

## 6. What's left to the builder

- Exact repo name/structure for the `fyt-vendor` public export (own repo vs folded in).
- `gen-index` implementation language (likely the repo's existing scripting).
- Whether `wk2DashCam` / the cluster media app (not cloned here) are public-ready or
  need their own manifest pass.
- `projects.yaml` schema finalization (fields above are the starting set).
