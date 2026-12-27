package dev.regionlog.storage;

import dev.regionlog.model.ActionType;
import dev.regionlog.model.BlockLogEvent;
import dev.regionlog.model.ContainerLogEvent;
import dev.regionlog.model.LogEvent;
import dev.regionlog.model.QueryFilter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Zero-config SQLite-WAL implementation of {@link LogRepository}.
 * Uses one dedicated writer thread with a bounded queue and prepared-statement batching,
 * plus a separate bounded read executor with per-thread read-only WAL reader connections.
 */
public final class SqliteLogRepository implements LogRepository {
    private static final int CURRENT_SCHEMA_VERSION = 1;
    private static final int UPDATE_CHUNK_SIZE = 500;

    private final Path dbPath;
    private final int busyTimeoutMs;
    private final int batchSize;
    private final long flushIntervalMs;
    private final int queueCapacity;
    private final int readThreads;
    private final Logger logger;

    private final BlockingQueue<LogEvent> queue;
    private final AtomicBoolean accepting = new AtomicBoolean(false);
    private final AtomicBoolean started = new AtomicBoolean(false);
    private final AtomicBoolean shuttingDown = new AtomicBoolean(false);
    private final AtomicLong droppedEvents = new AtomicLong(0L);
    private final Object writerLock = new Object();
    private final Object flushMonitor = new Object();
    private final AtomicBoolean batchInFlight = new AtomicBoolean(false);
    private final AtomicLong committedEvents = new AtomicLong(0L);

    private final Map<String, Integer> actorCache = new ConcurrentHashMap<>();
    private final Map<String, Integer> worldCache = new ConcurrentHashMap<>();
    private final Map<String, Integer> materialCache = new ConcurrentHashMap<>();

    private final List<Connection> readConnections = new CopyOnWriteArrayList<>();
    private final ThreadLocal<Connection> threadReadConnection = new ThreadLocal<>();

    private final org.sqlite.JDBC sqliteDriver = new org.sqlite.JDBC();
    private Connection writerConnection;
    private Thread writerThread;
    private ExecutorService readExecutor;
    private String jdbcUrl;

    // Package-private test hook invoked immediately before commit inside writeBatch.
    volatile Runnable beforeCommitHook;

    public SqliteLogRepository(
            Path dbPath,
            int busyTimeoutMs,
            int batchSize,
            long flushIntervalMs,
            int queueCapacity,
            int readThreads,
            Logger logger
    ) {
        this.dbPath = dbPath;
        this.busyTimeoutMs = Math.max(100, busyTimeoutMs);
        this.batchSize = Math.max(1, batchSize);
        this.flushIntervalMs = Math.max(10L, flushIntervalMs);
        this.queueCapacity = Math.max(16, queueCapacity);
        this.readThreads = Math.max(1, readThreads);
        this.logger = logger != null ? logger : Logger.getLogger("RegionLog");
        this.queue = new LinkedBlockingQueue<>(this.queueCapacity);
    }

    @Override
    public void initialize() {
        if (!started.compareAndSet(false, true)) {
            return;
        }
        try {
            Path parent = dbPath.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
        } catch (IOException e) {
            started.set(false);
            throw new IllegalStateException("Failed to create database directory for " + dbPath, e);
        }

        this.jdbcUrl = "jdbc:sqlite:" + dbPath.toAbsolutePath();

        synchronized (writerLock) {
            Connection conn = null;
            try {
                conn = openConfiguredConnection(false);
                applySchema(conn);
                conn.setAutoCommit(false);
                writerConnection = conn;
            } catch (SQLException e) {
                if (conn != null) {
                    try {
                        conn.close();
                    } catch (SQLException closeEx) {
                        e.addSuppressed(closeEx);
                    }
                }
                started.set(false);
                throw new IllegalStateException("Failed to initialize SQLite database at " + dbPath, e);
            }
        }

        this.readExecutor = Executors.newFixedThreadPool(readThreads, r -> {
            Thread t = new Thread(r, "RegionLog-Reader");
            t.setDaemon(true);
            return t;
        });

        accepting.set(true);
        writerThread = new Thread(this::writerLoop, "RegionLog-Writer");
        writerThread.setDaemon(true);
        writerThread.start();
    }

