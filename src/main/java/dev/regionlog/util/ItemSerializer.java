package dev.regionlog.util;

import org.bukkit.inventory.ItemStack;

/**
 * Serializes ItemStack snapshots to/from bytes using Paper's native byte serialization API.
 */
public final class ItemSerializer {
    private ItemSerializer() {
    }

    public static byte[] serialize(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || stack.getAmount() <= 0) {
            return null;
        }
        try {
            return stack.clone().serializeAsBytes();
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static ItemStack deserialize(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return null;
        }
        try {
            return ItemStack.deserializeBytes(bytes);
        } catch (Throwable ignored) {
            return null;
        }
    }
}
