package dev.regionlog.rollback;

import java.util.HashSet;
import java.util.Set;

/**
 * Synchronized lock registry ensuring {@code "*"} (server-wide jobs) conflicts with
 * every named world lock, and every named world lock conflicts with {@code "*"}.
 */
public final class WorldLockManager {
    public static final String ALL_WORLDS = "*";

    private final Set<String> active = new HashSet<>();

    public synchronized boolean tryAcquire(String worldKey) {
        String key = (worldKey == null || worldKey.isBlank()) ? ALL_WORLDS : worldKey;
        if (ALL_WORLDS.equals(key)) {
            if (!active.isEmpty()) {
                return false;
            }
            active.add(ALL_WORLDS);
            return true;
        }
        if (active.contains(ALL_WORLDS) || active.contains(key)) {
            return false;
        }
        active.add(key);
        return true;
    }

    public synchronized void release(String worldKey) {
        String key = (worldKey == null || worldKey.isBlank()) ? ALL_WORLDS : worldKey;
        active.remove(key);
    }

    public synchronized int activeCount() {
        return active.size();
    }
}
