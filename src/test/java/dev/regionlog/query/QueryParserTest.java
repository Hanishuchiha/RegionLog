package dev.regionlog.query;

import dev.regionlog.command.RegionLogCommand;
import dev.regionlog.model.ActionType;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class QueryParserTest {
    private static final long NOW = 1_700_000_000_000L;
    private static final Set<String> VALID_MATS = Set.of("STONE", "OAK_LOG", "CHEST", "DIAMOND");

    @Test
    void parsesAllFiltersAndPage() {
        String[] args = {"lookup", "t:2h", "r:25", "u:Notch", "a:+block,remove", "b:stone,minecraft:diamond", "2"};
        var parsed = QueryParser.parse(args, 1, "world", 10, 64, -5, 100, 8, NOW, VALID_MATS::contains);

        assertEquals(2, parsed.page());
        assertFalse(parsed.confirmed());
        assertTrue(parsed.warnings().isEmpty());
        assertEquals("world", parsed.filter().worldName());
        assertEquals(10, parsed.filter().centerX());
        assertEquals(25, parsed.filter().radius());
        assertEquals(NOW - 7_200_000L, parsed.filter().sinceEpochMs());
        assertEquals("Notch", parsed.filter().actorFilter());
        assertTrue(parsed.filter().actions().contains(ActionType.BLOCK_PLACE));
        assertTrue(parsed.filter().actions().contains(ActionType.CONTAINER_REMOVE));
        assertFalse(parsed.filter().actions().contains(ActionType.BLOCK_BREAK));
        assertEquals(Set.of("STONE", "DIAMOND"), parsed.filter().materials());
    }

    @Test
    void parsesWorldFilterWildcardAndConfirmFlag() {
        var worldParsed = QueryParser.parse(
                new String[]{"rollback", "t:1h", "w:world_nether", "confirm"},
                1, "world", 0, 64, 0, 100, 8, NOW, VALID_MATS::contains
        );
        assertEquals("world_nether", worldParsed.filter().worldName());
        assertNull(worldParsed.filter().radius());
        assertTrue(worldParsed.confirmed());

        var wildcardParsed = QueryParser.parse(
                new String[]{"rollback", "t:1h", "w:*", "confirm"},
                1, "world", 0, 64, 0, 100, 8, NOW, VALID_MATS::contains
        );
        assertNull(wildcardParsed.filter().worldName());
        assertTrue(wildcardParsed.confirmed());

        assertThrows(IllegalArgumentException.class, () ->
                QueryParser.parse(new String[]{"lookup", "w:world;DROP"}, 1, "world", 0, 64, 0, 50, 8, NOW, VALID_MATS::contains));
    }

    @Test
    void safeFetchLimitPreventsIntOverflow() {
        assertEquals(50_000, RegionLogCommand.safeFetchLimit(Integer.MAX_VALUE, 8, 50_000));
        assertEquals(16, RegionLogCommand.safeFetchLimit(2, 8, 50_000));
    }

    @Test
    void buildNearArgsAppliesDefaultsAndClampsRadius() {
        String[] defaults = RegionLogCommand.buildNearArgs(new String[]{"near"}, 100);
        assertEquals("lookup", defaults[0]);
        assertEquals("r:5", defaults[1]);
        assertEquals("t:24h", defaults[2]);

        String[] clamped = RegionLogCommand.buildNearArgs(new String[]{"near", "500", "2h"}, 50);
        assertEquals("r:50", clamped[1]);
        assertEquals("t:2h", clamped[2]);

        assertThrows(IllegalArgumentException.class, () ->
                RegionLogCommand.buildNearArgs(new String[]{"near", "-5"}, 50));
        assertThrows(IllegalArgumentException.class, () ->
                RegionLogCommand.buildNearArgs(new String[]{"near", "10", "badtime"}, 50));
    }

    @Test
    void capsRadiusAtConfiguredMaximum() {
        String[] args = {"rollback", "t:1h", "r:500"};
        var parsed = QueryParser.parse(args, 1, "world", 0, 64, 0, 100, 8, NOW, VALID_MATS::contains);

        assertEquals(100, parsed.filter().radius());
        assertEquals(1, parsed.warnings().size());
        assertTrue(parsed.warnings().getFirst().contains("100"));
    }

    @Test
    void rejectsSqlInjectionAndInvalidFilters() {
        assertThrows(IllegalArgumentException.class, () ->
                QueryParser.parse(new String[]{"lookup", "u:Steve' OR '1'='1"}, 1, "world", 0, 64, 0, 50, 8, NOW, VALID_MATS::contains));
        assertThrows(IllegalArgumentException.class, () ->
                QueryParser.parse(new String[]{"lookup", "b:STONE;DROP TABLE block_logs;--"}, 1, "world", 0, 64, 0, 50, 8, NOW, VALID_MATS::contains));
        assertThrows(IllegalArgumentException.class, () ->
                QueryParser.parse(new String[]{"lookup", "b:UNKNOWN_BLOCK"}, 1, "world", 0, 64, 0, 50, 8, NOW, VALID_MATS::contains));
        assertThrows(IllegalArgumentException.class, () ->
                QueryParser.parse(new String[]{"lookup", "r:-10"}, 1, "world", 0, 64, 0, 50, 8, NOW, VALID_MATS::contains));
        assertThrows(IllegalArgumentException.class, () ->
                QueryParser.parse(new String[]{"lookup", "x:123"}, 1, "world", 0, 64, 0, 50, 8, NOW, VALID_MATS::contains));
        assertThrows(IllegalArgumentException.class, () ->
                QueryParser.parse(new String[]{"lookup", "u:"}, 1, "world", 0, 64, 0, 50, 8, NOW, VALID_MATS::contains));
    }

    @Test
    void acceptsHashPrefixedCauseActors() {
        var parsed = QueryParser.parse(new String[]{"lookup", "u:#enderman", "a:enderman"}, 1, "world", 0, 64, 0, 50, 8, NOW, VALID_MATS::contains);
        assertEquals("#enderman", parsed.filter().actorFilter());
        assertEquals(Set.of(ActionType.ENTITY_PICKUP, ActionType.ENTITY_PLACE), parsed.filter().actions());
    }
}
