package dev.regionlog.model;

/**
 * Immutable snapshot of a logged world event.
 * Never holds live Bukkit Block, Entity, or ItemStack references.
 */
public sealed interface LogEvent permits BlockLogEvent, ContainerLogEvent {
    long id();
    long timestampMs();
    String actorName();
    String actorUuid();
    String worldName();
    int x();
    int y();
    int z();
    ActionType action();
    boolean rolledBack();

    default int chunkX() {
        return x() >> 4;
    }

    default int chunkZ() {
        return z() >> 4;
    }
}
