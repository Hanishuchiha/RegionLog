package dev.regionlog.model;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Supported logged action types stored compactly by numeric id.
 */
public enum ActionType {
    BLOCK_BREAK(1, "block", -1, "break"),
    BLOCK_PLACE(2, "block", 1, "place"),
    BLOCK_BURN(3, "block", -1, "burn"),
    BLOCK_EXPLODE(4, "block", -1, "explode"),
    BLOCK_FADE(5, "block", -1, "fade"),
    PISTON_EXTEND(6, "block", 1, "piston-extend"),
    PISTON_RETRACT(7, "block", -1, "piston-retract"),
    FLUID_PLACE(8, "block", 1, "fluid-place"),
    FLUID_EMPTY(9, "block", -1, "fluid-empty"),
    ENTITY_PICKUP(10, "block", -1, "pickup"),
    ENTITY_PLACE(11, "block", 1, "entity-place"),
    CONTAINER_ADD(20, "container", 1, "add"),
    CONTAINER_REMOVE(21, "container", -1, "remove");

    private static final Map<Integer, ActionType> BY_ID;

    static {
        Map<Integer, ActionType> map = new HashMap<>();
        for (ActionType type : values()) {
            map.put(type.id, type);
        }
        BY_ID = Collections.unmodifiableMap(map);
    }

    private final int id;
    private final String category;
    private final int sign;
    private final String label;

    ActionType(int id, String category, int sign, String label) {
        this.id = id;
        this.category = category;
        this.sign = sign;
        this.label = label;
    }

    public int id() {
        return id;
    }

    public String category() {
        return category;
    }

    /** -1 for removal/break/take, +1 for addition/place/deposit. */
    public int sign() {
        return sign;
    }

    public String label() {
        return label;
    }

    public boolean isBlockAction() {
        return "block".equals(category);
    }

    public boolean isContainerAction() {
        return "container".equals(category);
    }

    public static ActionType fromId(int id) {
        ActionType type = BY_ID.get(id);
        if (type == null) {
            throw new IllegalArgumentException("Unknown ActionType id: " + id);
        }
        return type;
    }

    public static java.util.List<ActionType> blockActions() {
        return Arrays.stream(values()).filter(ActionType::isBlockAction).toList();
    }

    public static java.util.List<ActionType> containerActions() {
        return Arrays.stream(values()).filter(ActionType::isContainerAction).toList();
    }
}
