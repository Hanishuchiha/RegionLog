package dev.regionlog.util;

import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.block.Chest;
import org.bukkit.block.DoubleChest;
import org.bukkit.inventory.DoubleChestInventory;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

/**
 * Normalizes container coordinates so double chests always map to a single canonical block.
 */
public final class ContainerCoords {
    private ContainerCoords() {
    }

    public static Location normalize(Block block) {
        if (block == null) {
            return null;
        }
        if (block.getState() instanceof Chest chest && chest.getInventory() instanceof DoubleChestInventory dci) {
            return canonicalFromDoubleChest(dci);
        }
        return block.getLocation();
    }

    public static Location normalize(Inventory inventory) {
        if (inventory == null) {
            return null;
        }
        if (inventory instanceof DoubleChestInventory dci) {
            return canonicalFromDoubleChest(dci);
        }
        InventoryHolder holder = inventory.getHolder();
        if (holder instanceof DoubleChest dc) {
            if (dc.getLeftSide() instanceof Chest left && dc.getRightSide() instanceof Chest right) {
                return pickCanonical(left.getLocation(), right.getLocation());
            }
            return dc.getLocation();
        }
        return inventory.getLocation();
    }

    private static Location canonicalFromDoubleChest(DoubleChestInventory dci) {
        Location left = dci.getLeftSide().getLocation();
        Location right = dci.getRightSide().getLocation();
        return pickCanonical(left, right);
    }

    private static Location pickCanonical(Location a, Location b) {
        if (a == null) {
            return b;
        }
        if (b == null) {
            return a;
        }
        if (a.getBlockX() != b.getBlockX()) {
            return a.getBlockX() < b.getBlockX() ? a : b;
        }
        if (a.getBlockZ() != b.getBlockZ()) {
            return a.getBlockZ() < b.getBlockZ() ? a : b;
        }
        return a.getBlockY() <= b.getBlockY() ? a : b;
    }
}
