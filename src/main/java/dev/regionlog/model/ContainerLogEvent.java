package dev.regionlog.model;

import java.util.Arrays;
import java.util.Objects;

/**
 * Immutable snapshot of a container item transaction.
 * Defensively copies serialized item bytes so callers cannot mutate queued payloads.
 */
public record ContainerLogEvent(
        long id,
        long timestampMs,
        String actorName,
        String actorUuid,
        String worldName,
        int x,
        int y,
        int z,
        ActionType action,
        String containerMaterial,
        String itemMaterial,
        int amount,
        byte[] itemBytes,
        boolean rolledBack
) implements LogEvent {
    public ContainerLogEvent {
        Objects.requireNonNull(actorName, "actorName");
        Objects.requireNonNull(worldName, "worldName");
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(containerMaterial, "containerMaterial");
        Objects.requireNonNull(itemMaterial, "itemMaterial");
        if (!action.isContainerAction()) {
            throw new IllegalArgumentException("ContainerLogEvent requires a container action, got " + action);
        }
        if (amount <= 0) {
            throw new IllegalArgumentException("ContainerLogEvent amount must be positive, got " + amount);
        }
        itemBytes = itemBytes == null ? null : Arrays.copyOf(itemBytes, itemBytes.length);
    }

    @Override
    public byte[] itemBytes() {
        return itemBytes == null ? null : Arrays.copyOf(itemBytes, itemBytes.length);
    }

    public static ContainerLogEvent create(
            long timestampMs,
            String actorName,
            String actorUuid,
            String worldName,
            int x,
            int y,
            int z,
            ActionType action,
            String containerMaterial,
            String itemMaterial,
            int amount,
            byte[] itemBytes
    ) {
        return new ContainerLogEvent(
                0L, timestampMs, actorName, actorUuid, worldName,
                x, y, z, action, containerMaterial, itemMaterial, amount, itemBytes, false
        );
    }
}
