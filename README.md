# RegionLog

Lightweight, **MIT-licensed**, zero-config SQLite-WAL block logging and rollback plugin built natively for **Folia** and **Paper** (`26.3`).

No Patreon gating, no heavy external database setup required—drop the JAR in `plugins/` and go.

## Download

- **Modrinth:** [RegionLog on Modrinth](https://modrinth.com/plugin/regionlog) *(currently pending initial approval)*
- **CurseForge:** [RegionLog on CurseForge](https://www.curseforge.com/minecraft/bukkit-plugins/regionlog) *(currently pending initial approval)*

No prebuilt JARs are attached to GitHub Releases so downloads stay in one place. You can also build from source anytime (see [Build](#build) below).

## Features (v1.0.0)

- **Zero-config SQLite-WAL storage** with `journal_mode=WAL`, `synchronous=NORMAL`, `busy_timeout=5000`, `foreign_keys=ON`, `cache_size=-16384`, `temp_store=MEMORY`, `mmap_size=64MB`, `query_only=ON` reader connections, direct `org.sqlite.JDBC` instantiation, composite radius/rollback indexes, normalized `actors` / `worlds` / `materials` tables with commit-staged caches, and strictly parameterized SQL.
- **Non-blocking async pipeline** with a single dedicated writer thread, bounded intake queue (with drop counter), prepared-statement batching, separate bounded read executor, per-batch purge locking, automatic retention purges, and FIFO-coordinated graceful shutdown drain.
- **Folia & Paper dual scheduler adapter** detecting Folia at runtime and routing global, region (`runRegion` / `runRegionLater`), entity, and async tasks safely with shutdown guards and zero direct `Bukkit.getScheduler()` calls outside the adapter.
- **Immutable event snapshots** captured at `EventPriority.MONITOR` (`ignoreCancelled = true`) covering blocks, fire/enderman, pistons (including sticky-piston destinations), fluids/buckets, and exact coalesced container item deltas (with fast unchanged-slot pre-diff skipping and zero-default hopper throttling).
- **Safe rollback, restore & undo engine** with chunk grouping, reverse/forward ordering, per-chunk rate capping via `runRegionLater`, cross-region double-chest re-dispatch, cloned-snapshot `isSimilar()` container guards, strict `itemBytes` deserialization, per-chunk `rolled_back` persistence, `"*"`-aware world overlap locks, and `/rl undo`.
- **Interactive lookup UX** with `/rl near [radius] [time]`, clickable `(x,y,z)` teleport coordinates via Folia-safe `player.teleportAsync()`, and clickable `[Prev]` / `[Next]` pagination footers.

## Commands

| Command | Permission | Description |
| --- | --- | --- |
| `/rl inspect` | `regionlog.inspect` | Toggle read-only block inspection wand/click mode |
| `/rl lookup <filters> [page]` | `regionlog.lookup` | Query block & container history with clickable coordinates and pagination |
| `/rl near [radius] [time]` | `regionlog.lookup` | Shorthand for `/rl lookup r:<radius> t:<time>` (defaults `5`, `24h`) |
| `/rl rollback <filters> [confirm]` | `regionlog.rollback` | Roll back matching changes safely per region (`confirm` required without `r:`) |
| `/rl restore <filters> [confirm]` | `regionlog.restore` | Restore previously rolled-back changes (`confirm` required without `r:`) |
| `/rl undo` | `regionlog.undo` | Re-run the inverse of your last completed rollback/restore job |
| `/rl tp <world> <x> <y> <z>` | `regionlog.tp` | Asynchronously teleport to logged coordinates (Folia-safe) |
| `/rl purge <time> confirm` | `regionlog.purge` | Chunked async delete of records older than `<time>` |
| `/rl status` | `regionlog.status` | Show DB size, WAL mode, queue depth, drops, server mode, active jobs |
| `/rl reload` | `regionlog.reload` | Safely reload config without restarting the active writer |

### Filter Syntax

- `t:30s`, `t:10m`, `t:2h`, `t:7d`, `t:1d12h` (compound time window)
- `r:<radius>` (capped by `limits.max-lookup-radius` / `limits.max-rollback-radius`)
- `w:<world|*>` (explicit world filter; `*` queries all worlds)
- `u:<player|#cause>` (e.g., `u:Notch`, `u:#fire`, `u:#tnt`, `u:#enderman`)
- `a:<+|-|action>` (e.g., `a:block`, `a:+block`, `a:-block`, `a:container`, `a:break`, `a:place`)
- `b:<material>` (comma-separated, validated against Bukkit `Material` names)

## Build

Requires **Java 25** and **Gradle 9.2.1** (no wrapper jar is committed).

```bash
gradle build
```

The self-contained plugin JAR is written to `build/libs/RegionLog-1.0.0.jar` (~4.5 MB, 100% offline).
SQLite JDBC (`org.xerial:sqlite-jdbc:3.55.0.0`) is embedded **unrelocated** so JNI native library loading continues to work across Linux (`x86_64`, `aarch64`), Linux-Musl/Alpine (`x86_64`, `aarch64`), Windows (`x86_64`), and macOS (`x86_64`, `aarch64`). Rare legacy/embedded native binaries are excluded to trim ~62% of the JAR size.

> **Java 25 note:** `org.sqlite.SQLiteJDBCLoader` triggers a restricted-native-access warning unless `--enable-native-access=ALL-UNNAMED` is passed to the JVM.

## Related Tool

- **[PulseCore](https://builtbybit.com/resources/pulsecore-server-monitoring-dashboard.140171/)** — Optional companion web monitoring & moderation dashboard plugin for Paper/Purpur (`1.21+`, Java 21) with live TPS/MSPT graphs, `/pulse login`, and audit logs. Zero external hosting required (`$6.99` on BuiltByBit).

## License

MIT — see [LICENSE](LICENSE).
