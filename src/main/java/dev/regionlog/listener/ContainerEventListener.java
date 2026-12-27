package dev.regionlog.listener;

import dev.regionlog.config.PluginConfig;
import dev.regionlog.model.ActionType;
import dev.regionlog.model.ContainerLogEvent;
import dev.regionlog.storage.LogRepository;
import dev.regionlog.util.ContainerCoords;
import dev.regionlog.util.ItemSerializer;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Captures container item transactions (chests, double chests, barrels, shulkers, hoppers)
 * using immutable serialized item snapshots.
 */
public final class ContainerEventListener implements Listener {
    private static final Set<InventoryType> TRACKED_TYPES = EnumSet.of(
            InventoryType.CHEST,
            InventoryType.BARREL,
            InventoryType.SHULKER_BOX,
            InventoryType.HOPPER,
            InventoryType.DISPENSER,
            InventoryType.DROPPER
    );

    private final LogRepository repository;
    private final Supplier<PluginConfig> configSupplier;
    private final Map<String, Long> hopperThrottleMap = new ConcurrentHashMap<>();

    public ContainerEventListener(LogRepository repository, Supplier<PluginConfig> configSupplier) {
        this.repository = repository;
        this.configSupplier = configSupplier;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onInventoryClick(InventoryClickEvent event) {
        if (!configSupplier.get().trackContainer()) {
            return;
        }
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        Inventory top = event.getView().getTopInventory();
        if (!TRACKED_TYPES.contains(top.getType())) {
            return;
        }
        Location loc = ContainerCoords.normalize(top);
        if (loc == null || loc.getWorld() == null) {
            return;
        }

        Inventory clicked = event.getClickedInventory();
        if (clicked == null) {
            return;
        }

        ItemStack current = event.getCurrentItem();
        ItemStack cursor = event.getCursor();
        boolean clickedTop = clicked.equals(top);

        ActionType action = null;
        ItemStack sample = null;

        if (event.isShiftClick()) {
            if (clickedTop && hasItem(current)) {
                action = ActionType.CONTAINER_REMOVE;
                sample = current;
            } else if (!clickedTop && hasItem(current)) {
                action = ActionType.CONTAINER_ADD;
                sample = current;
            }
        } else if (clickedTop) {
            if (hasItem(cursor) && !hasItem(current)) {
                action = ActionType.CONTAINER_ADD;
                sample = cursor;
            } else if (hasItem(current) && !hasItem(cursor)) {
                action = ActionType.CONTAINER_REMOVE;
                sample = current;
            } else if (hasItem(current) && hasItem(cursor)) {
                // Swap: log removal of current item and addition of cursor item
                enqueueContainer(player.getName(), player.getUniqueId().toString(), loc,
                        top.getType(), ActionType.CONTAINER_REMOVE, current);
                enqueueContainer(player.getName(), player.getUniqueId().toString(), loc,
                        top.getType(), ActionType.CONTAINER_ADD, cursor);
                return;
            }
        }

        if (action != null && hasItem(sample)) {
            enqueueContainer(player.getName(), player.getUniqueId().toString(), loc,
                    top.getType(), action, sample);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onInventoryMoveItem(InventoryMoveItemEvent event) {
        PluginConfig cfg = configSupplier.get();
        if (!cfg.trackContainer() || !cfg.trackHopper()) {
            return;
        }
        ItemStack item = event.getItem();
        if (!hasItem(item)) {
            return;
        }

        Inventory source = event.getSource();
        Inventory dest = event.getDestination();
        long now = System.currentTimeMillis();

        if (TRACKED_TYPES.contains(source.getType())) {
            Location srcLoc = ContainerCoords.normalize(source);
            if (srcLoc != null && srcLoc.getWorld() != null && allowHopperLog(srcLoc, item.getType(), ActionType.CONTAINER_REMOVE, now, cfg.hopperThrottleMs())) {
                enqueueContainer("#hopper", null, srcLoc, source.getType(), ActionType.CONTAINER_REMOVE, item);
            }
        }
        if (TRACKED_TYPES.contains(dest.getType())) {
            Location dstLoc = ContainerCoords.normalize(dest);
            if (dstLoc != null && dstLoc.getWorld() != null && allowHopperLog(dstLoc, item.getType(), ActionType.CONTAINER_ADD, now, cfg.hopperThrottleMs())) {
                enqueueContainer("#hopper", null, dstLoc, dest.getType(), ActionType.CONTAINER_ADD, item);
            }
        }
    }

    private boolean allowHopperLog(Location loc, Material mat, ActionType action, long now, long throttleMs) {
        if (throttleMs <= 0L) {
            return true;
        }
        String key = loc.getWorld().getName() + ":" + loc.getBlockX() + ":" + loc.getBlockY() + ":" + loc.getBlockZ()
                + ":" + action.id() + ":" + mat.name();
        Long last = hopperThrottleMap.get(key);
        if (last != null && (now - last) < throttleMs) {
            return false;
        }
        // Keep map bounded in long-running servers
        if (hopperThrottleMap.size() > 10_000) {
            hopperThrottleMap.clear();
        }
        hopperThrottleMap.put(key, now);
        return true;
    }

    private void enqueueContainer(
            String actorName,
            String actorUuid,
            Location loc,
            InventoryType invType,
            ActionType action,
            ItemStack item
    ) {
        String containerMat = loc.getBlock().getType().name();
        if (containerMat.equals(Material.AIR.name())) {
            containerMat = invType.name();
        }
        byte[] bytes = ItemSerializer.serialize(item);
        repository.enqueue(ContainerLogEvent.create(
                System.currentTimeMillis(),
                actorName,
                actorUuid,
                loc.getWorld().getName(),
                loc.getBlockX(),
                loc.getBlockY(),
                loc.getBlockZ(),
                action,
                containerMat,
                item.getType().name(),
                Math.max(1, item.getAmount()),
                bytes
        ));
    }

    private boolean hasItem(ItemStack stack) {
        return stack != null && !stack.getType().isAir() && stack.getAmount() > 0;
    }
}
