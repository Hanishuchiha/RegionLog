# RegionLog

Lightweight, **MIT-licensed**, zero-config SQLite-WAL block logging and rollback plugin built natively for **Folia** and **Paper** (`26.3`).

No Patreon gating, no heavy external database setup required—drop the JAR in `plugins/` and go.

## Features (MVP)

- **Zero-config SQLite-WAL storage** with `journal_mode=WAL`, `synchronous=NORMAL`, `busy_timeout=5000`, `foreign_keys=ON`, `query_only=ON` reader connections, direct `org.sqlite.JDBC` instantiation (no `DriverManager` clash), schema versioning, normalized `actors` / `worlds` / `materials` tables with commit-staged caches, and strictly parameterized SQL.
- **Non-blocking async pipeline** with a single dedicated writer thread, bounded intake queue (with drop counter), prepared-statement batching, separate bounded read executor, per-batch purge locking, automatic retention purges, and FIFO-coordinated graceful shutdown drain.
- **Folia & Paper dual scheduler adapter** detecting Folia at runtime and routing global, region (`runRegion` / `runRegionLater`), entity, and async tasks safely with shutdown guards and zero direct `Bukkit.getScheduler()` calls outside the adapter.
- **Immutable event snapshots** captured at `EventPriority.MONITOR` (`ignoreCancelled = true`) covering blocks (break, place, burn, fade/decay, explode, piston extend/retract including sticky-piston destinations, fluid/bucket), fire/enderman, and exact container item deltas (via cloned before/after snapshots for clicks, drags, hotbar swaps, collect-to-cursor, and drops, plus throttled hoppers).
- **Safe rollback & restore engine** with chunk grouping, reverse/forward ordering, per-chunk rate capping via `runRegionLater`, cross-region double-chest re-dispatch, cloned-snapshot `isSimilar()` container capacity/removal guards, strict `itemBytes` deserialization, per-chunk `rolled_back` persistence, and synchronized `"*"`-aware world overlap locks.

## Commands

| Command | Permission | Description |
| --- | --- | --- |
| `/rl inspect` | `regionlog.inspect` | Toggle read-only block inspection wand/click mode |
| `/rl lookup <filters> [page]` | `regionlog.lookup` | Query block & container history asynchronously |
| `/rl rollback <filters> [confirm]` | `regionlog.rollback` | Roll back matching changes safely per region (`confirm` required without `r:`) |
| `/rl restore <filters> [confirm]` | `regionlog.restore` | Restore previously rolled-back changes (`confirm` required without `r:`) |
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

The self-contained plugin JAR is written to `build/libs/RegionLog-0.1.0-MVP.jar`.
SQLite JDBC (`org.xerial:sqlite-jdbc:3.55.0.0`) is embedded **unrelocated** so JNI native library loading continues to work on all supported platforms.

> **Java 25 note:** `org.sqlite.SQLiteJDBCLoader` triggers a restricted-native-access warning unless `--enable-native-access=ALL-UNNAMED` is passed to the JVM.

## License

MIT — see [LICENSE](LICENSE).
