package dev.regionlog.scheduler;

import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.plugin.Plugin;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Paper/Spigot fallback scheduler. This is the only class in RegionLog
 * permitted to call {@link Bukkit#getScheduler()}.
 */
public final class PaperTaskScheduler implements TaskScheduler {
    private final Plugin plugin;
    private final AtomicBoolean shuttingDown = new AtomicBoolean(false);

    public PaperTaskScheduler(Plugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean isFolia() {
        return false;
    }

    @Override
    public String modeName() {
        return "Paper";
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
        Bukkit.getScheduler().runTask(plugin, () -> {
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
        var handle = Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (!shuttingDown.get()) {
                task.run();
            }
        }, Math.max(1L, delayTicks));
        return handle::cancel;
    }

    @Override
    public void runRegion(World world, int chunkX, int chunkZ, Runnable task) {
        runGlobal(task);
    }

    @Override
    public ScheduledTaskHandle runRegionLater(World world, int chunkX, int chunkZ, Runnable task, long delayTicks) {
        return runGlobalLater(task, delayTicks);
    }

    @Override
    public void runEntity(Entity entity, Runnable task, Runnable retired) {
        if (shuttingDown.get()) {
            return;
        }
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (shuttingDown.get()) {
                return;
            }
            if (entity.isValid()) {
                task.run();
            } else if (retired != null) {
                retired.run();
            }
        });
    }

    @Override
    public void runAsync(Runnable task) {
        if (shuttingDown.get()) {
            return;
        }
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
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
        long initialTicks = Math.max(1L, initialDelayMs / 50L);
        long periodTicks = Math.max(1L, periodMs / 50L);
        var handle = Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, () -> {
            if (!shuttingDown.get()) {
                task.run();
            }
        }, initialTicks, periodTicks);
        return handle::cancel;
    }

    @Override
    public void cancelAll() {
        shuttingDown.set(true);
        Bukkit.getScheduler().cancelTasks(plugin);
    }
}
