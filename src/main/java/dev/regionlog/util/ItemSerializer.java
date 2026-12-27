package dev.regionlog.util;

import org.bukkit.inventory.ItemStack;

import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Serializes ItemStack snapshots to/from bytes using Paper's native byte serialization API.
 * Logs serialization/deserialization failures with context instead of silently swallowing them.
 */
public final class ItemSerializer {
    private static final Logger LOGGER = Logger.getLogger("RegionLog");

    private ItemSerializer() {
    }

    public static byte[] serialize(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || stack.getAmount() <= 0) {
            return null;
        }
        try {
            return stack.clone().serializeAsBytes();
        } catch (Throwable t) {
            LOGGER.log(Level.WARNING, "Failed to serialize ItemStack snapshot for " + stack.getType(), t);
            return null;
        }
    }

    public static ItemStack deserialize(byte[] bytes) {
        return deserialize(bytes, "unknown");
    }

    public static ItemStack deserialize(byte[] bytes, String context) {
        if (bytes == null || bytes.length == 0) {
            return null;
        }
        try {
            return ItemStack.deserializeBytes(bytes);
        } catch (Throwable t) {
            LOGGER.log(Level.WARNING, "Failed to deserialize ItemStack snapshot (" + context + ", " + bytes.length + " bytes)", t);
            return null;
        }
    }
}
