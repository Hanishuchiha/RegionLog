package dev.regionlog.config;

import org.bukkit.configuration.file.FileConfiguration;

import java.nio.file.Path;

/**
 * Immutable configuration snapshot loaded from config.yml.
 * Safe to share across region, async, and writer threads without synchronization.
 */
public record PluginConfig(
        String storageFile,
        int busyTimeoutMs,
        int batchSize,
        long flushIntervalMs,
        int queueCapacity,
        int readThreads,
        long shutdownDrainTimeoutMs,
        int retentionDays,
        int purgeBatchSize,
        int maxLookupRadius,
        int maxRollbackRadius,
        int defaultLookupLimit,
        int maxQueryRows,
        int blocksPerTick,
        boolean trackBlock,
        boolean trackFire,
        boolean trackExplode,
        boolean trackPiston,
        boolean trackFluid,
        boolean trackContainer,
        boolean trackHopper,
        boolean trackEnderman,
        long hopperThrottleMs,
        String prefix
) {
    public static PluginConfig fromFile(FileConfiguration cfg) {
        String file = cfg.getString("storage.file", "regionlog.db").trim();
        if (file.isEmpty()) {
            file = "regionlog.db";
        }
        return new PluginConfig(
                file,
                clamp(cfg.getInt("storage.busy-timeout-ms", 5000), 100, 60_000),
                clamp(cfg.getInt("storage.batch-size", 256), 1, 5000),
                clampLong(cfg.getLong("storage.flush-interval-ms", 250L), 25L, 10_000L),
                clamp(cfg.getInt("storage.queue-capacity", 16384), 64, 1_000_000),
                clamp(cfg.getInt("storage.read-threads", 2), 1, 16),
                clampLong(cfg.getLong("storage.shutdown-drain-timeout-ms", 5000L), 500L, 60_000L),
                clamp(cfg.getInt("storage.retention-days", 30), 0, 3650),
                clamp(cfg.getInt("storage.purge-batch-size", 5000), 100, 50_000),
                clamp(cfg.getInt("limits.max-lookup-radius", 100), 1, 1000),
                clamp(cfg.getInt("limits.max-rollback-radius", 100), 1, 1000),
                clamp(cfg.getInt("limits.default-lookup-limit", 8), 1, 50),
                clamp(cfg.getInt("limits.max-query-rows", 50_000), 100, 500_000),
                clamp(cfg.getInt("limits.blocks-per-tick", 250), 1, 10_000),
                cfg.getBoolean("tracking.block", true),
                cfg.getBoolean("tracking.fire", true),
                cfg.getBoolean("tracking.explode", true),
                cfg.getBoolean("tracking.piston", true),
                cfg.getBoolean("tracking.fluid", true),
                cfg.getBoolean("tracking.container", true),
                cfg.getBoolean("tracking.hopper", true),
                cfg.getBoolean("tracking.enderman", true),
                clampLong(cfg.getLong("tracking.hopper-throttle-ms", 500L), 0L, 60_000L),
                cfg.getString("messages.prefix", "<gray>[<aqua>RegionLog</aqua>]</gray> ")
        );
    }

    /**
     * Resolves {@code configuredPath} safely inside {@code baseDir}, rejecting path traversal
     * or absolute paths that escape the plugin data folder.
     */
    public static Path resolveConfinedPath(Path baseDir, String configuredPath) {
        if (configuredPath == null || configuredPath.isBlank()) {
            throw new IllegalArgumentException("storage.file cannot be empty.");
        }
        Path normalizedBase = baseDir.toAbsolutePath().normalize();
        Path resolved = normalizedBase.resolve(configuredPath.trim()).normalize();
        if (!resolved.startsWith(normalizedBase) || resolved.equals(normalizedBase)) {
            throw new IllegalArgumentException("storage.file must stay inside the plugin data folder: " + configuredPath);
        }
        return resolved;
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static long clampLong(long value, long min, long max) {
        return Math.max(min, Math.min(max, value));
    }
}
