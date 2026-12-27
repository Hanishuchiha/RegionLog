package dev.regionlog.rollback;

import dev.regionlog.config.PluginConfig;
import dev.regionlog.model.ActionType;
import dev.regionlog.model.BlockLogEvent;
import dev.regionlog.model.ContainerLogEvent;
import dev.regionlog.model.LogEvent;
import dev.regionlog.model.QueryFilter;
import dev.regionlog.scheduler.TaskScheduler;
import dev.regionlog.storage.LogRepository;
import dev.regionlog.util.ContainerCoords;
import dev.regionlog.util.ItemSerializer;
import dev.regionlog.util.MessageFormatter;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.Container;
import org.bukkit.block.data.BlockData;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * Executes chunk-grouped rollback and restore jobs safely on owning Folia/Paper region threads.
 * Prevents conflicting concurrent jobs via an overlap lock.
 */
public final class RollbackService {
    private final LogRepository repository;
    private final TaskScheduler scheduler;
    private final Supplier<PluginConfig> configSupplier;

    private final Set<String> activeWorlds = ConcurrentHashMap.newKeySet();
    private final AtomicInteger activeJobCount = new AtomicInteger(0);

    public RollbackService(
            LogRepository repository,
            TaskScheduler scheduler,
            Supplier<PluginConfig> configSupplier
    ) {
        this.repository = repository;
        this.scheduler = scheduler;
        this.configSupplier = configSupplier;
    }

    public int activeJobs() {
        return activeJobCount.get();
    }

    public void execute(CommandSender sender, QueryFilter baseFilter, boolean restore) {
        PluginConfig cfg = configSupplier.get();
        String prefix = cfg.prefix();
        String lockKey = baseFilter.worldName() != null ? baseFilter.worldName() : "*";

        if (!activeWorlds.add(lockKey)) {
            sendFeedback(sender, prefix + "<red>Another rollback/restore job is already active in <white>"
                    + MessageFormatter.escape(lockKey) + "</white>. Wait for it to finish.</red>");
            return;
        }

        activeJobCount.incrementAndGet();
        String verb = restore ? "restore" : "rollback";

        scheduler.runAsync(() -> {
            try {
                QueryFilter jobFilter = baseFilter
                        .withRolledBack(restore)
                        .withOrder(restore, cfg.maxQueryRows());
                List<LogEvent> events = repository.queryCombined(jobFilter);
                RollbackPlanner.ExecutionPlan plan = RollbackPlanner.plan(events, restore);

                if (plan.totalEvents() == 0) {
                    finishJob(sender, lockKey, prefix + "<yellow>No matching events found to " + verb + ".</yellow>");
                    return;
                }

                sendFeedback(sender, prefix + "<aqua>Starting " + verb + " of <white>" + plan.totalEvents()
                        + "</white> event(s) across <white>" + plan.batches().size() + "</white> chunk(s)...</aqua>");

                AtomicInteger remainingChunks = new AtomicInteger(plan.batches().size());
                AtomicInteger appliedBlocks = new AtomicInteger(0);
                AtomicInteger appliedContainers = new AtomicInteger(0);
                AtomicInteger skipped = new AtomicInteger(0);
                List<Long> blockIds = java.util.Collections.synchronizedList(new ArrayList<>());
                List<Long> containerIds = java.util.Collections.synchronizedList(new ArrayList<>());

                int blocksPerTick = cfg.blocksPerTick();

                for (RollbackPlanner.ChunkBatch batch : plan.batches()) {
                    World world = Bukkit.getWorld(batch.chunk().worldName());
                    if (world == null) {
                        skipped.addAndGet(batch.events().size());
                        if (remainingChunks.decrementAndGet() == 0) {
                            complete(sender, lockKey, restore, blockIds, containerIds,
                                    appliedBlocks.get(), appliedContainers.get(), skipped.get(), prefix);
                        }
                        continue;
                    }

                    dispatchChunkEvents(
                            world,
                            batch.chunk().chunkX(),
                            batch.chunk().chunkZ(),
                            batch.events(),
                            0,
                            blocksPerTick,
                            restore,
                            appliedBlocks,
                            appliedContainers,
                            skipped,
                            blockIds,
                            containerIds,
                            () -> {
                                if (remainingChunks.decrementAndGet() == 0) {
                                    complete(sender, lockKey, restore, blockIds, containerIds,
                                            appliedBlocks.get(), appliedContainers.get(), skipped.get(), prefix);
                                }
                            }
                    );
                }
            } catch (Exception e) {
                finishJob(sender, lockKey, prefix + "<red>" + verb + " failed: " + MessageFormatter.escape(e.getMessage()) + "</red>");
            }
        });
    }

