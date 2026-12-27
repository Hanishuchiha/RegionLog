package dev.regionlog.storage;

import dev.regionlog.model.ActionType;
import dev.regionlog.model.BlockLogEvent;
import dev.regionlog.model.ContainerLogEvent;
import dev.regionlog.model.LogEvent;
import dev.regionlog.model.QueryFilter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqliteLogRepositoryTest {

    @TempDir
    Path tempDir;

    private SqliteLogRepository createRepo(Path db, int queueCapacity) {
        SqliteLogRepository repo = new SqliteLogRepository(
                db, 5000, 64, 50, queueCapacity, 2, Logger.getLogger("RegionLogTest")
        );
        repo.initialize();
        return repo;
    }

    @Test
    void initializesWalAndSchemaVersion() throws Exception {
        Path db = tempDir.resolve("wal-test.db");
        SqliteLogRepository repo = createRepo(db, 256);
        try {
            StorageStatus status = repo.status();
            assertEquals("wal", status.journalMode().toLowerCase());
            assertEquals(1, status.schemaVersion());
            assertEquals(0L, status.blockRows());
            assertEquals(0L, status.containerRows());

            // Verify composite performance indexes exist on both tables.
            try (var conn = new org.sqlite.JDBC().connect("jdbc:sqlite:" + db.toAbsolutePath(), new java.util.Properties());
                 var stmt = conn.createStatement();
                 var rs = stmt.executeQuery("SELECT name FROM sqlite_master WHERE type='index'")) {
                Set<String> indexes = new java.util.HashSet<>();
                while (rs.next()) {
                    indexes.add(rs.getString(1));
                }
                assertTrue(indexes.contains("idx_block_world_ts_xz"));
                assertTrue(indexes.contains("idx_block_rb_world_ts"));
                assertTrue(indexes.contains("idx_container_world_ts_xz"));
                assertTrue(indexes.contains("idx_container_rb_world_ts"));
            }
        } finally {
            repo.shutdown(2000L);
        }
    }

    @Test
    void batchesWritesAndDrainsOnShutdown() {
        Path db = tempDir.resolve("batch-drain.db");
        SqliteLogRepository repo = createRepo(db, 1024);
        long now = System.currentTimeMillis();
        for (int i = 0; i < 150; i++) {
            assertTrue(repo.enqueue(BlockLogEvent.create(
                    now + i, "Alice", "00000000-0000-0000-0000-000000000001",
                    "world", i, 64, 0, ActionType.BLOCK_PLACE,
                    "AIR", null, "STONE", "minecraft:stone"
            )));
        }
        repo.enqueue(ContainerLogEvent.create(
                now + 200, "Alice", "00000000-0000-0000-0000-000000000001",
                "world", 1, 64, 1, ActionType.CONTAINER_ADD,
                "CHEST", "DIAMOND", 5, new byte[]{1, 2, 3}
        ));
        repo.shutdown(5000L);

        SqliteLogRepository reopened = createRepo(db, 256);
        try {
            StorageStatus st = reopened.status();
            assertEquals(150L, st.blockRows());
            assertEquals(1L, st.containerRows());
        } finally {
            reopened.shutdown(2000L);
        }
    }

    @Test
    void rolledBackFlagIdempotencyAndChunkedPurgeForBlocksAndContainers() {
        Path db = tempDir.resolve("purge-rb.db");
        SqliteLogRepository repo = createRepo(db, 2048);
        try {
            long oldTs = 1_000_000L;
            long newTs = 2_000_000L;
            for (int i = 0; i < 250; i++) {
                repo.enqueue(BlockLogEvent.create(
                        oldTs + i, "Bob", null, "world", i, 64, 0,
                        ActionType.BLOCK_BREAK, "DIRT", null, "AIR", null
                ));
            }
            for (int i = 0; i < 120; i++) {
                repo.enqueue(ContainerLogEvent.create(
                        oldTs + i, "Bob", null, "world", i, 64, 5,
                        ActionType.CONTAINER_REMOVE, "CHEST", "IRON_INGOT", 1, new byte[]{9, 8}
                ));
            }
            repo.enqueue(BlockLogEvent.create(
                    newTs, "Bob", null, "world", 10, 64, 10,
                    ActionType.BLOCK_PLACE, "AIR", null, "OAK_PLANKS", null
            ));
            repo.enqueue(ContainerLogEvent.create(
                    newTs, "Bob", null, "world", 10, 64, 10,
                    ActionType.CONTAINER_ADD, "CHEST", "EMERALD", 3, new byte[]{7, 6}
            ));
            repo.flushNow();

            QueryFilter blockFilter = new QueryFilter("world", null, null, null, null, null, null, Set.of(), Set.of(), false, 1000, true);
            List<BlockLogEvent> blocksBefore = repo.queryBlocks(blockFilter);
            assertEquals(251, blocksBefore.size());
            long latestBlockId = blocksBefore.getLast().id();
            repo.markBlocksRolledBack(List.of(latestBlockId), true);
            assertEquals(250, repo.queryBlocks(blockFilter).size());
            assertEquals(1, repo.queryBlocks(blockFilter.withRolledBack(true)).size());

            List<ContainerLogEvent> containersBefore = repo.queryContainers(blockFilter);
            assertEquals(121, containersBefore.size());
            long latestContainerId = containersBefore.getLast().id();
            repo.markContainersRolledBack(List.of(latestContainerId), true);
            assertEquals(120, repo.queryContainers(blockFilter).size());
            assertEquals(1, repo.queryContainers(blockFilter.withRolledBack(true)).size());

            PurgeResult purge = repo.purgeOlderThan(1_500_000L, 100);
            assertEquals(250L, purge.blockRowsDeleted());
            assertEquals(120L, purge.containerRowsDeleted());
            assertEquals(5, purge.batchesExecuted());
            assertEquals(1L, repo.status().blockRows());
            assertEquals(1L, repo.status().containerRows());
        } finally {
            repo.shutdown(2000L);
        }
    }

    @Test
    void doesNotPoisonLookupCachesWhenCommitFails() {
        Path db = tempDir.resolve("cache-poison.db");
        SqliteLogRepository repo = createRepo(db, 256);
        try {
            AtomicBoolean shouldFail = new AtomicBoolean(true);
            repo.beforeCommitHook = () -> {
                if (shouldFail.getAndSet(false)) {
                    throw new RuntimeException("Simulated commit failure");
                }
            };

            repo.enqueue(BlockLogEvent.create(
                    50_000L, "GhostActor", null, "world", 1, 64, 1,
                    ActionType.BLOCK_PLACE, "AIR", null, "STONE", null
            ));
            repo.flushNow();

            assertFalse(repo.isActorCached("GhostActor"));
            assertEquals(1L, repo.status().droppedEvents());
            assertEquals(0L, repo.status().blockRows());

            // Subsequent valid commit succeeds and populates cache cleanly.
            repo.enqueue(BlockLogEvent.create(
                    50_001L, "GhostActor", null, "world", 1, 64, 1,
                    ActionType.BLOCK_PLACE, "AIR", null, "STONE", null
            ));
            repo.flushNow();

            assertTrue(repo.isActorCached("GhostActor"));
            assertEquals(1L, repo.status().blockRows());
        } finally {
            repo.shutdown(2000L);
        }
    }

    @Test
    void incrementsDroppedEventsWhenQueueIsFull() {
        Path db = tempDir.resolve("queue-full.db");
        // Tiny queue capacity (16) and slow flush interval so rapid enqueue overflows cleanly.
        SqliteLogRepository repo = new SqliteLogRepository(
                db, 5000, 16, 2000, 16, 1, Logger.getLogger("RegionLogTest")
        );
        repo.initialize();
        try {
            int accepted = 0;
            int rejected = 0;
            for (int i = 0; i < 500; i++) {
                boolean ok = repo.enqueue(BlockLogEvent.create(
                        i, "Spammer", null, "world", i, 64, 0,
                        ActionType.BLOCK_PLACE, "AIR", null, "STONE", null
                ));
                if (ok) accepted++;
                else rejected++;
            }
            assertTrue(rejected > 0, "Expected bounded queue to reject overflow events");
            assertTrue(repo.status().droppedEvents() >= rejected);
            assertEquals(500, accepted + rejected);
        } finally {
            repo.shutdown(2000L);
        }
    }

    @Test
    void queryCombinedAppliesDeterministicTieBreakingAndLimits() {
        Path db = tempDir.resolve("combined-order.db");
        SqliteLogRepository repo = createRepo(db, 256);
        try {
            long ts = 100_000L;
            repo.enqueue(BlockLogEvent.create(ts, "Eve", null, "world", 0, 64, 0, ActionType.BLOCK_PLACE, "AIR", null, "STONE", null));
            repo.enqueue(ContainerLogEvent.create(ts, "Eve", null, "world", 0, 64, 0, ActionType.CONTAINER_ADD, "CHEST", "DIAMOND", 1, new byte[]{1}));
            repo.enqueue(BlockLogEvent.create(ts + 10, "Eve", null, "world", 1, 64, 0, ActionType.BLOCK_BREAK, "STONE", null, "AIR", null));
            repo.flushNow();

            QueryFilter asc = new QueryFilter("world", null, null, null, null, null, null, Set.of(), Set.of(), null, 3, true);
            List<LogEvent> ascEvents = repo.queryCombined(asc);
            assertEquals(3, ascEvents.size());
            assertEquals(ts, ascEvents.get(0).timestampMs());
            assertTrue(ascEvents.get(0) instanceof BlockLogEvent);
            assertTrue(ascEvents.get(1) instanceof ContainerLogEvent);
            assertEquals(ts + 10, ascEvents.get(2).timestampMs());

            QueryFilter limitedDesc = new QueryFilter("world", null, null, null, null, null, null, Set.of(), Set.of(), null, 2, false);
            List<LogEvent> descEvents = repo.queryCombined(limitedDesc);
            assertEquals(2, descEvents.size());
            assertEquals(ts + 10, descEvents.get(0).timestampMs());
            assertTrue(descEvents.get(1) instanceof ContainerLogEvent);
        } finally {
            repo.shutdown(2000L);
        }
    }

    @Test
    void flushNowPreservesFifoOrderingWithBackgroundWriter() {
        Path db = tempDir.resolve("fifo-flush.db");
        SqliteLogRepository repo = createRepo(db, 1024);
        try {
            for (int i = 0; i < 100; i++) {
                repo.enqueue(BlockLogEvent.create(
                        1_000L + i, "OrderUser", null, "world", i, 64, 0,
                        ActionType.BLOCK_PLACE, "AIR", null, "STONE", null
                ));
                if (i % 20 == 0) {
                    repo.flushNow();
                }
            }
            repo.flushNow();

            QueryFilter filter = new QueryFilter("world", null, null, null, null, null, "OrderUser", Set.of(), Set.of(), null, 200, true);
            List<BlockLogEvent> rows = repo.queryBlocks(filter);
            assertEquals(100, rows.size());
            for (int i = 0; i < 100; i++) {
                assertEquals(i, rows.get(i).x());
                assertEquals(1_000L + i, rows.get(i).timestampMs());
            }
        } finally {
            repo.shutdown(2000L);
        }
    }

    @Test
    void failedInitializeLeavesRepositoryUnstarted() throws Exception {
        Path dirAsDb = tempDir.resolve("not-a-file");
        Files.createDirectories(dirAsDb);
        SqliteLogRepository repo = new SqliteLogRepository(
                dirAsDb, 1000, 16, 50, 64, 1, Logger.getLogger("RegionLogTest")
        );
        assertThrows(IllegalStateException.class, repo::initialize);
    }

    @Test
    void handlesConcurrentReadsAndWritesAndSqlInjectionPayloads() throws InterruptedException {
        Path db = tempDir.resolve("concurrent-sqli.db");
        SqliteLogRepository repo = createRepo(db, 2048);
        String injection = "'; DROP TABLE block_logs; --";
        try {
            repo.enqueue(BlockLogEvent.create(
                    10_000L, injection, null, "world", 0, 64, 0,
                    ActionType.BLOCK_PLACE, "AIR", injection, "STONE", injection
            ));
            repo.flushNow();

            QueryFilter sqliFilter = new QueryFilter("world", null, null, null, null, null, injection, Set.of(), Set.of(), null, 50, false);
            List<BlockLogEvent> matched = repo.queryBlocks(sqliFilter);
            assertEquals(1, matched.size());
            assertEquals(injection, matched.getFirst().actorName());

            int threads = 4;
            CountDownLatch latch = new CountDownLatch(threads);
            AtomicInteger readErrors = new AtomicInteger(0);
            var pool = Executors.newFixedThreadPool(threads);
            for (int t = 0; t < threads; t++) {
                int tid = t;
                pool.submit(() -> {
                    try {
                        for (int i = 0; i < 40; i++) {
                            repo.enqueue(BlockLogEvent.create(
                                    20_000L + i, "User" + tid, null, "world", i, 64, tid,
                                    ActionType.BLOCK_PLACE, "AIR", null, "STONE", null
                            ));
                            repo.queryBlocks(new QueryFilter("world", null, null, null, null, null, null, Set.of(), Set.of(), null, 10, false));
                        }
                    } catch (Throwable e) {
                        readErrors.incrementAndGet();
                    } finally {
                        latch.countDown();
                    }
                });
            }
            assertTrue(latch.await(15, TimeUnit.SECONDS));
            pool.shutdown();
            repo.flushNow();
            assertEquals(0, readErrors.get());
            assertFalse(repo.status().blockRows() < 161L);
        } finally {
            repo.shutdown(2000L);
        }
    }
}
