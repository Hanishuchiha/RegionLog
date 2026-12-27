package dev.regionlog.scheduler;

import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.plugin.Plugin;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Folia-native scheduler implementation using GlobalRegionScheduler,
 * RegionScheduler, EntityScheduler, and AsyncScheduler.
 */
public final class FoliaTaskScheduler implements TaskScheduler {
    private final Plugin plugin;
    private final AtomicBoolean shuttingDown = new AtomicBoolean(false);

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
    public boolean isShuttingDown() {
        return shuttingDown.get();
    }

    @Override
    public void runGlobal(Runnable task) {
        if (shuttingDown.get()) {
            return;
        }
        Bukkit.getGlobalRegionScheduler().execute(plugin, () -> {
            if (!shuttingDown.get()) {
                task.run();
            }
        });
    }

    @Override
    public ScheduledTaskHandle runGlobalLater(Runnable task, long delayTicks) {
        if (shuttingDown.get()) {
            return ScheduledTaskHandle.NOOP;
        }
        long safeDelay = Math.max(1L, delayTicks);
        var handle = Bukkit.getGlobalRegionScheduler().runDelayed(plugin, t -> {
            if (!shuttingDown.get()) {
                task.run();
            }
        }, safeDelay);
        return handle::cancel;
    }

    @Override
    public void runRegion(World world, int chunkX, int chunkZ, Runnable task) {
        if (shuttingDown.get()) {
            return;
        }
        Bukkit.getRegionScheduler().execute(plugin, world, chunkX, chunkZ, () -> {
            if (!shuttingDown.get()) {
                task.run();
            }
        });
    }

    @Override
    public ScheduledTaskHandle runRegionLater(World world, int chunkX, int chunkZ, Runnable task, long delayTicks) {
        if (shuttingDown.get()) {
            return ScheduledTaskHandle.NOOP;
        }
        long safeDelay = Math.max(1L, delayTicks);
        var handle = Bukkit.getRegionScheduler().runDelayed(plugin, world, chunkX, chunkZ, t -> {
            if (!shuttingDown.get()) {
                task.run();
            }
        }, safeDelay);
        return handle::cancel;
    }

    @Override
    public void runEntity(Entity entity, Runnable task, Runnable retired) {
        if (shuttingDown.get()) {
            return;
        }
        var scheduled = entity.getScheduler().run(plugin, t -> {
            if (!shuttingDown.get()) {
                task.run();
            }
        }, retired);
        if (scheduled == null && retired != null && !shuttingDown.get()) {
            retired.run();
        }
    }

    @Override
    public void runAsync(Runnable task) {
        if (shuttingDown.get()) {
            return;
        }
        Bukkit.getAsyncScheduler().runNow(plugin, t -> {
            if (!shuttingDown.get()) {
                task.run();
            }
        });
    }

    @Override
    public ScheduledTaskHandle runAsyncTimer(Runnable task, long initialDelayMs, long periodMs) {
        if (shuttingDown.get()) {
            return ScheduledTaskHandle.NOOP;
        }
        long safeInitial = Math.max(1L, initialDelayMs);
        long safePeriod = Math.max(1L, periodMs);
        var handle = Bukkit.getAsyncScheduler().runAtFixedRate(
                plugin, t -> {
                    if (!shuttingDown.get()) {
                        task.run();
                    }
                }, safeInitial, safePeriod, TimeUnit.MILLISECONDS
        );
        return handle::cancel;
    }

    @Override
    public void cancelAll() {
        shuttingDown.set(true);
        Bukkit.getGlobalRegionScheduler().cancelTasks(plugin);
        Bukkit.getAsyncScheduler().cancelTasks(plugin);
    }
}
