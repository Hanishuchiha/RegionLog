package dev.regionlog;

import dev.regionlog.command.RegionLogCommand;
import dev.regionlog.config.PluginConfig;
import dev.regionlog.listener.BlockEventListener;
import dev.regionlog.listener.ContainerEventListener;
import dev.regionlog.listener.InspectListener;
import dev.regionlog.rollback.RollbackService;
import dev.regionlog.scheduler.TaskScheduler;
import dev.regionlog.scheduler.TaskSchedulerFactory;
import dev.regionlog.storage.LogRepository;
import dev.regionlog.storage.PurgeResult;
import dev.regionlog.storage.SqliteLogRepository;
import org.bukkit.command.PluginCommand;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * RegionLog entrypoint supporting both Folia and Paper servers.
 */
public final class RegionLogPlugin extends JavaPlugin {
    private static final long RETENTION_CHECK_INTERVAL_MS = TimeUnit.HOURS.toMillis(6);

    private final AtomicReference<PluginConfig> configRef = new AtomicReference<>();

    private TaskScheduler scheduler;
    private LogRepository repository;
    private InspectListener inspectListener;
    private RollbackService rollbackService;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        PluginConfig cfg = PluginConfig.fromFile(getConfig());
        configRef.set(cfg);

        this.scheduler = TaskSchedulerFactory.create(this);

        Path dbPath = PluginConfig.resolveConfinedPath(getDataFolder().toPath(), cfg.storageFile());
        this.repository = new SqliteLogRepository(
                dbPath,
                cfg.busyTimeoutMs(),
                cfg.batchSize(),
                cfg.flushIntervalMs(),
                cfg.queueCapacity(),
                cfg.readThreads(),
                getLogger()
        );
        this.repository.initialize();

        this.inspectListener = new InspectListener(repository, scheduler, configRef::get);
        this.rollbackService = new RollbackService(repository, scheduler, configRef::get);

        var pm = getServer().getPluginManager();
        pm.registerEvents(new BlockEventListener(repository, configRef::get), this);
        pm.registerEvents(new ContainerEventListener(repository, scheduler, configRef::get), this);
        pm.registerEvents(inspectListener, this);
        pm.registerEvents(new Listener() {
            @EventHandler
            public void onQuit(PlayerQuitEvent event) {
                inspectListener.remove(event.getPlayer().getUniqueId());
            }
        }, this);

        PluginCommand cmd = getCommand("regionlog");
        if (cmd != null) {
            RegionLogCommand executor = new RegionLogCommand(
                    repository,
                    scheduler,
                    inspectListener,
                    rollbackService,
                    configRef::get,
                    this::reloadPluginConfig
            );
            cmd.setExecutor(executor);
            cmd.setTabCompleter(executor);
        } else {
            getLogger().warning("Command 'regionlog' missing from plugin.yml!");
        }

        // Schedule automatic chunked retention purges when storage.retention-days > 0.
        scheduler.runAsyncTimer(() -> {
            PluginConfig current = configRef.get();
            if (current.retentionDays() <= 0 || scheduler.isShuttingDown()) {
                return;
            }
            long cutoff = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(current.retentionDays());
            PurgeResult result = repository.purgeOlderThan(cutoff, current.purgeBatchSize());
            if (result.totalDeleted() > 0) {
                getLogger().info("Retention purge removed " + result.blockRowsDeleted() + " block row(s) and "
                        + result.containerRowsDeleted() + " container row(s).");
            }
        }, TimeUnit.MINUTES.toMillis(5), RETENTION_CHECK_INTERVAL_MS);

        getLogger().info("RegionLog enabled in " + scheduler.modeName()
                + " mode (SQLite WAL: " + dbPath.getFileName() + ").");
    }

    @Override
    public void onDisable() {
        if (scheduler != null) {
            scheduler.cancelAll();
        }
        if (repository != null) {
            PluginConfig cfg = configRef.get();
            long drainTimeout = cfg != null ? cfg.shutdownDrainTimeoutMs() : 5000L;
            repository.shutdown(drainTimeout);
        }
        getLogger().info("RegionLog disabled cleanly.");
    }

    public void reloadPluginConfig() {
        reloadConfig();
        configRef.set(PluginConfig.fromFile(getConfig()));
    }
}
