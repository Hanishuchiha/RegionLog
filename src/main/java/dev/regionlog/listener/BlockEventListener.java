package dev.regionlog.listener;

import dev.regionlog.config.PluginConfig;
import dev.regionlog.model.ActionType;
import dev.regionlog.model.BlockLogEvent;
import dev.regionlog.storage.LogRepository;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Enderman;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.block.BlockMultiPlaceEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;

import java.util.List;
import java.util.function.Supplier;

/**
 * Captures immutable block state snapshots on the owning region thread at MONITOR priority.
 * Never passes live Bukkit objects off-thread.
 */
public final class BlockEventListener implements Listener {
    private static final String AIR = Material.AIR.name();

    private final LogRepository repository;
    private final Supplier<PluginConfig> configSupplier;

    public BlockEventListener(LogRepository repository, Supplier<PluginConfig> configSupplier) {
        this.repository = repository;
        this.configSupplier = configSupplier;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        if (!configSupplier.get().trackBlock()) {
            return;
        }
        Block block = event.getBlock();
        Player player = event.getPlayer();
        repository.enqueue(BlockLogEvent.create(
                System.currentTimeMillis(),
                player.getName(),
                player.getUniqueId().toString(),
                block.getWorld().getName(),
                block.getX(), block.getY(), block.getZ(),
                ActionType.BLOCK_BREAK,
                block.getType().name(),
                block.getBlockData().getAsString(),
                AIR,
                null
        ));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        if (event instanceof BlockMultiPlaceEvent || !configSupplier.get().trackBlock()) {
            return;
        }
        Block block = event.getBlockPlaced();
        BlockState replaced = event.getBlockReplacedState();
        Player player = event.getPlayer();
        repository.enqueue(BlockLogEvent.create(
                System.currentTimeMillis(),
                player.getName(),
                player.getUniqueId().toString(),
                block.getWorld().getName(),
                block.getX(), block.getY(), block.getZ(),
                ActionType.BLOCK_PLACE,
                replaced.getType().name(),
                replaced.getBlockData().getAsString(),
                block.getType().name(),
                block.getBlockData().getAsString()
        ));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockMultiPlace(BlockMultiPlaceEvent event) {
        if (!configSupplier.get().trackBlock()) {
            return;
        }
        long now = System.currentTimeMillis();
        Player player = event.getPlayer();
        String name = player.getName();
        String uuid = player.getUniqueId().toString();
        for (BlockState replaced : event.getReplacedBlockStates()) {
            Block current = replaced.getBlock();
            repository.enqueue(BlockLogEvent.create(
                    now, name, uuid,
                    current.getWorld().getName(),
                    current.getX(), current.getY(), current.getZ(),
                    ActionType.BLOCK_PLACE,
                    replaced.getType().name(),
                    replaced.getBlockData().getAsString(),
                    current.getType().name(),
                    current.getBlockData().getAsString()
            ));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockBurn(BlockBurnEvent event) {
        if (!configSupplier.get().trackFire()) {
            return;
        }
        Block block = event.getBlock();
        repository.enqueue(BlockLogEvent.create(
                System.currentTimeMillis(),
                "#fire",
                null,
                block.getWorld().getName(),
                block.getX(), block.getY(), block.getZ(),
                ActionType.BLOCK_BURN,
                block.getType().name(),
                block.getBlockData().getAsString(),
                AIR,
                null
        ));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockIgnite(BlockIgniteEvent event) {
        if (!configSupplier.get().trackFire()) {
            return;
        }
        Block block = event.getBlock();
        String actor = "#fire";
        String uuid = null;
        if (event.getPlayer() != null) {
            actor = event.getPlayer().getName();
            uuid = event.getPlayer().getUniqueId().toString();
        } else if (event.getCause() != null) {
            actor = "#ignite-" + event.getCause().name().toLowerCase();
        }
        repository.enqueue(BlockLogEvent.create(
                System.currentTimeMillis(),
                actor,
                uuid,
                block.getWorld().getName(),
                block.getX(), block.getY(), block.getZ(),
                ActionType.BLOCK_PLACE,
                block.getType().name(),
                block.getBlockData().getAsString(),
                Material.FIRE.name(),
                null
        ));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockFade(BlockFadeEvent event) {
        if (!configSupplier.get().trackBlock()) {
            return;
        }
        Block block = event.getBlock();
        BlockState newState = event.getNewState();
        repository.enqueue(BlockLogEvent.create(
                System.currentTimeMillis(),
                "#fade",
                null,
                block.getWorld().getName(),
                block.getX(), block.getY(), block.getZ(),
                ActionType.BLOCK_FADE,
                block.getType().name(),
                block.getBlockData().getAsString(),
                newState.getType().name(),
                newState.getBlockData().getAsString()
        ));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        if (!configSupplier.get().trackExplode()) {
            return;
        }
        recordExplosion("#block-explode", null, event.blockList());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        if (!configSupplier.get().trackExplode()) {
            return;
        }
        Entity entity = event.getEntity();
        String actor = "#" + entity.getType().name().toLowerCase();
        recordExplosion(actor, entity.getUniqueId().toString(), event.blockList());
    }

    private void recordExplosion(String actor, String uuid, List<Block> blocks) {
        if (blocks.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        String cachedWorldName = blocks.getFirst().getWorld().getName();
        for (Block block : blocks) {
            if (block.getType().isAir()) {
                continue;
            }
            repository.enqueue(BlockLogEvent.create(
                    now, actor, uuid,
                    cachedWorldName,
                    block.getX(), block.getY(), block.getZ(),
                    ActionType.BLOCK_EXPLODE,
                    block.getType().name(),
                    block.getBlockData().getAsString(),
                    AIR,
                    null
            ));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        if (!configSupplier.get().trackPiston()) {
            return;
        }
        List<Block> blocks = event.getBlocks();
        if (blocks.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        String worldName = event.getBlock().getWorld().getName();
        // Record clears first and destinations after with deterministic monotonically increasing timestamps
        // so rollback (reverse) restores destinations before clearing origins, and restore (forward) replays cleanly.
        long step = 0L;
        for (Block block : blocks) {
            repository.enqueue(BlockLogEvent.create(
                    now + (step++), "#piston", null,
                    worldName,
                    block.getX(), block.getY(), block.getZ(),
                    ActionType.PISTON_RETRACT,
                    block.getType().name(),
                    block.getBlockData().getAsString(),
                    AIR,
                    null
            ));
        }
        for (Block block : blocks) {
            Block target = block.getRelative(event.getDirection());
            repository.enqueue(BlockLogEvent.create(
                    now + (step++), "#piston", null,
                    worldName,
                    target.getX(), target.getY(), target.getZ(),
                    ActionType.PISTON_EXTEND,
                    target.getType().name(),
                    target.getBlockData().getAsString(),
                    block.getType().name(),
                    block.getBlockData().getAsString()
            ));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        if (!configSupplier.get().trackPiston()) {
            return;
        }
        List<Block> blocks = event.getBlocks();
        if (blocks.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        String worldName = event.getBlock().getWorld().getName();
        long step = 0L;
        // Clear pulled origins first.
        for (Block block : blocks) {
            repository.enqueue(BlockLogEvent.create(
                    now + (step++), "#piston", null,
                    worldName,
                    block.getX(), block.getY(), block.getZ(),
                    ActionType.PISTON_RETRACT,
                    block.getType().name(),
                    block.getBlockData().getAsString(),
                    AIR,
                    null
            ));
        }
        // Record sticky-piston destination transitions for every pulled block.
        if (event.isSticky()) {
            for (Block block : blocks) {
                Block destination = block.getRelative(event.getDirection());
                repository.enqueue(BlockLogEvent.create(
                        now + (step++), "#piston", null,
                        worldName,
                        destination.getX(), destination.getY(), destination.getZ(),
                        ActionType.PISTON_EXTEND,
                        destination.getType().name(),
                        destination.getBlockData().getAsString(),
                        block.getType().name(),
                        block.getBlockData().getAsString()
                ));
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBucketEmpty(PlayerBucketEmptyEvent event) {
        if (!configSupplier.get().trackFluid()) {
            return;
        }
        Block block = event.getBlock();
        Player player = event.getPlayer();
        Material fluid = switch (event.getBucket()) {
            case LAVA_BUCKET -> Material.LAVA;
            case WATER_BUCKET -> Material.WATER;
            case POWDER_SNOW_BUCKET -> Material.POWDER_SNOW;
            default -> Material.WATER;
        };
        repository.enqueue(BlockLogEvent.create(
                System.currentTimeMillis(),
                player.getName(),
                player.getUniqueId().toString(),
                block.getWorld().getName(),
                block.getX(), block.getY(), block.getZ(),
                ActionType.FLUID_PLACE,
                block.getType().name(),
                block.getBlockData().getAsString(),
                fluid.name(),
                null
        ));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBucketFill(PlayerBucketFillEvent event) {
        if (!configSupplier.get().trackFluid()) {
            return;
        }
        Block block = event.getBlock();
        Player player = event.getPlayer();
        repository.enqueue(BlockLogEvent.create(
                System.currentTimeMillis(),
                player.getName(),
                player.getUniqueId().toString(),
                block.getWorld().getName(),
                block.getX(), block.getY(), block.getZ(),
                ActionType.FLUID_EMPTY,
                block.getType().name(),
                block.getBlockData().getAsString(),
                AIR,
                null
        ));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityChangeBlock(EntityChangeBlockEvent event) {
        if (!configSupplier.get().trackEnderman()) {
            return;
        }
        if (!(event.getEntity() instanceof Enderman enderman)) {
            return;
        }
        Block block = event.getBlock();
        Material to = event.getTo();
        ActionType action = to.isAir() ? ActionType.ENTITY_PICKUP : ActionType.ENTITY_PLACE;
        repository.enqueue(BlockLogEvent.create(
                System.currentTimeMillis(),
                "#enderman",
                enderman.getUniqueId().toString(),
                block.getWorld().getName(),
                block.getX(), block.getY(), block.getZ(),
                action,
                block.getType().name(),
                block.getBlockData().getAsString(),
                to.name(),
                event.getBlockData().getAsString()
        ));
    }
}
