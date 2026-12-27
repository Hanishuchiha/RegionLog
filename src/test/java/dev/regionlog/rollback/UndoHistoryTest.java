package dev.regionlog.rollback;

import dev.regionlog.model.QueryFilter;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UndoHistoryTest {

    @Test
    void recordsAndInvertsLastJobPerSender() {
        UndoHistory history = new UndoHistory(2);
        QueryFilter filter = new QueryFilter("world", 0, 64, 0, 10, 1000L, "Alice", Set.of(), Set.of(), null, 500, false);

        assertNull(history.get("p1"));

        history.record("p1", filter, false); // rollback
        UndoHistory.LastJob first = history.get("p1");
        assertFalse(first.wasRestore());
        assertTrue(first.inverseRestore()); // undo should restore
        assertEquals(filter, first.filter());

        history.record("p1", filter, true); // restore
        UndoHistory.LastJob second = history.get("p1");
        assertTrue(second.wasRestore());
        assertFalse(second.inverseRestore()); // undo should rollback
    }

    @Test
    void enforcesMaxCapacity() {
        UndoHistory history = new UndoHistory(2);
        QueryFilter f = new QueryFilter("world", 0, 64, 0, 5, 1000L, null, Set.of(), Set.of(), null, 100, false);
        history.record("a", f, false);
        history.record("b", f, false);
        history.record("c", f, false);
        assertEquals(2, history.size());
    }
}