    private Connection openConfiguredConnection(boolean readOnly) throws SQLException {
        // Connect directly via the bundled driver instance to avoid JVM-wide DriverManager clashes.
        Connection conn = sqliteDriver.connect(jdbcUrl, new Properties());
        if (conn == null) {
            throw new SQLException("SQLite driver returned null connection for " + jdbcUrl);
        }
        try (Statement stmt = conn.createStatement()) {
            if (!readOnly) {
                stmt.execute("PRAGMA journal_mode=WAL;");
                stmt.execute("PRAGMA synchronous=NORMAL;");
            } else {
                stmt.execute("PRAGMA query_only=ON;");
            }
            stmt.execute("PRAGMA busy_timeout=" + busyTimeoutMs + ";");
            stmt.execute("PRAGMA foreign_keys=ON;");
            applyOptionalPragma(stmt, "PRAGMA cache_size=-16384;");
            applyOptionalPragma(stmt, "PRAGMA temp_store=MEMORY;");
            applyOptionalPragma(stmt, "PRAGMA mmap_size=67108864;");
        }
        return conn;
    }

    private void applyOptionalPragma(Statement stmt, String pragma) {
        try {
            stmt.execute(pragma);
        } catch (SQLException ignored) {
            // Optional tuning pragma not supported by this SQLite build.
        }
    }

    private Connection getReadConnection() throws SQLException {
        Connection conn = threadReadConnection.get();
        if (conn == null || conn.isClosed()) {
            conn = openConfiguredConnection(true);
            threadReadConnection.set(conn);
            readConnections.add(conn);
        }
        return conn;
    }

