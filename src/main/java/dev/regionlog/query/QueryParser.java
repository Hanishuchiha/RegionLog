package dev.regionlog.query;

import dev.regionlog.model.ActionType;
import dev.regionlog.model.QueryFilter;

import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * Parses RegionLog CLI filter expressions:
 * {@code t:<time> r:<radius> w:<world> u:<player|#cause> a:<action> b:<material> [page] [confirm]}
 */
public final class QueryParser {
    private static final Pattern VALID_ACTOR = Pattern.compile("^#?[A-Za-z0-9_\\-]{1,32}$");
    private static final Pattern VALID_MATERIAL = Pattern.compile("^[A-Z0-9_]{1,64}$");
    private static final Pattern VALID_WORLD = Pattern.compile("^[A-Za-z0-9_\\-./]{1,64}$");

    private QueryParser() {
    }

    public record ParsedQuery(QueryFilter filter, int page, boolean confirmed, List<String> warnings) {
    }

    public static ParsedQuery parse(
            String[] args,
            int startIndex,
            String defaultWorldName,
            int centerX,
            int centerY,
            int centerZ,
            int maxRadius,
            int defaultLimit,
            long nowEpochMs,
            Predicate<String> materialValidator
    ) {
        String worldName = defaultWorldName;
        Integer radius = null;
        Long sinceEpochMs = null;
        String actor = null;
        Set<ActionType> actions = EnumSet.noneOf(ActionType.class);
        Set<String> materials = new LinkedHashSet<>();
        int page = 1;
        boolean confirmed = false;
        List<String> warnings = new ArrayList<>();

        for (int i = startIndex; i < args.length; i++) {
            String raw = args[i].trim();
            if (raw.isEmpty()) {
                continue;
            }
            if (raw.equalsIgnoreCase("confirm")) {
                confirmed = true;
                continue;
            }
            int colon = raw.indexOf(':');
            if (colon < 0) {
                try {
                    int parsedPage = Integer.parseInt(raw);
                    if (parsedPage < 1) {
                        throw new IllegalArgumentException("Page number must be >= 1.");
                    }
                    page = parsedPage;
                    continue;
                } catch (NumberFormatException ignored) {
                    throw new IllegalArgumentException("Unknown argument: '" + raw + "'. Use t:, r:, w:, u:, a:, b: filters.");
                }
            }

            String key = raw.substring(0, colon).toLowerCase(Locale.ROOT);
            String value = raw.substring(colon + 1).trim();
            if (value.isEmpty()) {
                throw new IllegalArgumentException("Missing value for filter '" + key + ":'.");
            }

            switch (key) {
                case "t", "time" -> {
                    Duration duration = TimeParser.parse(value);
                    sinceEpochMs = nowEpochMs - duration.toMillis();
                }
                case "r", "radius" -> {
                    int r;
                    try {
                        r = Integer.parseInt(value);
                    } catch (NumberFormatException e) {
                        throw new IllegalArgumentException("Invalid radius: '" + value + "'. Must be a positive integer.");
                    }
                    if (r < 0) {
                        throw new IllegalArgumentException("Radius cannot be negative: '" + value + "'.");
                    }
                    if (r > maxRadius) {
                        warnings.add("Radius clamped from " + r + " to max " + maxRadius + ".");
                        r = maxRadius;
                    }
                    radius = r;
                }
                case "w", "world" -> {
                    if (value.equals("*")) {
                        worldName = null;
                    } else if (!VALID_WORLD.matcher(value).matches()) {
                        throw new IllegalArgumentException("Invalid world filter: '" + value + "'.");
                    } else {
                        worldName = value;
                    }
                }
                case "u", "user" -> {
                    if (!VALID_ACTOR.matcher(value).matches()) {
                        throw new IllegalArgumentException("Invalid user/cause filter: '" + value + "'.");
                    }
                    actor = value;
                }
                case "a", "action" -> parseActions(value, actions);
                case "b", "block" -> parseMaterials(value, materials, materialValidator);
                default -> throw new IllegalArgumentException("Unknown filter key: '" + key + ":'. Valid keys: t, r, w, u, a, b.");
            }
        }

        // Only apply spatial center when radius is specified AND we are querying the sender's world.
        boolean useCenter = radius != null && defaultWorldName != null
                && (worldName == null || worldName.equals(defaultWorldName));

        QueryFilter filter = new QueryFilter(
                worldName,
                useCenter ? centerX : null,
                useCenter ? centerY : null,
                useCenter ? centerZ : null,
                useCenter ? radius : null,
                sinceEpochMs,
                actor,
                actions,
                materials,
                null,
                defaultLimit,
                false
        );
        return new ParsedQuery(filter, page, confirmed, List.copyOf(warnings));
    }

    private static void parseActions(String raw, Set<ActionType> target) {
        for (String part : raw.split(",")) {
            String token = part.trim().toLowerCase(Locale.ROOT);
            if (token.isEmpty()) {
                continue;
            }
            switch (token) {
                case "block" -> target.addAll(ActionType.blockActions());
                case "+block", "place" -> {
                    target.add(ActionType.BLOCK_PLACE);
                    target.add(ActionType.FLUID_PLACE);
                    target.add(ActionType.ENTITY_PLACE);
                    target.add(ActionType.PISTON_EXTEND);
                }
                case "-block", "break" -> {
                    target.add(ActionType.BLOCK_BREAK);
                    target.add(ActionType.BLOCK_BURN);
                    target.add(ActionType.BLOCK_EXPLODE);
                    target.add(ActionType.BLOCK_FADE);
                    target.add(ActionType.FLUID_EMPTY);
                    target.add(ActionType.ENTITY_PICKUP);
                    target.add(ActionType.PISTON_RETRACT);
                }
                case "burn", "fire" -> target.add(ActionType.BLOCK_BURN);
                case "explode" -> target.add(ActionType.BLOCK_EXPLODE);
                case "fade" -> target.add(ActionType.BLOCK_FADE);
                case "piston" -> {
                    target.add(ActionType.PISTON_EXTEND);
                    target.add(ActionType.PISTON_RETRACT);
                }
                case "fluid", "bucket" -> {
                    target.add(ActionType.FLUID_PLACE);
                    target.add(ActionType.FLUID_EMPTY);
                }
                case "enderman", "entity" -> {
                    target.add(ActionType.ENTITY_PICKUP);
                    target.add(ActionType.ENTITY_PLACE);
                }
                case "container" -> target.addAll(ActionType.containerActions());
                case "+container", "add" -> target.add(ActionType.CONTAINER_ADD);
                case "-container", "remove", "take" -> target.add(ActionType.CONTAINER_REMOVE);
                default -> throw new IllegalArgumentException(
                        "Unknown action filter: '" + token + "'. Valid: block, +block, -block, container, +container, -container, break, place, burn, explode, fade, piston, fluid, enderman, add, remove."
                );
            }
        }
    }

    private static void parseMaterials(String raw, Set<String> target, Predicate<String> validator) {
        for (String part : raw.split(",")) {
            String token = part.trim().toUpperCase(Locale.ROOT);
            if (token.startsWith("MINECRAFT:")) {
                token = token.substring("MINECRAFT:".length());
            }
            if (!VALID_MATERIAL.matcher(token).matches()) {
                throw new IllegalArgumentException("Invalid material filter: '" + part + "'.");
            }
            if (validator != null && !validator.test(token)) {
                throw new IllegalArgumentException("Unknown material: '" + part + "'.");
            }
            target.add(token);
        }
    }
}
