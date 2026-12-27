package dev.regionlog.rollback;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorldLockManagerTest {

    @Test
    void wildcardConflictsWithNamedWorldsAndViceVersa() {
        WorldLockManager locks = new WorldLockManager();

        assertTrue(locks.tryAcquire("world"));
        assertFalse(locks.tryAcquire("world"));
        assertFalse(locks.tryAcquire("*"));
        assertTrue(locks.tryAcquire("world_nether"));
        assertEquals(2, locks.activeCount());

        locks.release("world");
        assertFalse(locks.tryAcquire("*"));
        locks.release("world_nether");

        assertTrue(locks.tryAcquire("*"));
        assertFalse(locks.tryAcquire("world"));
        assertFalse(locks.tryAcquire("*"));

        locks.release("*");
        assertEquals(0, locks.activeCount());
        assertTrue(locks.tryAcquire("world"));
    }
}
