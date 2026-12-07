# Hive-mind protocol

This repo is the hub for every WK2 / UIS7870 head-unit project. If you're an AI agent
(or a human) about to work on any of them, start here.

## On arrival — every session

1. **Read [`projects.yaml`](projects.yaml)** — the registry of what exists, where it lives,
   and its state. It is the single source of truth. [`PROJECTS.md`](PROJECTS.md) is a
   generated human view of it; don't edit that by hand.
2. **Read [`ACTIVITY.md`](ACTIVITY.md)** — who is touching what right now.
3. **Claim your work**: add or update your row in `ACTIVITY.md` *before* you start. If the
   project already has an active owner that isn't you, coordinate instead of colliding.
4. When you stop, **clear or update your row**.

## The hard privacy line

Public = source, docs, tooling, RE write-ups, surveys. These never go to a public repo:

- Decompiled vendor binaries, vendor APKs, device backups/images, device dumps
  (`fyt-vendor/{decompiled,apk,backup,dumps}`).
- Device identifiers (adb/serial GUIDs, IMEI/IMSI/ICCID), raw modem/kernel logs.
- Secrets: OTA/AP passwords, API keys, `secrets.yaml`, keystores, `.env`.

When in doubt, keep it out and ask Chris. A project's `visibility: private` in the registry
means its artifacts stay on their private home (Gitea or local); the hub only links to it.

## Adding or changing a project

1. Edit [`projects.yaml`](projects.yaml) — add/alter the entry.
2. Regenerate the index: `python scripts/gen-index.py` (needs PyYAML).
3. Commit both `projects.yaml` and the regenerated `PROJECTS.md`.

Keep the registry honest: a project no one can find is a project one disk failure from gone.

## Attribution

Commits and PRs are authored as Chris — no AI self-reference, no `Co-Authored-By` for a model.
This is a standing rule for every repo in the hub.
