package dev.regionlog.model;

import java.util.Set;

/**
 * Parameterized filter specification shared by lookup, inspect, rollback, and restore.
 */
public record QueryFilter(
        String worldName,
        Integer centerX,
        Integer centerY,
        Integer centerZ,
        Integer radius,
        Long sinceEpochMs,
        String actorFilter,
        Set<ActionType> actions,
        Set<String> materials,
        Boolean rolledBackFilter,
        int limit,
        boolean ascending
) {
    public QueryFilter {
        actions = actions == null ? Set.of() : Set.copyOf(actions);
        materials = materials == null ? Set.of() : Set.copyOf(materials);
        if (limit <= 0) {
            limit = 50;
        }
    }

    public boolean includesBlocks() {
        return actions.isEmpty() || actions.stream().anyMatch(ActionType::isBlockAction);
    }

    public boolean includesContainers() {
        return actions.isEmpty() || actions.stream().anyMatch(ActionType::isContainerAction);
    }

    public QueryFilter withRolledBack(Boolean rolledBack) {
        return new QueryFilter(
                worldName, centerX, centerY, centerZ, radius,
                sinceEpochMs, actorFilter, actions, materials, rolledBack, limit, ascending
        );
    }

    public QueryFilter withOrder(boolean asc, int newLimit) {
        return new QueryFilter(
                worldName, centerX, centerY, centerZ, radius,
                sinceEpochMs, actorFilter, actions, materials, rolledBackFilter, newLimit, asc
        );
    }

    public QueryFilter forExactBlock(String world, int x, int y, int z, int pageLimit) {
        return new QueryFilter(
                world, x, y, z, 0,
                sinceEpochMs, actorFilter, actions, materials, rolledBackFilter, pageLimit, false
        );
    }
}
