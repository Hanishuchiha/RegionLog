package dev.regionlog.util;

import dev.regionlog.model.BlockLogEvent;
import dev.regionlog.model.ContainerLogEvent;
import dev.regionlog.model.LogEvent;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.command.CommandSender;

import java.time.Duration;

/**
 * Formats MiniMessage output safely, escaping untrusted strings like player names
 * and world names before placing them in text or click commands.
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

    /** Escapes single quotes and backslashes for MiniMessage quoted attribute values. */
    public static String escapeCommandArg(String text) {
        if (text == null) {
            return "";
        }
        return text.replace("\\", "\\\\").replace("'", "\\'");
    }

    public static String formatEvent(LogEvent event) {
        String ago = formatAgo(Math.max(0L, System.currentTimeMillis() - event.timestampMs()));
        String actor = escape(event.actorName());
        String rbTag = event.rolledBack() ? " <dark_gray>[RB]</dark_gray>" : "";

        String safeWorldCmd = escapeCommandArg(event.worldName());
        String hoverWorld = escapeCommandArg(escape(event.worldName()));
        String coords = "<click:run_command:'/rl tp " + safeWorldCmd + " "
                + event.x() + " " + event.y() + " " + event.z() + "'>"
                + "<hover:show_text:'<gray>Click to teleport to <white>" + hoverWorld
                + " " + event.x() + " " + event.y() + " " + event.z() + "</white></gray>'>"
                + "<dark_gray>(" + event.x() + "," + event.y() + "," + event.z() + ")</dark_gray>"
                + "</hover></click>";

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

    public static String formatPaginationFooter(int page, boolean hasPrev, boolean hasNext, String queryTokens) {
        String prefixTokens = (queryTokens == null || queryTokens.isBlank()) ? "" : queryTokens.trim() + " ";
        String safeTokens = escapeCommandArg(prefixTokens);

        String prevPart = hasPrev
                ? "<click:run_command:'/rl lookup " + safeTokens + (page - 1)
                + "'><hover:show_text:'<gray>Go to page " + (page - 1) + "</gray>'><aqua>[Prev]</aqua></hover></click>"
                : "<dark_gray>[Prev]</dark_gray>";
        String nextPart = hasNext
                ? "<click:run_command:'/rl lookup " + safeTokens + (page + 1)
                + "'><hover:show_text:'<gray>Go to page " + (page + 1) + "</gray>'><aqua>[Next]</aqua></hover></click>"
                : "<dark_gray>[Next]</dark_gray>";
        return prevPart + " <gray>| Page <white>" + page + "</white> |</gray> " + nextPart;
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
