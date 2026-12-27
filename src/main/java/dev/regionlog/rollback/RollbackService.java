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

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Executes chunk-grouped rollback and restore jobs safely on owning Folia/Paper region threads.
 * Prevents conflicting concurrent jobs via {@link WorldLockManager}, persists rolled_back flags
 * per completed chunk, and guards against partial container mutations and cross-region double chests.
 */
public final class RollbackService {
    private static final Logger LOGGER = Logger.getLogger("RegionLog");

    private final LogRepository repository;
    private final TaskScheduler scheduler;
    private final Supplier<PluginConfig> configSupplier;
    private final WorldLockManager lockManager = new WorldLockManager();
    private final UndoHistory undoHistory = new UndoHistory();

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
        return lockManager.activeCount();
    }

    public static String senderKey(CommandSender sender) {
        if (sender instanceof Player player) {
            return player.getUniqueId().toString();
        }
        return "#console";
    }

    public UndoHistory.LastJob getLastJob(CommandSender sender) {
        return undoHistory.get(senderKey(sender));
    }

    public void undo(CommandSender sender) {
        PluginConfig cfg = configSupplier.get();
        UndoHistory.LastJob last = undoHistory.get(senderKey(sender));
        if (last == null) {
            sendFeedback(sender, cfg.prefix() + "<yellow>No previous rollback or restore job recorded to undo.</yellow>");
            return;
        }
        execute(sender, last.filter(), last.inverseRestore());
    }

    public void execute(CommandSender sender, QueryFilter baseFilter, boolean restore) {
        PluginConfig cfg = configSupplier.get();
        String prefix = cfg.prefix();
        String lockKey = baseFilter.worldName() != null ? baseFilter.worldName() : WorldLockManager.ALL_WORLDS;

        if (!lockManager.tryAcquire(lockKey)) {
            sendFeedback(sender, prefix + "<red>Another rollback/restore job conflicts with <white>"
                    + MessageFormatter.escape(lockKey) + "</white>. Wait for it to finish.</red>");
            return;
        }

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

                JobState state = new JobState(
                        sender, lockKey, restore, prefix,
                        plan.batches().size(), baseFilter
                );
                int blocksPerTick = cfg.blocksPerTick();

                for (RollbackPlanner.ChunkBatch batch : plan.batches()) {
                    World world = Bukkit.getWorld(batch.chunk().worldName());
                    if (world == null) {
                        state.skipped.addAndGet(batch.events().size());
                        state.completeChunk(List.of(), List.of());
                        continue;
                    }

                    ChunkCompletionTracker tracker = new ChunkCompletionTracker(state::completeChunk);
                    dispatchChunkEvents(
                            world,
                            batch.chunk().chunkX(),
                            batch.chunk().chunkZ(),
                            batch.events(),
                            0,
                            blocksPerTick,
                            state,
                            tracker
                    );
                }
            } catch (Throwable t) {
                LOGGER.log(Level.WARNING, "Rollback job failed during planning for " + lockKey, t);
                finishJob(sender, lockKey, prefix + "<red>" + verb + " failed: "
                        + MessageFormatter.escape(t.getMessage()) + "</red>");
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
            JobState state,
            ChunkCompletionTracker tracker
    ) {
        if (scheduler.isShuttingDown()) {
            state.skipped.addAndGet(events.size() - offset);
            tracker.finishTask();
            return;
        }

        try {
            scheduler.runRegion(world, chunkX, chunkZ, () -> {
                int end = Math.min(offset + cap, events.size());
                boolean failedSlice = false;
                try {
                    for (int i = offset; i < end; i++) {
                        LogEvent event = events.get(i);
                        if (event instanceof BlockLogEvent be) {
                            if (applyBlockEvent(world, be, state.restore)) {
                                state.appliedBlocks.incrementAndGet();
                                tracker.addBlockId(be.id());
                            } else {
                                state.skipped.incrementAndGet();
                            }
                        } else if (event instanceof ContainerLogEvent ce) {
                            Block block = world.getBlockAt(ce.x(), ce.y(), ce.z());
                            Location normalized = ContainerCoords.normalize(block);
                            if (normalized == null || normalized.getWorld() == null) {
                                state.skipped.incrementAndGet();
                                continue;
                            }
                            int normChunkX = normalized.getBlockX() >> 4;
                            int normChunkZ = normalized.getBlockZ() >> 4;

                            if (normChunkX != chunkX || normChunkZ != chunkZ) {
                                // Double chest spans into an adjacent region chunk: register before dispatch.
                                if (scheduler.isShuttingDown()) {
                                    state.skipped.incrementAndGet();
                                    continue;
                                }
                                tracker.registerTask();
                                final int nx = normalized.getBlockX();
                                final int ny = normalized.getBlockY();
                                final int nz = normalized.getBlockZ();
                                final World nw = normalized.getWorld();
                                try {
                                    scheduler.runRegion(nw, normChunkX, normChunkZ, () -> {
                                        try {
                                            Block targetBlock = nw.getBlockAt(nx, ny, nz);
                                            if (applyContainerEventAtBlock(targetBlock, ce, state.restore)) {
                                                state.appliedContainers.incrementAndGet();
                                                tracker.addContainerId(ce.id());
                                            } else {
                                                state.skipped.incrementAndGet();
                                            }
                                        } catch (Throwable t) {
                                            LOGGER.log(Level.WARNING, "Cross-region container rollback failed for event " + ce.id(), t);
                                            state.failed.incrementAndGet();
                                        } finally {
                                            tracker.finishTask();
                                        }
                                    });
                                } catch (Throwable scheduleEx) {
                                    LOGGER.log(Level.WARNING, "Failed to schedule cross-region container task for event " + ce.id(), scheduleEx);
                                    state.failed.incrementAndGet();
                                    tracker.finishTask();
                                }
                            } else if (applyContainerEventAtBlock(normalized.getBlock(), ce, state.restore)) {
                                state.appliedContainers.incrementAndGet();
                                tracker.addContainerId(ce.id());
                            } else {
                                state.skipped.incrementAndGet();
                            }
                        }
                    }
                } catch (Throwable t) {
                    failedSlice = true;
                    state.failed.incrementAndGet();
                    LOGGER.log(Level.WARNING, "Exception while applying region slice in " + world.getName()
                            + " [" + chunkX + "," + chunkZ + "]", t);
                } finally {
                    try {
                        if (!failedSlice && end < events.size() && !scheduler.isShuttingDown()) {
                            // Register next slice BEFORE scheduling so inFlight never hits 0 prematurely.
                            tracker.registerTask();
                            try {
                                scheduler.runRegionLater(world, chunkX, chunkZ, () -> dispatchChunkEvents(
                                        world, chunkX, chunkZ, events, end, cap, state, tracker
                                ), 1L);
                            } catch (Throwable scheduleEx) {
                                LOGGER.log(Level.WARNING, "Failed to schedule next slice in " + world.getName()
                                        + " [" + chunkX + "," + chunkZ + "]", scheduleEx);
                                state.skipped.addAndGet(events.size() - end);
                                tracker.finishTask();
                            }
                        } else if (end < events.size()) {
                            state.skipped.addAndGet(events.size() - end);
                        }
                    } finally {
                        // Always release this slice's refcount so the chunk completes strictly once.
                        tracker.finishTask();
                    }
                }
            });
        } catch (Throwable scheduleEx) {
            LOGGER.log(Level.WARNING, "Failed to dispatch chunk slice in " + world.getName()
                    + " [" + chunkX + "," + chunkZ + "]", scheduleEx);
            state.skipped.addAndGet(events.size() - offset);
            tracker.finishTask();
        }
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

    private boolean applyContainerEventAtBlock(Block targetBlock, ContainerLogEvent event, boolean restore) {
        if (!(targetBlock.getState() instanceof Container container)) {
            return false;
        }

        ItemStack stack;
        byte[] rawBytes = event.itemBytes();
        if (rawBytes != null && rawBytes.length > 0) {
            stack = ItemSerializer.deserialize(rawBytes, "event#" + event.id() + ":" + event.itemMaterial());
            if (stack == null) {
                // Skip rather than fabricating a bare item without its enchantments/NBT/meta.
                return false;
            }
            stack.setAmount(event.amount());
        } else {
            Material mat = Material.matchMaterial(event.itemMaterial());
            if (mat == null || mat.isAir()) {
                return false;
            }
            stack = new ItemStack(mat, event.amount());
        }

        boolean originallyAdded = event.action() == ActionType.CONTAINER_ADD;
        boolean shouldAdd = restore ? originallyAdded : !originallyAdded;

        Inventory inv = container.getInventory();
        ItemStack[] contents = inv.getContents();
        if (shouldAdd) {
            if (!canFitAll(contents, stack, event.amount())) {
                return false;
            }
            ItemStack[] cloned = cloneContents(contents);
            int remaining = event.amount();
            int maxStack = Math.max(1, stack.getMaxStackSize());
            // First top up existing similar stacks.
            for (ItemStack slot : cloned) {
                if (remaining <= 0) break;
                if (slot != null && slot.isSimilar(stack) && slot.getAmount() < maxStack) {
                    int space = maxStack - slot.getAmount();
                    int put = Math.min(space, remaining);
                    slot.setAmount(slot.getAmount() + put);
                    remaining -= put;
                }
            }
            // Then fill empty slots.
            for (int i = 0; i < cloned.length && remaining > 0; i++) {
                if (cloned[i] == null || cloned[i].getType().isAir()) {
                    int put = Math.min(maxStack, remaining);
                    ItemStack copy = stack.clone();
                    copy.setAmount(put);
                    cloned[i] = copy;
                    remaining -= put;
                }
            }
            if (remaining != 0) {
                return false;
            }
            inv.setContents(cloned);
            return true;
        } else {
            if (!hasAtLeastSimilar(contents, stack, event.amount())) {
                return false;
            }
            ItemStack[] cloned = cloneContents(contents);
            int remaining = event.amount();
            for (int i = 0; i < cloned.length && remaining > 0; i++) {
                ItemStack slot = cloned[i];
                if (slot == null || !slot.isSimilar(stack)) {
                    continue;
                }
                int take = Math.min(slot.getAmount(), remaining);
                if (take >= slot.getAmount()) {
                    cloned[i] = null;
                } else {
                    slot.setAmount(slot.getAmount() - take);
                }
                remaining -= take;
            }
            if (remaining != 0) {
                return false;
            }
            inv.setContents(cloned);
            return true;
        }
    }

    private static boolean canFitAll(ItemStack[] contents, ItemStack template, int amount) {
        int remaining = amount;
        int maxStack = Math.max(1, template.getMaxStackSize());
        for (ItemStack slot : contents) {
            if (slot == null || slot.getType().isAir()) {
                remaining -= maxStack;
            } else if (slot.isSimilar(template) && slot.getAmount() < maxStack) {
                remaining -= (maxStack - slot.getAmount());
            }
            if (remaining <= 0) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasAtLeastSimilar(ItemStack[] contents, ItemStack template, int amount) {
        int found = 0;
        for (ItemStack slot : contents) {
            if (slot != null && slot.isSimilar(template)) {
                found += slot.getAmount();
                if (found >= amount) {
                    return true;
                }
            }
        }
        return false;
    }

    private static ItemStack[] cloneContents(ItemStack[] raw) {
        ItemStack[] copy = new ItemStack[raw.length];
        for (int i = 0; i < raw.length; i++) {
            copy[i] = (raw[i] != null && !raw[i].getType().isAir()) ? raw[i].clone() : null;
        }
        return copy;
    }

    private void finishJob(CommandSender sender, String lockKey, String message) {
        lockManager.release(lockKey);
        sendFeedback(sender, message);
    }

    private void sendFeedback(CommandSender sender, String message) {
        if (sender instanceof Player player) {
            scheduler.runEntity(player, () -> MessageFormatter.sendMini(player, message), null);
        } else {
            scheduler.runGlobal(() -> MessageFormatter.sendMini(sender, message));
        }
    }

    private final class JobState {
        final CommandSender sender;
        final String lockKey;
        final boolean restore;
        final String prefix;
        final QueryFilter baseFilter;
        final AtomicInteger remainingChunks;
        final AtomicInteger appliedBlocks = new AtomicInteger(0);
        final AtomicInteger appliedContainers = new AtomicInteger(0);
        final AtomicInteger skipped = new AtomicInteger(0);
        final AtomicInteger failed = new AtomicInteger(0);

        JobState(CommandSender sender, String lockKey, boolean restore, String prefix, int totalChunks, QueryFilter baseFilter) {
            this.sender = sender;
            this.lockKey = lockKey;
            this.restore = restore;
            this.prefix = prefix;
            this.baseFilter = baseFilter;
            this.remainingChunks = new AtomicInteger(totalChunks);
        }

        void completeChunk(List<Long> blockIds, List<Long> containerIds) {
            List<Long> blocksCopy = blockIds.isEmpty() ? List.of() : List.copyOf(blockIds);
            List<Long> containersCopy = containerIds.isEmpty() ? List.of() : List.copyOf(containerIds);
            boolean isFinal = remainingChunks.decrementAndGet() == 0;

            scheduler.runAsync(() -> {
                try {
                    if (!blocksCopy.isEmpty()) {
                        repository.markBlocksRolledBack(blocksCopy, !restore);
                    }
                    if (!containersCopy.isEmpty()) {
                        repository.markContainersRolledBack(containersCopy, !restore);
                    }
                } catch (Throwable t) {
                    failed.incrementAndGet();
                    LOGGER.log(Level.WARNING, "Failed to persist rolled_back flags for completed chunk", t);
                } finally {
                    if (isFinal) {
                        if (appliedBlocks.get() > 0 || appliedContainers.get() > 0) {
                            undoHistory.record(senderKey(sender), baseFilter, restore);
                        }
                        String verb = restore ? "Restore" : "Rollback";
                        String msg = prefix + "<green>" + verb + " complete:</green> "
                                + "<white>" + appliedBlocks.get() + "</white> block(s), "
                                + "<white>" + appliedContainers.get() + "</white> container change(s)"
                                + (skipped.get() > 0 ? ", <yellow>" + skipped.get() + " skipped</yellow>" : "")
                                + (failed.get() > 0 ? ", <red>" + failed.get() + " failed</red>" : "")
                                + ".";
                        finishJob(sender, lockKey, msg);
                    }
                }
            });
        }
    }
}
