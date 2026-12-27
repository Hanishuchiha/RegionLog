package dev.regionlog.scheduler;

import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.plugin.Plugin;

import java.util.concurrent.TimeUnit;

/**
 * Folia-native scheduler implementation using GlobalRegionScheduler,
 * RegionScheduler, EntityScheduler, and AsyncScheduler.
 */
public final class FoliaTaskScheduler implements TaskScheduler {
    private final Plugin plugin;

    public FoliaTaskScheduler(Plugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean isFolia() {
        return true;
    }

    @Override
    public String modeName() {
        return "Folia";
    }

    @Override
    public void runGlobal(Runnable task) {
        Bukkit.getGlobalRegionScheduler().execute(plugin, task);
    }

    @Override
    public ScheduledTaskHandle runGlobalLater(Runnable task, long delayTicks) {
        long safeDelay = Math.max(1L, delayTicks);
        var handle = Bukkit.getGlobalRegionScheduler().runDelayed(plugin, t -> task.run(), safeDelay);
        return handle::cancel;
    }

    @Override
    public void runRegion(World world, int chunkX, int chunkZ, Runnable task) {
        Bukkit.getRegionScheduler().execute(plugin, world, chunkX, chunkZ, task);
    }

    @Override
    public void runEntity(Entity entity, Runnable task, Runnable retired) {
        var scheduled = entity.getScheduler().run(plugin, t -> task.run(), retired);
        if (scheduled == null && retired != null) {
            retired.run();
        }
    }

    @Override
    public void runAsync(Runnable task) {
        Bukkit.getAsyncScheduler().runNow(plugin, t -> task.run());
    }

    @Override
    public ScheduledTaskHandle runAsyncTimer(Runnable task, long initialDelayMs, long periodMs) {
        long safeInitial = Math.max(1L, initialDelayMs);
        long safePeriod = Math.max(1L, periodMs);
        var handle = Bukkit.getAsyncScheduler().runAtFixedRate(
                plugin, t -> task.run(), safeInitial, safePeriod, TimeUnit.MILLISECONDS
        );
        return handle::cancel;
    }

    @Override
    public void cancelAll() {
        Bukkit.getGlobalRegionScheduler().cancelTasks(plugin);
        Bukkit.getAsyncScheduler().cancelTasks(plugin);
    }
}
