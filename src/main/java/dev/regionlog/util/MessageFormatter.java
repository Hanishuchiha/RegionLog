package dev.regionlog.util;

import dev.regionlog.model.BlockLogEvent;
import dev.regionlog.model.ContainerLogEvent;
import dev.regionlog.model.LogEvent;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.command.CommandSender;

import java.time.Duration;

/**
 * Formats MiniMessage output safely, escaping untrusted strings like player names.
 */
public final class MessageFormatter {
    private static final MiniMessage MM = MiniMessage.miniMessage();

    private MessageFormatter() {
    }

    public static void sendMini(CommandSender sender, String miniMessage) {
        sender.sendMessage(MM.deserialize(miniMessage));
    }

    public static String escape(String text) {
        return text == null ? "" : MM.escapeTags(text);
    }

    public static String formatEvent(LogEvent event) {
        String ago = formatAgo(Math.max(0L, System.currentTimeMillis() - event.timestampMs()));
        String actor = escape(event.actorName());
        String rbTag = event.rolledBack() ? " <dark_gray>[RB]</dark_gray>" : "";
        String coords = "<dark_gray>(" + event.x() + "," + event.y() + "," + event.z() + ")</dark_gray>";

        if (event instanceof BlockLogEvent be) {
            String signColor = be.action().sign() >= 0 ? "<green>+</green>" : "<red>-</red>";
            String mat = be.action().sign() >= 0 ? be.newMaterial() : be.oldMaterial();
            return "<gray>" + ago + " ago</gray> " + signColor
                    + " <aqua>" + actor + "</aqua> <white>" + be.action().label()
                    + " " + escape(mat.toLowerCase()) + "</white> " + coords + rbTag;
        } else if (event instanceof ContainerLogEvent ce) {
            String signColor = ce.action().sign() >= 0 ? "<green>+</green>" : "<red>-</red>";
            return "<gray>" + ago + " ago</gray> " + signColor
                    + " <aqua>" + actor + "</aqua> <white>" + ce.action().label()
                    + " " + ce.amount() + "x " + escape(ce.itemMaterial().toLowerCase())
                    + "</white> <gray>(" + escape(ce.containerMaterial().toLowerCase()) + ")</gray> "
                    + coords + rbTag;
        }
        return "<gray>" + ago + " ago</gray> <aqua>" + actor + "</aqua> " + coords + rbTag;
    }

    public static String formatAgo(long millis) {
        Duration d = Duration.ofMillis(millis);
        long days = d.toDays();
        if (days > 0) {
            return days + "d";
        }
        long hours = d.toHours();
        if (hours > 0) {
            return hours + "h";
        }
        long minutes = d.toMinutes();
        if (minutes > 0) {
            return minutes + "m";
        }
        return d.toSeconds() + "s";
    }

    public static String formatBytes(long bytes) {
        if (bytes < 1024L) {
            return bytes + " B";
        }
        double kb = bytes / 1024.0;
        if (kb < 1024.0) {
            return String.format("%.1f KB", kb);
        }
        double mb = kb / 1024.0;
        if (mb < 1024.0) {
            return String.format("%.2f MB", mb);
        }
        return String.format("%.2f GB", mb / 1024.0);
    }
}
