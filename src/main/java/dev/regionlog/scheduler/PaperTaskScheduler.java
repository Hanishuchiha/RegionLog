package dev.regionlog.scheduler;

import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.plugin.Plugin;

/**
 * Paper/Spigot fallback scheduler. This is the only class in RegionLog
 * permitted to call {@link Bukkit#getScheduler()}.
 */
public final class PaperTaskScheduler implements TaskScheduler {
    private final Plugin plugin;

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
    public void runGlobal(Runnable task) {
        Bukkit.getScheduler().runTask(plugin, task);
    }

    @Override
    public ScheduledTaskHandle runGlobalLater(Runnable task, long delayTicks) {
        var handle = Bukkit.getScheduler().runTaskLater(plugin, task, Math.max(1L, delayTicks));
        return handle::cancel;
    }

    @Override
    public void runRegion(World world, int chunkX, int chunkZ, Runnable task) {
        Bukkit.getScheduler().runTask(plugin, task);
    }

    @Override
    public void runEntity(Entity entity, Runnable task, Runnable retired) {
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (entity.isValid()) {
                task.run();
            } else if (retired != null) {
                retired.run();
            }
        });
    }

    @Override
    public void runAsync(Runnable task) {
        Bukkit.getScheduler().runTaskAsynchronously(plugin, task);
    }

    @Override
    public ScheduledTaskHandle runAsyncTimer(Runnable task, long initialDelayMs, long periodMs) {
        long initialTicks = Math.max(1L, initialDelayMs / 50L);
        long periodTicks = Math.max(1L, periodMs / 50L);
        var handle = Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, task, initialTicks, periodTicks);
        return handle::cancel;
    }

    @Override
    public void cancelAll() {
        Bukkit.getScheduler().cancelTasks(plugin);
    }
}