    private void dispatchChunkEvents(
            World world,
            int chunkX,
            int chunkZ,
            List<LogEvent> events,
            int offset,
            int cap,
            boolean restore,
            AtomicInteger appliedBlocks,
            AtomicInteger appliedContainers,
            AtomicInteger skipped,
            List<Long> blockIds,
            List<Long> containerIds,
            Runnable onChunkDone
    ) {
        scheduler.runRegion(world, chunkX, chunkZ, () -> {
            int end = Math.min(offset + cap, events.size());
            for (int i = offset; i < end; i++) {
                LogEvent event = events.get(i);
                if (event instanceof BlockLogEvent be) {
                    if (applyBlockEvent(world, be, restore)) {
                        appliedBlocks.incrementAndGet();
                        blockIds.add(be.id());
                    } else {
                        skipped.incrementAndGet();
                    }
                } else if (event instanceof ContainerLogEvent ce) {
                    if (applyContainerEvent(world, ce, restore)) {
                        appliedContainers.incrementAndGet();
                        containerIds.add(ce.id());
                    } else {
                        skipped.incrementAndGet();
                    }
                }
            }
            if (end < events.size()) {
                // Schedule next slice cleanly on the owning region without blocking the tick
                scheduler.runGlobalLater(() -> dispatchChunkEvents(
                        world, chunkX, chunkZ, events, end, cap, restore,
                        appliedBlocks, appliedContainers, skipped,
                        blockIds, containerIds, onChunkDone
                ), 1L);
            } else {
                onChunkDone.run();
            }
        });
    }

    private boolean applyBlockEvent(World world, BlockLogEvent event, boolean restore) {
        String targetMatName = restore ? event.newMaterial() : event.oldMaterial();
        String targetDataStr = restore ? event.newData() : event.oldData();

        Block block = world.getBlockAt(event.x(), event.y(), event.z());
        try {
            if (targetDataStr != null && !targetDataStr.isBlank()) {
                BlockData data = Bukkit.createBlockData(targetDataStr);
                block.setBlockData(data, false);
                return true;
            }
        } catch (IllegalArgumentException ignored) {
            // Fall back to Material name if BlockData string is invalid/legacy.
        }

        Material mat = Material.matchMaterial(targetMatName);
        if (mat == null) {
            return false;
        }
        block.setType(mat, false);
        return true;
    }

    private boolean applyContainerEvent(World world, ContainerLogEvent event, boolean restore) {
        Block block = world.getBlockAt(event.x(), event.y(), event.z());
        Location normalized = ContainerCoords.normalize(block);
        if (normalized == null || normalized.getWorld() == null) {
            return false;
        }
        Block targetBlock = normalized.getBlock();
        if (!(targetBlock.getState() instanceof Container container)) {
            return false;
        }

        Inventory inv = container.getInventory();
        ItemStack stack = ItemSerializer.deserialize(event.itemBytes());
        if (stack == null) {
            Material mat = Material.matchMaterial(event.itemMaterial());
            if (mat == null || mat.isAir()) {
                return false;
            }
            stack = new ItemStack(mat, event.amount());
        } else {
            stack.setAmount(event.amount());
        }

        // Determine whether this step should ADD or REMOVE items
        boolean originallyAdded = event.action() == ActionType.CONTAINER_ADD;
        boolean shouldAdd = restore ? originallyAdded : !originallyAdded;

        if (shouldAdd) {
            // Guard against overflow: only add what fits
            Map<Integer, ItemStack> leftover = inv.addItem(stack);
            if (!leftover.isEmpty()) {
                return false;
            }
            return true;
        } else {
            int toRemove = stack.getAmount();
            ItemStack[] contents = inv.getContents();
            int removed = 0;
            for (int i = 0; i < contents.length && removed < toRemove; i++) {
                ItemStack slot = contents[i];
                if (slot == null || slot.getType() != stack.getType()) {
                    continue;
                }
                int take = Math.min(slot.getAmount(), toRemove - removed);
                if (take >= slot.getAmount()) {
                    contents[i] = null;
                } else {
                    slot.setAmount(slot.getAmount() - take);
                }
                removed += take;
            }
            inv.setContents(contents);
            return removed > 0;
        }
    }

    private void complete(
            CommandSender sender,
            String lockKey,
            boolean restore,
            List<Long> blockIds,
            List<Long> containerIds,
            int appliedBlocks,
            int appliedContainers,
            int skipped,
            String prefix
    ) {
        scheduler.runAsync(() -> {
            try {
                if (!blockIds.isEmpty()) {
                    repository.markBlocksRolledBack(List.copyOf(blockIds), !restore);
                }
                if (!containerIds.isEmpty()) {
                    repository.markContainersRolledBack(List.copyOf(containerIds), !restore);
                }
                String verb = restore ? "Restore" : "Rollback";
                String msg = prefix + "<green>" + verb + " complete:</green> "
                        + "<white>" + appliedBlocks + "</white> block(s), "
                        + "<white>" + appliedContainers + "</white> container change(s)"
                        + (skipped > 0 ? ", <yellow>" + skipped + " skipped</yellow>" : "")
                        + ".";
                finishJob(sender, lockKey, msg);
            } catch (Exception e) {
                finishJob(sender, lockKey, prefix + "<red>Failed to finalize rolled_back flags: "
                        + MessageFormatter.escape(e.getMessage()) + "</red>");
            }
        });
    }

    private void finishJob(CommandSender sender, String lockKey, String message) {
        activeWorlds.remove(lockKey);
        activeJobCount.decrementAndGet();
        sendFeedback(sender, message);
    }

    private void sendFeedback(CommandSender sender, String message) {
        if (sender instanceof Player player) {
            scheduler.runEntity(player, () -> MessageFormatter.sendMini(player, message), null);
        } else {
            scheduler.runGlobal(() -> MessageFormatter.sendMini(sender, message));
        }
    }
}
