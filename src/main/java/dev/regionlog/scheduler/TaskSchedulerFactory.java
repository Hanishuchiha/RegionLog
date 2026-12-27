package dev.regionlog.scheduler;

import org.bukkit.plugin.Plugin;

/**
 * Detects whether the server is running Folia's regionized tick engine at runtime.
 */
public final class TaskSchedulerFactory {
    private static final boolean FOLIA_PRESENT = detectFolia();

    private TaskSchedulerFactory() {
    }

    public static boolean isFoliaServer() {
        return FOLIA_PRESENT;
    }

    public static TaskScheduler create(Plugin plugin) {
        return FOLIA_PRESENT ? new FoliaTaskScheduler(plugin) : new PaperTaskScheduler(plugin);
    }

    private static boolean detectFolia() {
        try {
            Class.forName("io.papermc.paper.threadedregions.RegionizedServer");
            return true;
        } catch (ClassNotFoundException ignored) {
            return false;
        }
    }
}
