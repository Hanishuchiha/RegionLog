package dev.regionlog.util;

import dev.regionlog.util.ContainerDeltaHelper.Delta;
import dev.regionlog.util.ContainerDeltaHelper.SlotStack;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ContainerDeltaHelperTest {

    @Test
    void computesExactDeltasAndOmitsZeroDeltaKeys() {
        List<SlotStack<String>> before = List.of(
                new SlotStack<>("DIAMOND", 10, 64),
                new SlotStack<>("STONE", 32, 64),
                new SlotStack<>("EMERALD", 5, 64)
        );
        List<SlotStack<String>> after = List.of(
                new SlotStack<>("DIAMOND", 6, 64),
                new SlotStack<>("STONE", 32, 64),   // unchanged -> omitted
                new SlotStack<>("GOLD_INGOT", 16, 64)
        );

        List<Delta<String>> deltas = ContainerDeltaHelper.diff(before, after);
        assertEquals(3, deltas.size());
        assertTrue(deltas.contains(new Delta<>("DIAMOND", -4)));
        assertTrue(deltas.contains(new Delta<>("EMERALD", -5)));
        assertTrue(deltas.contains(new Delta<>("GOLD_INGOT", 16)));
    }

    @Test
    void simulatesFullCapacityWithoutPartialOverflow() {
        List<SlotStack<String>> slots = Arrays.asList(
                new SlotStack<>("DIAMOND", 60, 64),
                new SlotStack<>("STONE", 64, 64),
                null
        );
        // 4 fit in partial stack + 64 fit in empty slot = 68 max
        assertTrue(ContainerDeltaHelper.canFitAll(slots, "DIAMOND", 68, 64));
        assertFalse(ContainerDeltaHelper.canFitAll(slots, "DIAMOND", 69, 64));
        assertFalse(ContainerDeltaHelper.canFitAll(slots, "GOLD", 65, 64));
    }

    @Test
    void checksExactRemovalAvailability() {
        List<SlotStack<String>> slots = List.of(
                new SlotStack<>("DIAMOND", 3, 64),
                new SlotStack<>("DIAMOND_SHARP", 5, 64)
        );
        assertTrue(ContainerDeltaHelper.hasAtLeast(slots, "DIAMOND", 3));
        assertFalse(ContainerDeltaHelper.hasAtLeast(slots, "DIAMOND", 4));
    }

    @Test
    void coalescesSameTickSequencesCorrectly() {
        // Same-tick 0 -> 10 -> 15 produces a single +15 delta
        List<SlotStack<String>> startEmpty = List.of();
        List<SlotStack<String>> endFifteen = List.of(new SlotStack<>("IRON_INGOT", 15, 64));
        assertEquals(
                List.of(new Delta<>("IRON_INGOT", 15)),
                ContainerDeltaHelper.diff(startEmpty, endFifteen)
        );

        // Same-tick 64 -> 0 -> 64 round trip produces zero deltas
        List<SlotStack<String>> fullBefore = List.of(new SlotStack<>("COBBLESTONE", 64, 64));
        List<SlotStack<String>> fullAfter = List.of(new SlotStack<>("COBBLESTONE", 64, 64));
        assertTrue(ContainerDeltaHelper.diff(fullBefore, fullAfter).isEmpty());
    }

    @Test
    void skipsUnchangedSlotsWhenIdentical() {
        List<SlotStack<String>> slots = List.of(
                new SlotStack<>("STONE", 64, 64),
                new SlotStack<>("DIRT", 32, 64),
                new SlotStack<>("DIAMOND", 1, 64)
        );
        assertTrue(ContainerDeltaHelper.diff(slots, slots).isEmpty());
    }
}
