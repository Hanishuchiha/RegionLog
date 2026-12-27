package dev.regionlog.rollback;

import dev.regionlog.model.ActionType;
import dev.regionlog.model.BlockLogEvent;
import dev.regionlog.model.LogEvent;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RollbackPlannerTest {

    @Test
    void groupsByChunkInReverseOrderForRollbackAndExcludesApplied() {
        List<LogEvent> events = List.of(
                new BlockLogEvent(1, 100L, "A", null, "world", 2, 64, 2, ActionType.BLOCK_PLACE, "AIR", null, "STONE", null, false),
                new BlockLogEvent(2, 200L, "A", null, "world", 5, 64, 5, ActionType.BLOCK_BREAK, "STONE", null, "AIR", null, false),
                new BlockLogEvent(3, 300L, "A", null, "world", 20, 64, 2, ActionType.BLOCK_PLACE, "AIR", null, "DIRT", null, false),
                new BlockLogEvent(4, 400L, "A", null, "world", 2, 64, 2, ActionType.BLOCK_PLACE, "AIR", null, "GOLD_BLOCK", null, true)
        );

        var plan = RollbackPlanner.plan(events, false);
        assertFalse(plan.restore());
        assertEquals(3, plan.totalEvents());
        assertEquals(2, plan.batches().size());

        // First chunk should be (1, 0) because event #3 (ts=300) is newest un-rolled-back event
        assertEquals(new RollbackPlanner.ChunkKey("world", 1, 0), plan.batches().get(0).chunk());
        assertEquals(List.of(3L), plan.batches().get(0).events().stream().map(LogEvent::id).toList());

        // Second chunk should be (0, 0) ordered reverse: id 2 then id 1
        assertEquals(new RollbackPlanner.ChunkKey("world", 0, 0), plan.batches().get(1).chunk());
        assertEquals(List.of(2L, 1L), plan.batches().get(1).events().stream().map(LogEvent::id).toList());
    }

    @Test
    void groupsByChunkInForwardOrderForRestoreAndIncludesOnlyRolledBack() {
        List<LogEvent> events = List.of(
                new BlockLogEvent(10, 500L, "B", null, "world", 4, 64, 4, ActionType.BLOCK_PLACE, "AIR", null, "STONE", null, true),
                new BlockLogEvent(11, 200L, "B", null, "world", 4, 64, 4, ActionType.BLOCK_PLACE, "AIR", null, "DIRT", null, true),
                new BlockLogEvent(12, 300L, "B", null, "world", 4, 64, 4, ActionType.BLOCK_PLACE, "AIR", null, "SAND", null, false)
        );

        var plan = RollbackPlanner.plan(events, true);
        assertTrue(plan.restore());
        assertEquals(2, plan.totalEvents());
        assertEquals(1, plan.batches().size());
        assertEquals(List.of(11L, 10L), plan.batches().getFirst().events().stream().map(LogEvent::id).toList());
    }
}
