# Changelog

All notable changes to RegionLog are documented in this file.

## [1.0.0] - 2026-12-27

### Released
- Promoted to `1.0.0` following full automated JUnit verification (34/34), live Folia 26.3-31 and Paper 26.3-278 server testing, and live in-game player QA (`/rl status`, `/rl inspect`, `/rl near`, `/rl lookup` + pagination + clickable `/rl tp`, `/rl rollback`, `/rl restore`, `/rl undo`, user/material filters, safety guards, `/rl reload`, and `/rl purge`).

## [0.1.1] - 2026-12-27

### Added
- `/rl undo` command (permission `regionlog.undo`) tracking each sender's most recent completed rollback/restore job in a capped `UndoHistory` map and executing the exact inverse operation.
- `/rl near [radius] [time]` shorthand for `/rl lookup r:<radius> t:<time>` (defaults `5` blocks, `24h`, clamped to `limits.max-lookup-radius`).
- `/rl tp <world> <x> <y> <z>` command (permission `regionlog.tp`) using Folia-safe `player.teleportAsync()`.
- Clickable `(x,y,z)` teleport links and clickable `[Prev]` / `[Next]` pagination footers on `/rl lookup` (with safe MiniMessage escaping).
- Composite SQLite indexes `(world_id, ts, x, z)` and `(rolled_back, world_id, ts)` on both `block_logs` and `container_logs`, created idempotently on upgrades.
- SQLite tuning pragmas (`cache_size=-16384`, `temp_store=MEMORY`, `mmap_size=67108864`) applied safely on connection open.
- Root `LICENSE` bundled directly inside the packaged plugin JAR.

### Changed
- Trimmed bundled SQLite native binaries from ~11.92 MB down to ~4.5 MB (~62% smaller, still 100% offline) while retaining `Linux/x86_64`, `Linux/aarch64`, `Linux-Musl/x86_64`, `Linux-Musl/aarch64`, `Windows/x86_64`, `Mac/aarch64`, and `Mac/x86_64`.
- Optimized `ContainerEventListener` with a fast pre-diff slot equality check before item serialization, plain loop drag detection, and a record-based `HopperThrottleKey`.
- Cached `worldName` outside explosion and piston loops in `BlockEventListener`.
- Verified live compatibility on Folia and Paper `26.3`.

## [0.1.0-MVP] - 2026-12-27

- Initial MIT-licensed, zero-config SQLite-WAL, Folia-native block logging and rollback MVP.
