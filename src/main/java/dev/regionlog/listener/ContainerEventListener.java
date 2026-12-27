package dev.regionlog.listener;

import dev.regionlog.config.PluginConfig;
import dev.regionlog.model.ActionType;
import dev.regionlog.model.ContainerLogEvent;
import dev.regionlog.scheduler.TaskScheduler;
import dev.regionlog.storage.LogRepository;
import dev.regionlog.util.ContainerCoords;
import dev.regionlog.util.ContainerDeltaHelper;
import dev.regionlog.util.ItemSerializer;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * Captures exact container item transactions (chests, double chests, barrels, shulkers, hoppers)
 * using coalesced before/after inventory snapshots keyed by canonical container coordinate.
 * Multiple same-tick interactions on the same container share a single baseline snapshot and
 * emit one net delta (omitting zero-delta round trips like 64-&gt;0-&gt;64).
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

    private static final int MAX_THROTTLE_ENTRIES = 10_000;

    private final LogRepository repository;
    private final TaskScheduler scheduler;
    private final Supplier<PluginConfig> configSupplier;
    private final Map<HopperThrottleKey, Long> hopperThrottleMap = new ConcurrentHashMap<>();
    private final Map<ContainerKey, PendingSnapshot> pendingSnapshots = new ConcurrentHashMap<>();

    public ContainerEventListener(
            LogRepository repository,
            TaskScheduler scheduler,
            Supplier<PluginConfig> configSupplier
    ) {
        this.repository = repository;
        this.scheduler = scheduler;
        this.configSupplier = configSupplier;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onInventoryClick(InventoryClickEvent event) {
        if (!configSupplier.get().trackContainer()) {
            return;
        }
        if (event.getAction() == InventoryAction.NOTHING) {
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
        scheduleSnapshotDiff(player.getName(), player.getUniqueId().toString(), loc, top);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onInventoryDrag(InventoryDragEvent event) {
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
        int topSize = top.getSize();
        boolean touchesTop = false;
        for (int rawSlot : event.getRawSlots()) {
            if (rawSlot < topSize) {
                touchesTop = true;
                break;
            }
        }
        if (!touchesTop) {
            return;
        }
        Location loc = ContainerCoords.normalize(top);
        if (loc == null || loc.getWorld() == null) {
            return;
        }
        scheduleSnapshotDiff(player.getName(), player.getUniqueId().toString(), loc, top);
    }

    private void scheduleSnapshotDiff(String actorName, String actorUuid, Location loc, Inventory top) {
        World world = loc.getWorld();
        String worldName = world.getName();
        int bx = loc.getBlockX();
        int by = loc.getBlockY();
        int bz = loc.getBlockZ();
        ContainerKey key = new ContainerKey(worldName, bx, by, bz);

        // Coalesce multiple same-tick clicks: capture baseline snapshot ONLY if none is pending.
        // Actor is kept as the first interacting player in that tick window (documented baseline).
        AtomicBoolean created = new AtomicBoolean(false);
        PendingSnapshot pending = pendingSnapshots.computeIfAbsent(key, k -> {
            created.set(true);
            String containerMat = loc.getBlock().getType().name();
            if (containerMat.equals(Material.AIR.name())) {
                containerMat = top.getType().name();
            }
            return new PendingSnapshot(actorName, actorUuid, containerMat, cloneContents(top.getContents()));
        });
        if (!created.get()) {
            return;
        }

        int chunkX = bx >> 4;
        int chunkZ = bz >> 4;
        scheduler.runRegionLater(world, chunkX, chunkZ, () -> {
            // Remove entry BEFORE reading afterRaw so any concurrent new tick click starts a fresh baseline.
            PendingSnapshot snap = pendingSnapshots.remove(key);
            if (snap == null) {
                snap = pending;
            }
            ItemStack[] afterRaw = cloneContents(top.getContents());
            // Fast pre-diff: skip identical slots before calling ItemSerializer.serialize().
            int slotCount = Math.max(snap.beforeRaw().length, afterRaw.length);
            List<ContainerDeltaHelper.SlotStack<SerializedItemKey>> beforeList = new ArrayList<>();
            List<ContainerDeltaHelper.SlotStack<SerializedItemKey>> afterList = new ArrayList<>();
            for (int i = 0; i < slotCount; i++) {
                ItemStack b = i < snap.beforeRaw().length ? snap.beforeRaw()[i] : null;
                ItemStack a = i < afterRaw.length ? afterRaw[i] : null;
                if (slotsEqual(b, a)) {
                    continue;
                }
                if (hasItem(b)) {
                    beforeList.add(toSlotStack(b));
                }
                if (hasItem(a)) {
                    afterList.add(toSlotStack(a));
                }
            }
            if (beforeList.isEmpty() && afterList.isEmpty()) {
                return;
            }

            List<ContainerDeltaHelper.Delta<SerializedItemKey>> deltas = ContainerDeltaHelper.diff(beforeList, afterList);
            if (deltas.isEmpty()) {
                return;
            }
            long now = System.currentTimeMillis();
            for (ContainerDeltaHelper.Delta<SerializedItemKey> delta : deltas) {
                SerializedItemKey itemKey = delta.key();
                ActionType action = delta.isAdd() ? ActionType.CONTAINER_ADD : ActionType.CONTAINER_REMOVE;
                int qty = Math.abs(delta.change());
                // Reuse already-serialized bytes captured during snapshot keying.
                repository.enqueue(ContainerLogEvent.create(
                        now, snap.actorName(), snap.actorUuid(), worldName, bx, by, bz,
                        action, snap.containerMaterial(), itemKey.material().name(), qty, itemKey.bytes()
                ));
            }
        }, 1L);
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
            if (srcLoc != null && srcLoc.getWorld() != null
                    && allowHopperLog(srcLoc, item.getType(), ActionType.CONTAINER_REMOVE, now, cfg.hopperThrottleMs())) {
                enqueueContainer("#hopper", null, srcLoc, source.getType(), ActionType.CONTAINER_REMOVE, item);
            }
        }
        if (TRACKED_TYPES.contains(dest.getType())) {
            Location dstLoc = ContainerCoords.normalize(dest);
            if (dstLoc != null && dstLoc.getWorld() != null
                    && allowHopperLog(dstLoc, item.getType(), ActionType.CONTAINER_ADD, now, cfg.hopperThrottleMs())) {
                enqueueContainer("#hopper", null, dstLoc, dest.getType(), ActionType.CONTAINER_ADD, item);
            }
        }
    }

    private boolean allowHopperLog(Location loc, Material mat, ActionType action, long now, long throttleMs) {
        if (throttleMs <= 0L) {
            return true;
        }
        HopperThrottleKey key = new HopperThrottleKey(
                loc.getWorld().getName(),
                loc.getBlockX(), loc.getBlockY(), loc.getBlockZ(),
                action.id(), mat
        );
        Long last = hopperThrottleMap.get(key);
        if (last != null && (now - last) < throttleMs) {
            return false;
        }
        if (hopperThrottleMap.size() > MAX_THROTTLE_ENTRIES) {
            hopperThrottleMap.entrySet().removeIf(entry -> (now - entry.getValue()) >= throttleMs);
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

    private static ItemStack[] cloneContents(ItemStack[] raw) {
        if (raw == null) {
            return new ItemStack[0];
        }
        ItemStack[] copy = new ItemStack[raw.length];
        for (int i = 0; i < raw.length; i++) {
            copy[i] = hasItem(raw[i]) ? raw[i].clone() : null;
        }
        return copy;
    }

    private static boolean slotsEqual(ItemStack a, ItemStack b) {
        boolean aHas = hasItem(a);
        boolean bHas = hasItem(b);
        if (!aHas && !bHas) {
            return true;
        }
        if (aHas != bHas) {
            return false;
        }
        return a.getAmount() == b.getAmount() && a.isSimilar(b);
    }

    private static ContainerDeltaHelper.SlotStack<SerializedItemKey> toSlotStack(ItemStack stack) {
        ItemStack single = stack.clone();
        single.setAmount(1);
        byte[] serialized = ItemSerializer.serialize(single);
        SerializedItemKey key = new SerializedItemKey(stack.getType(), serialized);
        return new ContainerDeltaHelper.SlotStack<>(key, stack.getAmount(), Math.max(1, stack.getMaxStackSize()));
    }

    private static boolean hasItem(ItemStack stack) {
        return stack != null && !stack.getType().isAir() && stack.getAmount() > 0;
    }

    public record ContainerKey(String worldName, int x, int y, int z) {
    }

    private record HopperThrottleKey(String worldName, int x, int y, int z, int actionId, Material material) {
    }

    private record PendingSnapshot(
            String actorName,
            String actorUuid,
            String containerMaterial,
            ItemStack[] beforeRaw
    ) {
    }

    private record SerializedItemKey(Material material, byte[] bytes) {
        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof SerializedItemKey other)) return false;
            return material == other.material && Arrays.equals(bytes, other.bytes);
        }

        @Override
        public int hashCode() {
            return 31 * material.hashCode() + Arrays.hashCode(bytes);
        }
    }
}
