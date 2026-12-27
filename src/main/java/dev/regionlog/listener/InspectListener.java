package dev.regionlog.listener;

import dev.regionlog.config.PluginConfig;
import dev.regionlog.model.LogEvent;
import dev.regionlog.model.QueryFilter;
import dev.regionlog.scheduler.TaskScheduler;
import dev.regionlog.storage.LogRepository;
import dev.regionlog.util.MessageFormatter;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Per-UUID read-only inspector mode triggered by clicking blocks.
 */
public final class InspectListener implements Listener {
    private final Set<UUID> inspectors = ConcurrentHashMap.newKeySet();
    private final LogRepository repository;
    private final TaskScheduler scheduler;
    private final Supplier<PluginConfig> configSupplier;

    public InspectListener(
            LogRepository repository,
            TaskScheduler scheduler,
            Supplier<PluginConfig> configSupplier
    ) {
        this.repository = repository;
        this.scheduler = scheduler;
        this.configSupplier = configSupplier;
    }

    public boolean toggle(UUID playerId) {
        if (inspectors.remove(playerId)) {
            return false;
        }
        inspectors.add(playerId);
        return true;
    }

    public boolean isInspecting(UUID playerId) {
        return inspectors.contains(playerId);
    }

    public void remove(UUID playerId) {
        inspectors.remove(playerId);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onInteract(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        Player player = event.getPlayer();
        if (!inspectors.contains(player.getUniqueId())) {
            return;
        }
        if (!player.hasPermission("regionlog.inspect") && !player.hasPermission("regionlog.admin")) {
            inspectors.remove(player.getUniqueId());
            MessageFormatter.sendMini(player, configSupplier.get().prefix() + "<yellow>Inspect mode disabled (permission revoked).</yellow>");
            return;
        }
        if (event.getAction() != Action.LEFT_CLICK_BLOCK && event.getAction() != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        Block block = event.getClickedBlock();
        if (block == null) {
            return;
        }
        event.setCancelled(true);

        String world = block.getWorld().getName();
        int x = block.getX();
        int y = block.getY();
        int z = block.getZ();
        int limit = configSupplier.get().defaultLookupLimit();
        String prefix = configSupplier.get().prefix();

        scheduler.runAsync(() -> {
            QueryFilter filter = new QueryFilter(
                    world, x, y, z, 0,
                    null, null, Set.of(), Set.of(), null, limit, false
            );
            List<LogEvent> events = repository.queryCombined(filter);
            scheduler.runEntity(player, () -> {
                if (events.isEmpty()) {
                    MessageFormatter.sendMini(player, prefix + "<gray>No records at <white>" + x + ", " + y + ", " + z + "</white> (" + world + ").</gray>");
                    return;
                }
                MessageFormatter.sendMini(player, prefix + "<aqua>History at <white>" + x + ", " + y + ", " + z + "</white> (" + events.size() + " latest):</aqua>");
                for (LogEvent log : events) {
                    MessageFormatter.sendMini(player, MessageFormatter.formatEvent(log));
                }
            }, null);
        });
    }
}
