package dev.regionlog.storage;

import dev.regionlog.model.ActionType;
import dev.regionlog.model.BlockLogEvent;
import dev.regionlog.model.ContainerLogEvent;
import dev.regionlog.model.QueryFilter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
    void initializesWalAndSchemaVersion() {
        Path db = tempDir.resolve("wal-test.db");
        SqliteLogRepository repo = createRepo(db, 256);
        try {
            StorageStatus status = repo.status();
            assertEquals("wal", status.journalMode().toLowerCase());
            assertEquals(1, status.schemaVersion());
            assertEquals(0L, status.blockRows());
            assertEquals(0L, status.containerRows());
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

        // Reopen and verify every event drained safely before shutdown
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
    void rolledBackFlagIdempotencyAndChunkedPurge() {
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
            repo.enqueue(BlockLogEvent.create(
                    newTs, "Bob", null, "world", 10, 64, 10,
                    ActionType.BLOCK_PLACE, "AIR", null, "OAK_PLANKS", null
            ));
            repo.flushNow();

            QueryFilter allFilter = new QueryFilter("world", null, null, null, null, null, null, Set.of(), Set.of(), false, 1000, true);
            List<BlockLogEvent> before = repo.queryBlocks(allFilter);
            assertEquals(251, before.size());

            long latestId = before.getLast().id();
            repo.markBlocksRolledBack(List.of(latestId), true);

            List<BlockLogEvent> notRolledBack = repo.queryBlocks(allFilter);
            assertEquals(250, notRolledBack.size());
            List<BlockLogEvent> onlyRolledBack = repo.queryBlocks(allFilter.withRolledBack(true));
            assertEquals(1, onlyRolledBack.size());
            assertEquals(latestId, onlyRolledBack.getFirst().id());

            PurgeResult purge = repo.purgeOlderThan(1_500_000L, 100);
            assertEquals(250L, purge.blockRowsDeleted());
            assertEquals(3, purge.batchesExecuted());
            assertEquals(1L, repo.status().blockRows());
        } finally {
            repo.shutdown(2000L);
        }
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
