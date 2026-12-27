package dev.regionlog.util;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure, testable inventory snapshot diffing and capacity simulation helpers.
 * Works generically on item keys so unit tests can verify exact add/remove/overflow
 * math without booting a Minecraft server registry.
 */
public final class ContainerDeltaHelper {
    private ContainerDeltaHelper() {
    }

    public record SlotStack<K>(K key, int amount, int maxStackSize) {
        public SlotStack {
            if (amount < 0) {
                throw new IllegalArgumentException("amount cannot be negative");
            }
            if (maxStackSize <= 0) {
                throw new IllegalArgumentException("maxStackSize must be positive");
            }
        }
    }

    public record Delta<K>(K key, int change) {
        public boolean isAdd() {
            return change > 0;
        }

        public boolean isRemove() {
            return change < 0;
        }
    }

    /**
     * Computes exact net quantity deltas per item key between {@code before} and {@code after} snapshots.
     * Zero-delta keys are omitted.
     */
    public static <K> List<Delta<K>> diff(List<SlotStack<K>> before, List<SlotStack<K>> after) {
        Map<K, Integer> counts = new LinkedHashMap<>();
        if (before != null) {
            for (SlotStack<K> s : before) {
                if (s != null && s.key() != null && s.amount() > 0) {
                    counts.merge(s.key(), -s.amount(), Integer::sum);
                }
            }
        }
        if (after != null) {
            for (SlotStack<K> s : after) {
                if (s != null && s.key() != null && s.amount() > 0) {
                    counts.merge(s.key(), s.amount(), Integer::sum);
                }
            }
        }
        List<Delta<K>> deltas = new ArrayList<>();
        for (Map.Entry<K, Integer> entry : counts.entrySet()) {
            if (entry.getValue() != 0) {
                deltas.add(new Delta<>(entry.getKey(), entry.getValue()));
            }
        }
        return deltas;
    }

    /**
     * Checks whether adding {@code amount} of {@code key} (with {@code maxStackSize})
     * fits completely inside {@code slots} (where null entries represent empty slots).
     */
    public static <K> boolean canFitAll(List<SlotStack<K>> slots, K key, int amount, int maxStackSize) {
        if (amount <= 0) {
            return true;
        }
        int remaining = amount;
        for (SlotStack<K> slot : slots) {
            if (slot == null || slot.key() == null || slot.amount() <= 0) {
                remaining -= maxStackSize;
            } else if (slot.key().equals(key) && slot.amount() < slot.maxStackSize()) {
                remaining -= (slot.maxStackSize() - slot.amount());
            }
            if (remaining <= 0) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns true if {@code slots} contains at least {@code amount} total matching items.
     */
    public static <K> boolean hasAtLeast(List<SlotStack<K>> slots, K key, int amount) {
        if (amount <= 0) {
            return true;
        }
        int total = 0;
        for (SlotStack<K> slot : slots) {
            if (slot != null && key.equals(slot.key()) && slot.amount() > 0) {
                total += slot.amount();
                if (total >= amount) {
                    return true;
                }
            }
        }
        return false;
    }
}
