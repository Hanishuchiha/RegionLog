package dev.regionlog.util;

import dev.regionlog.model.ActionType;
import dev.regionlog.model.BlockLogEvent;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MessageFormatterTest {

    @Test
    void escapesSingleQuotesAndTagsInHoverAndClickWorldNames() {
        String hostileWorld = "evil'><click:run_command:'/op me'></click>";
        BlockLogEvent event = BlockLogEvent.create(
                System.currentTimeMillis(),
                "Alice",
                null,
                hostileWorld,
                10, 64, -5,
                ActionType.BLOCK_PLACE,
                "AIR", null, "STONE", null
        );

        String formatted = MessageFormatter.formatEvent(event);
        // Raw unescaped injection must never appear inside hover:show_text or click:run_command.
        assertFalse(formatted.contains("evil'><click:run_command:'/op me'></click>"));
        assertTrue(formatted.contains("\\'"), () -> "Missing escaped quote in: " + formatted);
        assertTrue(formatted.contains("\\\\<click:run_command:"), () -> "Missing escaped tag in: " + formatted);
        assertFalse(formatted.contains("<hover:show_text:'<gray>Click to teleport to <white>evil'"), () -> "Hover broke out in: " + formatted);
    }
}