    private void applySchema(Connection conn) throws SQLException {
        try (Statement stmt = conn.createStatement()) {
            stmt.execute("""
                    CREATE TABLE IF NOT EXISTS schema_version (
                        version INTEGER PRIMARY KEY,
                        applied_at INTEGER NOT NULL
                    )
                    """);
            int current = 0;
            try (ResultSet rs = stmt.executeQuery("SELECT MAX(version) FROM schema_version")) {
                if (rs.next()) {
                    current = rs.getInt(1);
                }
            }
            if (current < 1) {
                stmt.execute("""
                        CREATE TABLE IF NOT EXISTS actors (
                            id INTEGER PRIMARY KEY AUTOINCREMENT,
                            name TEXT NOT NULL UNIQUE,
                            uuid TEXT
                        )
                        """);
                stmt.execute("""
                        CREATE TABLE IF NOT EXISTS worlds (
                            id INTEGER PRIMARY KEY AUTOINCREMENT,
                            name TEXT NOT NULL UNIQUE
                        )
                        """);
                stmt.execute("""
                        CREATE TABLE IF NOT EXISTS materials (
                            id INTEGER PRIMARY KEY AUTOINCREMENT,
                            name TEXT NOT NULL UNIQUE
                        )
                        """);
                stmt.execute("""
                        CREATE TABLE IF NOT EXISTS block_logs (
                            id INTEGER PRIMARY KEY AUTOINCREMENT,
                            ts INTEGER NOT NULL,
                            actor_id INTEGER NOT NULL REFERENCES actors(id),
                            world_id INTEGER NOT NULL REFERENCES worlds(id),
                            x INTEGER NOT NULL,
                            y INTEGER NOT NULL,
                            z INTEGER NOT NULL,
                            action INTEGER NOT NULL,
                            old_material_id INTEGER NOT NULL REFERENCES materials(id),
                            old_data TEXT,
                            new_material_id INTEGER NOT NULL REFERENCES materials(id),
                            new_data TEXT,
                            rolled_back INTEGER NOT NULL DEFAULT 0
                        )
                        """);
                stmt.execute("CREATE INDEX IF NOT EXISTS idx_block_world_coords_ts ON block_logs(world_id, x, y, z, ts)");
                stmt.execute("CREATE INDEX IF NOT EXISTS idx_block_ts ON block_logs(ts)");
                stmt.execute("CREATE INDEX IF NOT EXISTS idx_block_actor_ts ON block_logs(actor_id, ts)");

                stmt.execute("""
                        CREATE TABLE IF NOT EXISTS container_logs (
                            id INTEGER PRIMARY KEY AUTOINCREMENT,
                            ts INTEGER NOT NULL,
                            actor_id INTEGER NOT NULL REFERENCES actors(id),
                            world_id INTEGER NOT NULL REFERENCES worlds(id),
                            x INTEGER NOT NULL,
                            y INTEGER NOT NULL,
                            z INTEGER NOT NULL,
                            action INTEGER NOT NULL,
                            container_material_id INTEGER NOT NULL REFERENCES materials(id),
                            item_material_id INTEGER NOT NULL REFERENCES materials(id),
                            amount INTEGER NOT NULL,
                            item_bytes BLOB,
                            rolled_back INTEGER NOT NULL DEFAULT 0
                        )
                        """);
                stmt.execute("CREATE INDEX IF NOT EXISTS idx_container_world_coords_ts ON container_logs(world_id, x, y, z, ts)");
                stmt.execute("CREATE INDEX IF NOT EXISTS idx_container_ts ON container_logs(ts)");
                stmt.execute("CREATE INDEX IF NOT EXISTS idx_container_actor_ts ON container_logs(actor_id, ts)");

                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT OR REPLACE INTO schema_version(version, applied_at) VALUES (?, ?)"
                )) {
                    ps.setInt(1, CURRENT_SCHEMA_VERSION);
                    ps.setLong(2, System.currentTimeMillis());
                    ps.executeUpdate();
                }
            }
            // Composite indexes for fast radius rollbacks/lookups (created idempotently on upgrades too).
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_block_world_ts_xz ON block_logs(world_id, ts, x, z)");
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_block_rb_world_ts ON block_logs(rolled_back, world_id, ts)");
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_container_world_ts_xz ON container_logs(world_id, ts, x, z)");
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_container_rb_world_ts ON container_logs(rolled_back, world_id, ts)");
        }
    }

    @Override
    public boolean enqueue(LogEvent event) {
        if (event == null) {
            return false;
        }
        if (!accepting.get()) {
            droppedEvents.incrementAndGet();
            return false;
        }
        boolean offered = queue.offer(event);
        if (!offered) {
            droppedEvents.incrementAndGet();
        }
        return offered;
    }

    private void writerLoop() {
        List<LogEvent> batch = new ArrayList<>(batchSize);
        while (accepting.get() || !queue.isEmpty()) {
            try {
                // Only one thread drains the queue in FIFO order so commits never reorder.
                LogEvent first = queue.poll(flushIntervalMs, TimeUnit.MILLISECONDS);
                if (first != null) {
                    batch.add(first);
                    queue.drainTo(batch, batchSize - 1);
                }
                if (!batch.isEmpty()) {
                    batchInFlight.set(true);
                    try {
                        writeBatch(batch);
                        batch.clear();
                    } finally {
                        batchInFlight.set(false);
                    }
                }
                notifyFlushWaiters();
            } catch (InterruptedException ignored) {
                if (!accepting.get()) {
                    while (!queue.isEmpty()) {
                        queue.drainTo(batch, batchSize);
                        if (!batch.isEmpty()) {
                            batchInFlight.set(true);
                            try {
                                writeBatch(batch);
                                batch.clear();
                            } finally {
                                batchInFlight.set(false);
                            }
                        }
                    }
                    notifyFlushWaiters();
                }
            } catch (Exception e) {
                logger.log(Level.WARNING, "RegionLog writer batch failed", e);
                if (!batch.isEmpty()) {
                    droppedEvents.addAndGet(batch.size());
                    batch.clear();
                }
                notifyFlushWaiters();
            }
        }
        notifyFlushWaiters();
    }

    private void notifyFlushWaiters() {
        synchronized (flushMonitor) {
            flushMonitor.notifyAll();
        }
    }

    @Override
    public int flushNow() {
        // Coordinate with writerThread so FIFO ordering is preserved and wait for any in-flight commit.
        if (writerThread != null && writerThread.isAlive() && Thread.currentThread() != writerThread) {
            long startCommitted = committedEvents.get();
            writerThread.interrupt();
            long deadline = System.currentTimeMillis() + Math.max(500L, busyTimeoutMs);
            synchronized (flushMonitor) {
                while ((!queue.isEmpty() || batchInFlight.get())
                        && writerThread.isAlive()
                        && System.currentTimeMillis() < deadline) {
                    try {
                        flushMonitor.wait(25L);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
            return (int) Math.max(0L, committedEvents.get() - startCommitted);
        }
        // Fallback when writer thread has already exited (e.g. final shutdown drain).
        return drainDirect();
    }

    private int drainDirect() {
        int total = 0;
        List<LogEvent> batch = new ArrayList<>(batchSize);
        while (true) {
            queue.drainTo(batch, batchSize);
            if (batch.isEmpty()) {
                break;
            }
            writeBatch(batch);
            total += batch.size();
            batch.clear();
        }
        return total;
    }

    private void writeBatch(List<LogEvent> batch) {
        synchronized (writerLock) {
            if (writerConnection == null) {
                droppedEvents.addAndGet(batch.size());
                return;
            }
            Map<String, Integer> stagedActors = new HashMap<>();
            Map<String, Integer> stagedWorlds = new HashMap<>();
            Map<String, Integer> stagedMaterials = new HashMap<>();

            try (PreparedStatement blockPs = writerConnection.prepareStatement("""
                    INSERT INTO block_logs(
                        ts, actor_id, world_id, x, y, z, action,
                        old_material_id, old_data, new_material_id, new_data, rolled_back
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """);
                 PreparedStatement containerPs = writerConnection.prepareStatement("""
                         INSERT INTO container_logs(
                             ts, actor_id, world_id, x, y, z, action,
                             container_material_id, item_material_id, amount, item_bytes, rolled_back
                         ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                         """)) {

                int blockCount = 0;
                int containerCount = 0;

                for (LogEvent event : batch) {
                    int actorId = resolveActorId(writerConnection, stagedActors, event.actorName(), event.actorUuid());
                    int worldId = resolveNamedId(writerConnection, "worlds", worldCache, stagedWorlds, event.worldName());

                    if (event instanceof BlockLogEvent be) {
                        int oldMatId = resolveNamedId(writerConnection, "materials", materialCache, stagedMaterials, be.oldMaterial());
                        int newMatId = resolveNamedId(writerConnection, "materials", materialCache, stagedMaterials, be.newMaterial());
                        blockPs.setLong(1, be.timestampMs());
                        blockPs.setInt(2, actorId);
                        blockPs.setInt(3, worldId);
                        blockPs.setInt(4, be.x());
                        blockPs.setInt(5, be.y());
                        blockPs.setInt(6, be.z());
                        blockPs.setInt(7, be.action().id());
                        blockPs.setInt(8, oldMatId);
                        if (be.oldData() == null) {
                            blockPs.setNull(9, Types.VARCHAR);
                        } else {
                            blockPs.setString(9, be.oldData());
                        }
                        blockPs.setInt(10, newMatId);
                        if (be.newData() == null) {
                            blockPs.setNull(11, Types.VARCHAR);
                        } else {
                            blockPs.setString(11, be.newData());
                        }
                        blockPs.setInt(12, be.rolledBack() ? 1 : 0);
                        blockPs.addBatch();
                        blockCount++;
                    } else if (event instanceof ContainerLogEvent ce) {
                        int containerMatId = resolveNamedId(writerConnection, "materials", materialCache, stagedMaterials, ce.containerMaterial());
                        int itemMatId = resolveNamedId(writerConnection, "materials", materialCache, stagedMaterials, ce.itemMaterial());
                        containerPs.setLong(1, ce.timestampMs());
                        containerPs.setInt(2, actorId);
                        containerPs.setInt(3, worldId);
                        containerPs.setInt(4, ce.x());
                        containerPs.setInt(5, ce.y());
                        containerPs.setInt(6, ce.z());
                        containerPs.setInt(7, ce.action().id());
                        containerPs.setInt(8, containerMatId);
                        containerPs.setInt(9, itemMatId);
                        containerPs.setInt(10, ce.amount());
                        byte[] bytes = ce.itemBytes();
                        if (bytes == null) {
                            containerPs.setNull(11, Types.BLOB);
                        } else {
                            containerPs.setBytes(11, bytes);
                        }
                        containerPs.setInt(12, ce.rolledBack() ? 1 : 0);
                        containerPs.addBatch();
                        containerCount++;
                    }
                }

                if (blockCount > 0) {
                    blockPs.executeBatch();
                }
                if (containerCount > 0) {
                    containerPs.executeBatch();
                }

                Runnable hook = this.beforeCommitHook;
                if (hook != null) {
                    hook.run();
                }

                writerConnection.commit();
                // Promote staged lookup IDs ONLY after commit succeeds so rollbacks never poison caches.
                actorCache.putAll(stagedActors);
                worldCache.putAll(stagedWorlds);
                materialCache.putAll(stagedMaterials);
                committedEvents.addAndGet(batch.size());
            } catch (Exception e) {
                try {
                    writerConnection.rollback();
                } catch (SQLException rollbackEx) {
                    e.addSuppressed(rollbackEx);
                }
                droppedEvents.addAndGet(batch.size());
                logger.log(Level.WARNING, "Failed to write batch of " + batch.size() + " events to SQLite (rolled back)", e);
            }
        }
    }

    int cachedActorCount() {
        return actorCache.size();
    }

    boolean isActorCached(String name) {
        return actorCache.containsKey(name.toLowerCase(Locale.ROOT));
    }

    private int resolveActorId(
            Connection conn,
            Map<String, Integer> staged,
            String name,
            String uuid
    ) throws SQLException {
        String key = name.toLowerCase(Locale.ROOT);
        Integer cached = actorCache.get(key);
        if (cached != null) {
            return cached;
        }
        Integer pending = staged.get(key);
        if (pending != null) {
            return pending;
        }
        try (PreparedStatement insert = conn.prepareStatement(
                "INSERT OR IGNORE INTO actors(name, uuid) VALUES (?, ?)"
        )) {
            insert.setString(1, name);
            if (uuid == null) {
                insert.setNull(2, Types.VARCHAR);
            } else {
                insert.setString(2, uuid);
            }
            insert.executeUpdate();
        }
        try (PreparedStatement select = conn.prepareStatement(
                "SELECT id FROM actors WHERE name = ?"
        )) {
            select.setString(1, name);
            try (ResultSet rs = select.executeQuery()) {
                if (rs.next()) {
                    int id = rs.getInt(1);
                    staged.put(key, id);
                    return id;
                }
            }
        }
        throw new SQLException("Failed to resolve actor id for " + name);
    }

    private int resolveNamedId(
            Connection conn,
            String table,
            Map<String, Integer> cache,
            Map<String, Integer> staged,
            String value
    ) throws SQLException {
        Integer cached = cache.get(value);
        if (cached != null) {
            return cached;
        }
        Integer pending = staged.get(value);
        if (pending != null) {
            return pending;
        }
        String insertSql = switch (table) {
            case "worlds" -> "INSERT OR IGNORE INTO worlds(name) VALUES (?)";
            case "materials" -> "INSERT OR IGNORE INTO materials(name) VALUES (?)";
            default -> throw new IllegalArgumentException("Unexpected lookup table: " + table);
        };
        String selectSql = switch (table) {
            case "worlds" -> "SELECT id FROM worlds WHERE name = ?";
            case "materials" -> "SELECT id FROM materials WHERE name = ?";
            default -> throw new IllegalArgumentException("Unexpected lookup table: " + table);
        };
        try (PreparedStatement insert = conn.prepareStatement(insertSql)) {
            insert.setString(1, value);
            insert.executeUpdate();
        }
        try (PreparedStatement select = conn.prepareStatement(selectSql)) {
            select.setString(1, value);
            try (ResultSet rs = select.executeQuery()) {
                if (rs.next()) {
                    int id = rs.getInt(1);
                    staged.put(value, id);
                    return id;
                }
            }
        }
        throw new SQLException("Failed to resolve id in " + table + " for " + value);
    }

    @Override
    public List<BlockLogEvent> queryBlocks(QueryFilter filter) {
        if (!filter.includesBlocks()) {
            return List.of();
        }
        return runOnReader(() -> executeBlockQuery(filter));
    }

    @Override
    public List<ContainerLogEvent> queryContainers(QueryFilter filter) {
        if (!filter.includesContainers()) {
            return List.of();
        }
        return runOnReader(() -> executeContainerQuery(filter));
    }

    @Override
    public List<LogEvent> queryCombined(QueryFilter filter) {
        return runOnReader(() -> {
            List<LogEvent> combined = new ArrayList<>();
            if (filter.includesBlocks()) {
                combined.addAll(executeBlockQuery(filter));
            }
            if (filter.includesContainers()) {
                combined.addAll(executeContainerQuery(filter));
            }
            Comparator<LogEvent> cmp = Comparator
                    .comparingLong(LogEvent::timestampMs)
                    .thenComparingLong(LogEvent::id)
                    .thenComparingInt(e -> e instanceof BlockLogEvent ? 0 : 1);
            if (!filter.ascending()) {
                cmp = cmp.reversed();
            }
            combined.sort(cmp);
            if (combined.size() > filter.limit()) {
                return List.copyOf(combined.subList(0, filter.limit()));
            }
            return List.copyOf(combined);
        });
    }

    private <T> T runOnReader(SqlSupplier<T> supplier) {
        if (readExecutor == null || readExecutor.isShutdown()) {
            try {
                return supplier.get();
            } catch (SQLException e) {
                throw new IllegalStateException("SQLite query failed", e);
            }
        }
        CompletableFuture<T> future = CompletableFuture.supplyAsync(() -> {
            try {
                return supplier.get();
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        }, readExecutor);
        try {
            return future.join();
        } catch (RuntimeException e) {
            throw new IllegalStateException("SQLite query failed: " + e.getMessage(), e.getCause() != null ? e.getCause() : e);
        }
    }

    private List<BlockLogEvent> executeBlockQuery(QueryFilter filter) throws SQLException {
        StringBuilder sql = new StringBuilder("""
                SELECT b.id, b.ts, a.name, a.uuid, w.name, b.x, b.y, b.z,
                       b.action, om.name, b.old_data, nm.name, b.new_data, b.rolled_back
                FROM block_logs b
                JOIN actors a ON a.id = b.actor_id
                JOIN worlds w ON w.id = b.world_id
                JOIN materials om ON om.id = b.old_material_id
                JOIN materials nm ON nm.id = b.new_material_id
                WHERE 1=1
                """);
        List<Object> params = new ArrayList<>();
        appendCommonFilters(sql, params, "b", filter, true);

        sql.append(" ORDER BY b.ts ")
           .append(filter.ascending() ? "ASC" : "DESC")
           .append(", b.id ")
           .append(filter.ascending() ? "ASC" : "DESC")
           .append(" LIMIT ?");
        params.add(filter.limit());

        Connection conn = getReadConnection();
        List<BlockLogEvent> results = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql.toString())) {
            bindParams(ps, params);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    results.add(new BlockLogEvent(
                            rs.getLong(1),
                            rs.getLong(2),
                            rs.getString(3),
                            rs.getString(4),
                            rs.getString(5),
                            rs.getInt(6),
                            rs.getInt(7),
                            rs.getInt(8),
                            ActionType.fromId(rs.getInt(9)),
                            rs.getString(10),
                            rs.getString(11),
                            rs.getString(12),
                            rs.getString(13),
                            rs.getInt(14) != 0
                    ));
                }
            }
        }
        return results;
    }

    private List<ContainerLogEvent> executeContainerQuery(QueryFilter filter) throws SQLException {
        StringBuilder sql = new StringBuilder("""
                SELECT c.id, c.ts, a.name, a.uuid, w.name, c.x, c.y, c.z,
                       c.action, cm.name, im.name, c.amount, c.item_bytes, c.rolled_back
                FROM container_logs c
                JOIN actors a ON a.id = c.actor_id
                JOIN worlds w ON w.id = c.world_id
                JOIN materials cm ON cm.id = c.container_material_id
                JOIN materials im ON im.id = c.item_material_id
                WHERE 1=1
                """);
        List<Object> params = new ArrayList<>();
        appendCommonFilters(sql, params, "c", filter, false);

        sql.append(" ORDER BY c.ts ")
           .append(filter.ascending() ? "ASC" : "DESC")
           .append(", c.id ")
           .append(filter.ascending() ? "ASC" : "DESC")
           .append(" LIMIT ?");
        params.add(filter.limit());

        Connection conn = getReadConnection();
        List<ContainerLogEvent> results = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql.toString())) {
            bindParams(ps, params);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    results.add(new ContainerLogEvent(
                            rs.getLong(1),
                            rs.getLong(2),
                            rs.getString(3),
                            rs.getString(4),
                            rs.getString(5),
                            rs.getInt(6),
                            rs.getInt(7),
                            rs.getInt(8),
                            ActionType.fromId(rs.getInt(9)),
                            rs.getString(10),
                            rs.getString(11),
                            rs.getInt(12),
                            rs.getBytes(13),
                            rs.getInt(14) != 0
                    ));
                }
            }
        }
        return results;
    }

    private void appendCommonFilters(
            StringBuilder sql,
            List<Object> params,
            String alias,
            QueryFilter filter,
            boolean isBlockTable
    ) {
        if (filter.worldName() != null && !filter.worldName().isBlank()) {
            sql.append(" AND w.name = ?");
            params.add(filter.worldName());
        }
        if (filter.centerX() != null && filter.centerY() != null && filter.centerZ() != null && filter.radius() != null) {
            int r = filter.radius();
            sql.append(" AND ").append(alias).append(".x BETWEEN ? AND ?");
            params.add(filter.centerX() - r);
            params.add(filter.centerX() + r);
            sql.append(" AND ").append(alias).append(".y BETWEEN ? AND ?");
            params.add(filter.centerY() - r);
            params.add(filter.centerY() + r);
            sql.append(" AND ").append(alias).append(".z BETWEEN ? AND ?");
            params.add(filter.centerZ() - r);
            params.add(filter.centerZ() + r);
        }
        if (filter.sinceEpochMs() != null) {
            sql.append(" AND ").append(alias).append(".ts >= ?");
            params.add(filter.sinceEpochMs());
        }
        if (filter.actorFilter() != null && !filter.actorFilter().isBlank()) {
            sql.append(" AND LOWER(a.name) = LOWER(?)");
            params.add(filter.actorFilter());
        }
        if (!filter.actions().isEmpty()) {
            List<Integer> ids = filter.actions().stream()
                    .filter(a -> isBlockTable ? a.isBlockAction() : a.isContainerAction())
                    .map(ActionType::id)
                    .toList();
            if (ids.isEmpty()) {
                sql.append(" AND 1=0");
            } else {
                sql.append(" AND ").append(alias).append(".action IN (")
                   .append(String.join(",", ids.stream().map(i -> "?").toList()))
                   .append(")");
                params.addAll(ids);
            }
        }
        Set<String> mats = filter.materials();
        if (!mats.isEmpty()) {
            String placeholders = String.join(",", mats.stream().map(m -> "?").toList());
            if (isBlockTable) {
                sql.append(" AND (om.name IN (").append(placeholders).append(") OR nm.name IN (").append(placeholders).append("))");
                params.addAll(mats);
                params.addAll(mats);
            } else {
                sql.append(" AND (cm.name IN (").append(placeholders).append(") OR im.name IN (").append(placeholders).append("))");
                params.addAll(mats);
                params.addAll(mats);
            }
        }
        if (filter.rolledBackFilter() != null) {
            sql.append(" AND ").append(alias).append(".rolled_back = ?");
            params.add(filter.rolledBackFilter() ? 1 : 0);
        }
    }

    private void bindParams(PreparedStatement ps, List<Object> params) throws SQLException {
        for (int i = 0; i < params.size(); i++) {
            Object v = params.get(i);
            int idx = i + 1;
            if (v instanceof Integer iv) {
                ps.setInt(idx, iv);
            } else if (v instanceof Long lv) {
                ps.setLong(idx, lv);
            } else {
                ps.setString(idx, String.valueOf(v));
            }
        }
    }

    @Override
    public void markBlocksRolledBack(List<Long> ids, boolean rolledBack) {
        markRolledBack("block_logs", ids, rolledBack);
    }

    @Override
    public void markContainersRolledBack(List<Long> ids, boolean rolledBack) {
        markRolledBack("container_logs", ids, rolledBack);
    }

    private void markRolledBack(String table, List<Long> ids, boolean rolledBack) {
        if (ids == null || ids.isEmpty()) {
            return;
        }
        int flag = rolledBack ? 1 : 0;
        for (int i = 0; i < ids.size(); i += UPDATE_CHUNK_SIZE) {
            int end = Math.min(i + UPDATE_CHUNK_SIZE, ids.size());
            List<Long> chunk = ids.subList(i, end);
            String placeholders = String.join(",", chunk.stream().map(x -> "?").toList());
            String sql = switch (table) {
                case "block_logs" -> "UPDATE block_logs SET rolled_back = ? WHERE id IN (" + placeholders + ")";
                case "container_logs" -> "UPDATE container_logs SET rolled_back = ? WHERE id IN (" + placeholders + ")";
                default -> throw new IllegalArgumentException("Unexpected table: " + table);
            };
            synchronized (writerLock) {
                if (writerConnection == null) {
                    return;
                }
                try (PreparedStatement ps = writerConnection.prepareStatement(sql)) {
                    ps.setInt(1, flag);
                    for (int j = 0; j < chunk.size(); j++) {
                        ps.setLong(j + 2, chunk.get(j));
                    }
                    ps.executeUpdate();
                    writerConnection.commit();
                } catch (SQLException e) {
                    try {
                        writerConnection.rollback();
                    } catch (SQLException ex) {
                        e.addSuppressed(ex);
                    }
                    throw new IllegalStateException("Failed to update rolled_back flag in " + table, e);
                }
            }
        }
    }

    @Override
    public PurgeResult purgeOlderThan(long cutoffEpochMs, int batchSize) {
        int safeBatch = Math.max(100, Math.min(50_000, batchSize));
        long blockDeleted = 0;
        long containerDeleted = 0;
        int batches = 0;

        // Acquire/release writerLock per batch so live event writes are never starved during purge.
        while (!shuttingDown.get()) {
            int deleted = deleteBatch("block_logs", cutoffEpochMs, safeBatch);
            if (deleted <= 0) {
                break;
            }
            blockDeleted += deleted;
            batches++;
        }
        while (!shuttingDown.get()) {
            int deleted = deleteBatch("container_logs", cutoffEpochMs, safeBatch);
            if (deleted <= 0) {
                break;
            }
            containerDeleted += deleted;
            batches++;
        }
        return new PurgeResult(blockDeleted, containerDeleted, batches);
    }

    private int deleteBatch(String table, long cutoffEpochMs, int safeBatch) {
        // Query uses idx_block_ts / idx_container_ts directly without ORDER BY id mismatch.
        String sql = switch (table) {
            case "block_logs" -> "DELETE FROM block_logs WHERE id IN (SELECT id FROM block_logs WHERE ts < ? LIMIT ?)";
            case "container_logs" -> "DELETE FROM container_logs WHERE id IN (SELECT id FROM container_logs WHERE ts < ? LIMIT ?)";
            default -> throw new IllegalArgumentException("Unexpected table: " + table);
        };
        synchronized (writerLock) {
            if (writerConnection == null) {
                return 0;
            }
            try (PreparedStatement ps = writerConnection.prepareStatement(sql)) {
                ps.setLong(1, cutoffEpochMs);
                ps.setInt(2, safeBatch);
                int deleted = ps.executeUpdate();
                writerConnection.commit();
                return deleted;
            } catch (SQLException e) {
                try {
                    writerConnection.rollback();
                } catch (SQLException ex) {
                    e.addSuppressed(ex);
                }
                throw new IllegalStateException("Failed to purge old records from " + table, e);
            }
        }
    }

    @Override
    public StorageStatus status() {
        return runOnReader(() -> {
            long dbBytes = fileSize(dbPath);
            long walBytes = fileSize(Path.of(dbPath.toString() + "-wal"));
            String journalMode = "unknown";
            int schemaVersion = 0;
            long blockRows = 0L;
            long containerRows = 0L;

            Connection conn = getReadConnection();
            try (Statement stmt = conn.createStatement()) {
                try (ResultSet rs = stmt.executeQuery("PRAGMA journal_mode")) {
                    if (rs.next()) {
                        journalMode = rs.getString(1);
                    }
                }
                try (ResultSet rs = stmt.executeQuery("SELECT MAX(version) FROM schema_version")) {
                    if (rs.next()) {
                        schemaVersion = rs.getInt(1);
                    }
                }
                try (ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM block_logs")) {
                    if (rs.next()) {
                        blockRows = rs.getLong(1);
                    }
                }
                try (ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM container_logs")) {
                    if (rs.next()) {
                        containerRows = rs.getLong(1);
                    }
                }
            }
            return new StorageStatus(
                    dbBytes,
                    walBytes,
                    journalMode,
                    schemaVersion,
                    queue.size(),
                    queueCapacity,
                    droppedEvents.get(),
                    blockRows,
                    containerRows
            );
        });
    }

    private long fileSize(Path path) {
        try {
            return Files.exists(path) ? Files.size(path) : 0L;
        } catch (IOException ignored) {
            return 0L;
        }
    }

    @Override
    public void shutdown(long drainTimeoutMs) {
        shuttingDown.set(true);
        accepting.set(false);
        if (writerThread != null) {
            writerThread.interrupt();
            try {
                writerThread.join(Math.max(100L, drainTimeoutMs));
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
        // Final synchronous drain if anything remained after thread join timeout.
        drainDirect();

        if (readExecutor != null) {
            readExecutor.shutdown();
            try {
                if (!readExecutor.awaitTermination(2000L, TimeUnit.MILLISECONDS)) {
                    readExecutor.shutdownNow();
                }
            } catch (InterruptedException ignored) {
                readExecutor.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }

        for (Connection conn : readConnections) {
            try {
                if (!conn.isClosed()) {
                    conn.close();
                }
            } catch (SQLException ignored) {
                // Best effort on shutdown.
            }
        }
        readConnections.clear();

        synchronized (writerLock) {
            if (writerConnection != null) {
                try {
                    writerConnection.close();
                } catch (SQLException ignored) {
                    // Best effort on shutdown.
                }
                writerConnection = null;
            }
        }
    }

    @FunctionalInterface
    private interface SqlSupplier<T> {
        T get() throws SQLException;
    }
}
