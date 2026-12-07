<div align="center">

<img src="docs/logo.png" alt="trashpanda" width="180"/>

# Trashpanda

**Native Linux + Windows cleaner for the AI-agent era.**
*Eats your digital garbage. Leaves your files alone.*

Kotlin · Compose Desktop · 100% local · no telemetry · MIT

[![build](https://github.com/Tauseef666-ctrl/Trashpanda/actions/workflows/build.yml/badge.svg)](https://github.com/Tauseef666-ctrl/Trashpanda/actions/workflows/build.yml)
![platform](https://img.shields.io/badge/platform-Linux%20%7C%20Windows%2010%2B-1F2937)
![license](https://img.shields.io/badge/license-MIT-22C55E)
![size](https://img.shields.io/badge/app%20size%20%3C%2080MB-60MB%20built-34D399)

</div>

---

Your dev machine fills up with gigabytes of invisible junk — AI-agent session
databases, 250 MB CLI binaries installed three times, browser builds bundled
inside agent tools, npm/Gradle/pip caches, stale build outputs. Windows Storage
Sense — and most Linux desktop cleaners — know none of this. **Trashpanda scans,
explains every item in plain language, risk-codes it, and removes only what you
approve — always to the Trash / Recycle Bin, never a hard delete.**

## The four promises

1. **Read-only by default.** Scanning never changes the disk.
2. **Reversible forever.** Trash / Recycle Bin + receipt with byte-identical restore.
3. **Explained, not implied.** No explanation, no deletion.
4. **Fenced off.** Git repos, source trees, configs, secrets, symlinks, mount points,
   and files touched in the last hour (or held open by a process) are never eligible.

Every item gets an **importance verdict** in plain words, so you always know what
you're looking at:

| Verdict | Meaning |
|---|---|
| `trash` | Garbage. Safe to clean. |
| `regenerates` | Tools re-download or rebuild it automatically. Costs time, not data. |
| `review` | Your data or a real tool. Trashpanda asks — **you** decide. |
| `keep` | System-critical. Trashpanda never cleans it. |

## Preview

![Home screen preview](preview/preview-home.png)

## What it finds (v0.1 rule db — 30 rules)

- **AI-agent residue (flagship):** OpenCode/Claude/Kilo session DBs & caches,
  npm CLIs installed ×3, Playwright & agent-bundled Chromium, Cursor/VS Code caches
- **Dev toolchains:** npm, Gradle, pip/uv, Cargo, pnpm/yarn/bun, Electron builder, conda
- **Build outputs:** `build` / `dist` / `out` / `target` / `node_modules` (inside project roots)
- **Linux caches:** `~/.cache`, npm/pnpm/yarn/bun, Cargo/Gradle/Maven, pip/uv,
  Playwright, Flatpak/Steam shader caches, `/tmp` + `/var/tmp`
- **Windows housekeeping:** Temp (>24 h), thumbnail cache, shader cache, crash dumps,
  WER queue, Windows.old — with `WinSxS`/`Installer`/`DriverStore` hard-banned
- **Browsers:** per-profile caches only — never bookmarks, passwords, or history
- **Personal files:** >200 MB in Downloads/Desktop, report-only forever
- **Multi-volume:** scans only the fixed drive / mount you explicitly pick, with true
  filesystem types (BTRFS, EXT4, VFAT, TMPFS…). Nothing auto-scans.

## Install (Linux)

The app image is self-contained (bundled JRE, no root needed to run):

```bash
./gradlew :app:createDistributable
sudo ./packaging/linux/install.sh          # /opt/trashpanda + app-menu entry
trashpanda                                  # launch
```

`install.sh` adds `/usr/local/bin/trashpanda`, a desktop entry
(`Utility → Trashpanda`) and the icon. Receipts and settings live in
`~/.local/share/Trashpanda/` — emptying the desktop Trash never destroys the
undo history. Uninstall with `sudo ./packaging/linux/uninstall.sh`; receipts are
kept.

A tray icon is registered automatically when the desktop exposes a system tray
(X11/XEmbed or an XWayland tray host). On a pure-Wayland session with no tray
host, Trashpanda runs as a normal window — scanning and undo are unaffected.

## Try it (console, read-only)

```bash
# dry-run of the temp folders — prints a report, moves nothing
./gradlew :engine:run --args="--temp"

# dry-run of user caches + temp (the GUI's FAST scope)
./gradlew :engine:run --args="--fast"

# dry-run of any directory
./gradlew :engine:run --args="--scan /path/to/dir"

# every fixed volume's safe junk roots
./gradlew :engine:run --args="--all-drives"

# guided Q&A: Bin explains each category and asks what to trash
./gradlew :engine:run --args="--ask --fast"

# guided Q&A + real Trash moves + a receipt you can undo (explicit, opt-in)
./gradlew :engine:run --args="--ask --fast --execute"

# restore everything a receipt moved back to its original paths
./gradlew :engine:run --args="--undo latest"
```

On Windows use `gradlew.bat` and the same flags. Scanning is read-only on both;
the disk only changes when `--ask` **and** `--execute` are both given.

## Try it (desktop app)

```bash
./gradlew :app:run                      # Compose Desktop app
./gradlew :app:createDistributable      # native app image → app/build/compose/binaries
./gradlew :app:packageDeb               # .deb (needs dpkg-deb)
```

On Windows use `gradlew.bat :app:run` and the same packaging tasks.

## Build from source

```
JDK 21 · Linux (X11 or Wayland via XWayland) or Windows 10 22H2+
git clone https://github.com/Tauseef666-ctrl/Trashpanda
cd Trashpanda
./gradlew build      # compiles + runs the full test suite
```

## Project map

| Module | Owns | Must never do |
|---|---|---|
| `app` | Compose UI, themes, mascot | business logic; shell calls |
| `engine` | scan + plan + interview + report (pure Kotlin, no UI) | mutate disk; follow junctions; delete |
| `rules` | built-in TOML rule db + loader + validation | trust paths without guards |
| `platform` | OS IO: drive/mount discovery, Trash, junction/symlink guard, env expand | open files for read-modify |
| `tools` | future CLI stubs | — |

Safety invariants are **CI-gated tests**: junctions are mirrored never followed;
`.git`/`.ssh`/wallets/cookies can never match a recyclable rule; scan-only is
asserted byte-for-byte on a live fixture tree.

## Roadmap

- **v0.1 (now)** — scaffold · rule db · read-only engine · interview · Compose Home
- **v0.2** — Recycle Bin execution + receipts + undo (**shipped**) · report screen + GUI execute/undo (**shipped**) · themes + theme persistence (**shipped**) · all-drives scan scope + category one-click + rule-level bulk tick (**shipped**)
- **v0.3 (now)** — **Linux port** (freedesktop Trash, real mounts, XDG paths, Hallownest theme) · live open-file safety probe · app-image installer
- **v0.4** — elevated Windows tasks (hibernation, DISM) · scheduler
- **v1.0** — signed installer · duplicate finder · `--dry-run --json` CLI

Full contracts: [PLAN.txt](PLAN.txt) + [DESIGN.md](DESIGN.md).

## License

MIT — see [LICENSE](LICENSE).
