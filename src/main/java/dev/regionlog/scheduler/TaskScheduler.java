package dev.regionlog.scheduler;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;

/**
 * Region-safe task scheduling abstraction supporting both Folia and Paper servers.
 * All plugin code outside {@link PaperTaskScheduler} must use this interface.
 */
public interface TaskScheduler {

    boolean isFolia();

    String modeName();

    void runGlobal(Runnable task);

    ScheduledTaskHandle runGlobalLater(Runnable task, long delayTicks);

    void runRegion(World world, int chunkX, int chunkZ, Runnable task);

    ScheduledTaskHandle runRegionLater(World world, int chunkX, int chunkZ, Runnable task, long delayTicks);

    default void runRegion(Location location, Runnable task) {
        World world = location.getWorld();
        if (world == null) {
            return;
        }
        runRegion(world, location.getBlockX() >> 4, location.getBlockZ() >> 4, task);
    }

    void runEntity(Entity entity, Runnable task, Runnable retired);

    void runAsync(Runnable task);

    ScheduledTaskHandle runAsyncTimer(Runnable task, long initialDelayMs, long periodMs);

    boolean isShuttingDown();

    void cancelAll();
}
