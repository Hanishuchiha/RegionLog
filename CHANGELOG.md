# Changelog

All notable changes to **RegionLog** are documented in this file.

The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [0.1.0-MVP] - 2026-12-27

Initial MVP release of **RegionLog**, a lightweight, **MIT-licensed**, zero-config SQLite-WAL block logging and rollback plugin built natively for **Folia** and **Paper** (`26.3`).

### Positioning

Compared to mature suites like **CoreProtect v25.0** and **Spyglass**, RegionLog intentionally starts small and transparent:

- **MIT-licensed with zero Patreon gating** — full source and release builds are open with no supporter-tier walls.
- **Zero-config SQLite-WAL** — drop the self-contained JAR into `plugins/` and run with no external database setup.
- **Folia & Paper 26.3 native** — designed from day one around regionized multithreading (`folia-supported: true`, `api-version: '26.3'`).
- **Honest MVP scope** — focused on block history, container item deltas, and safe rollback/restore; it does not yet aim for full feature parity with CoreProtect's broader entity, chat, command, sign, or multi-backend logging suite.

### Added

- **Zero-config SQLite-WAL storage** (`journal_mode=WAL`, `synchronous=NORMAL`, `busy_timeout=5000`, `foreign_keys=ON`, `query_only=ON` readers), schema versioning (`v1`), normalized `actors`/`worlds`/`materials` tables, commit-staged caches, and parameterized SQL.
- **Non-blocking async pipeline** with a dedicated single writer thread, bounded intake queue (`16384`) with drop counter, prepared-statement batching, bounded read executor, per-batch purge locking, automatic retention purges, and graceful shutdown WAL checkpoint/drain.
- **Folia & Paper dual scheduler adapter** routing global, region (`runRegion` / `runRegionLater`), entity, and async tasks safely with runtime detection and shutdown guards.
- **Immutable event snapshots** at `EventPriority.MONITOR` (`ignoreCancelled = true`) covering block break/place/burn/fade/decay/explode/piston (including sticky-piston destinations)/fluid/bucket, fire/enderman, and container item deltas (clicks, drags, hotbar swaps, collect-to-cursor, drops, and hoppers).
- **Safe rollback & restore engine** with chunk grouping, reverse/forward ordering, per-chunk rate capping, cross-region double-chest re-dispatch, container `isSimilar()` capacity/removal guards, strict `itemBytes` deserialization, per-chunk completion tracking, and synchronized `"*"`-aware world overlap locks.
- **Commands & permissions**: `/rl inspect`, `/rl lookup`, `/rl rollback`, `/rl restore`, `/rl purge`, `/rl status`, and `/rl reload` with compound filters (`t:`, `r:`, `w:`, `u:`, `a:`, `b:`) and safety guards requiring `r:` or `confirm` on wide rollbacks/restores and `confirm` on purges.
- **Packaging**: Self-contained JAR bundling unrelocated `org.xerial:sqlite-jdbc:3.55.0.0` (preserving JNI native libraries across Windows, Linux, macOS, and FreeBSD) and the MIT `LICENSE`.

### Fixed (Pre-release Hardening)

- Defaulted `tracking.hopper-throttle-ms` to `0` so vanilla 8-tick (400 ms) single-item hopper transfers are no longer dropped by a 500 ms throttle.
- Removed unused prototypes map and added per-chunk completion tracking, coalesced container snapshots, and `flushNow` in-flight tracking.
- Bundled `LICENSE` (MIT) inside the self-contained plugin JAR.

### Known Limitations

- **Java 25 native access**: `org.sqlite.SQLiteJDBCLoader` may emit a restricted-native-access warning on Java 25 unless `--enable-native-access=ALL-UNNAMED` is passed to the JVM.
- **Client GUI flows pending manual verification**: Headless live server QA passed on **Folia 26.3 build 31** and **Paper 26.3 build 278**, while interactive player actions (place/break, `/rl inspect` wand right-click, chest shift-click/drag, and player-scoped rollback/restore) still await manual client testing.
- **RCON async feedback quirk**: Commands dispatched asynchronously via `scheduler.runGlobal(...)` do not capture output in synchronous RCON responses (standard server console and in-game chat work normally).
