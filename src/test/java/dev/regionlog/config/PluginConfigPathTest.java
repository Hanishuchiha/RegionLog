package dev.regionlog.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PluginConfigPathTest {

    @TempDir
    Path dataFolder;

    @Test
    void acceptsRelativePathsInsideDataFolder() {
        assertEquals(
                dataFolder.resolve("regionlog.db").toAbsolutePath().normalize(),
                PluginConfig.resolveConfinedPath(dataFolder, "regionlog.db")
        );
        assertEquals(
                dataFolder.resolve("data/logs.db").toAbsolutePath().normalize(),
                PluginConfig.resolveConfinedPath(dataFolder, "data/logs.db")
        );
    }

    @Test
    void rejectsTraversalAndEscapingAbsolutePaths() {
        assertThrows(IllegalArgumentException.class, () -> PluginConfig.resolveConfinedPath(dataFolder, "../outside.db"));
        assertThrows(IllegalArgumentException.class, () -> PluginConfig.resolveConfinedPath(dataFolder, "sub/../../outside.db"));
        assertThrows(IllegalArgumentException.class, () -> PluginConfig.resolveConfinedPath(dataFolder, ""));
        assertThrows(IllegalArgumentException.class, () -> PluginConfig.resolveConfinedPath(dataFolder, "   "));
    }
}
