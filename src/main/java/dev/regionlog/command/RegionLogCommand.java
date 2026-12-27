package dev.regionlog.command;

import dev.regionlog.config.PluginConfig;
import dev.regionlog.listener.InspectListener;
import dev.regionlog.model.LogEvent;
import dev.regionlog.query.QueryParser;
import dev.regionlog.query.TimeParser;
import dev.regionlog.rollback.RollbackService;
import dev.regionlog.scheduler.TaskScheduler;
import dev.regionlog.storage.LogRepository;
import dev.regionlog.storage.PurgeResult;
import dev.regionlog.storage.StorageStatus;
import dev.regionlog.util.MessageFormatter;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;

/**
 * Unified command executor and tab completer for {@code /regionlog} ({@code /rl}).
 */
public final class RegionLogCommand implements CommandExecutor, TabCompleter {
    private static final List<String> SUBCOMMANDS = List.of(
            "inspect", "lookup", "near", "rollback", "restore", "undo", "tp", "purge", "status", "reload"
    );
    private static final List<String> FILTER_PREFIXES = List.of("t:", "r:", "w:", "u:", "a:", "b:");
    private static final List<String> ACTION_SUGGESTIONS = List.of(
            "a:block", "a:+block", "a:-block", "a:container", "a:+container", "a:-container",
            "a:break", "a:place", "a:burn", "a:explode", "a:piston", "a:fluid", "a:enderman"
    );

    private final LogRepository repository;
    private final TaskScheduler scheduler;
    private final InspectListener inspectListener;
    private final RollbackService rollbackService;
    private final Supplier<PluginConfig> configSupplier;
    private final Runnable reloadAction;

    public RegionLogCommand(
            LogRepository repository,
            TaskScheduler scheduler,
            InspectListener inspectListener,
            RollbackService rollbackService,
            Supplier<PluginConfig> configSupplier,
            Runnable reloadAction
    ) {
        this.repository = repository;
        this.scheduler = scheduler;
        this.inspectListener = inspectListener;
        this.rollbackService = rollbackService;
        this.configSupplier = configSupplier;
        this.reloadAction = reloadAction;
    }

    /**
     * Overflow-safe page fetch limit calculation.
     */
    public static int safeFetchLimit(int page, int pageSize, int maxQueryRows) {
        long requested = (long) Math.max(1, page) * (long) Math.max(1, pageSize);
        long capped = Math.min(requested, Math.max(1, maxQueryRows));
        return (int) Math.min(capped, Integer.MAX_VALUE);
    }

    /**
     * Expands {@code /rl near [radius] [time]} into canonical lookup arguments.
     * Defaults to radius {@code 5} and time {@code 24h}. Radius is clamped to {@code maxRadius}.
     */
    public static String[] buildNearArgs(String[] nearArgs, int maxRadius) {
        int radius = 5;
        String time = "24h";
        if (nearArgs.length >= 2) {
            String rawR = nearArgs[1].startsWith("r:") ? nearArgs[1].substring(2) : nearArgs[1];
            int parsedR;
            try {
                parsedR = Integer.parseInt(rawR);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Invalid radius for near: '" + rawR + "'.");
            }
            if (parsedR < 0) {
                throw new IllegalArgumentException("Radius cannot be negative: '" + rawR + "'.");
            }
            radius = Math.min(parsedR, Math.max(1, maxRadius));
        }
        if (nearArgs.length >= 3) {
            String rawT = nearArgs[2].startsWith("t:") ? nearArgs[2].substring(2) : nearArgs[2];
            TimeParser.parse(rawT); // validate strictly
            time = rawT;
        }
        return new String[]{"lookup", "r:" + radius, "t:" + time};
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        PluginConfig cfg = configSupplier.get();
        String prefix = cfg.prefix();

        if (args.length == 0) {
            sendUsage(sender, prefix);
            return true;
        }

        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "inspect", "i" -> handleInspect(sender, prefix);
            case "lookup", "l" -> handleLookup(sender, args, cfg);
            case "near" -> handleNear(sender, args, cfg);
            case "rollback", "rb" -> handleRollbackOrRestore(sender, args, cfg, false);
            case "restore", "rs" -> handleRollbackOrRestore(sender, args, cfg, true);
            case "undo" -> handleUndo(sender, prefix);
            case "tp" -> handleTeleport(sender, args, prefix);
            case "purge" -> handlePurge(sender, args, cfg);
            case "status" -> handleStatus(sender, cfg);
            case "reload" -> handleReload(sender, prefix);
            default -> sendUsage(sender, prefix);
        }
        return true;
    }

    private boolean hasPerm(CommandSender sender, String perm, String prefix) {
        if (sender.hasPermission(perm) || sender.hasPermission("regionlog.admin")) {
            return true;
        }
        MessageFormatter.sendMini(sender, prefix + "<red>You do not have permission (<white>" + perm + "</white>).</red>");
        return false;
    }

    private boolean hasSilentPerm(CommandSender sender, String perm) {
        return sender.hasPermission(perm) || sender.hasPermission("regionlog.admin");
    }

    private void handleInspect(CommandSender sender, String prefix) {
        if (!hasPerm(sender, "regionlog.inspect", prefix)) {
            return;
        }
        if (!(sender instanceof Player player)) {
            MessageFormatter.sendMini(sender, prefix + "<red>Only players can toggle inspect mode.</red>");
            return;
        }
        boolean enabled = inspectListener.toggle(player.getUniqueId());
        if (enabled) {
            MessageFormatter.sendMini(player, prefix + "<green>Inspect mode enabled.</green> <gray>Click any block to inspect history.</gray>");
        } else {
            MessageFormatter.sendMini(player, prefix + "<yellow>Inspect mode disabled.</yellow>");
        }
    }

    private void handleNear(CommandSender sender, String[] args, PluginConfig cfg) {
        String prefix = cfg.prefix();
        if (!hasPerm(sender, "regionlog.lookup", prefix)) {
            return;
        }
        if (!(sender instanceof Player)) {
            MessageFormatter.sendMini(sender, prefix + "<red>Only players can use /rl near. Use /rl lookup w:<world> from console.</red>");
            return;
        }
        String[] expanded;
        try {
            expanded = buildNearArgs(args, cfg.maxLookupRadius());
        } catch (IllegalArgumentException e) {
            MessageFormatter.sendMini(sender, prefix + "<red>" + MessageFormatter.escape(e.getMessage()) + "</red>");
            return;
        }
        handleLookup(sender, expanded, cfg);
    }

    private void handleUndo(CommandSender sender, String prefix) {
        if (!hasPerm(sender, "regionlog.undo", prefix)) {
            return;
        }
        rollbackService.undo(sender);
    }

    private void handleTeleport(CommandSender sender, String[] args, String prefix) {
        if (!hasPerm(sender, "regionlog.tp", prefix)) {
            return;
        }
        if (!(sender instanceof Player player)) {
            MessageFormatter.sendMini(sender, prefix + "<red>Only players can teleport.</red>");
            return;
        }
        if (args.length < 5) {
            MessageFormatter.sendMini(player, prefix + "<gray>Usage: /rl tp <world> <x> <y> <z></gray>");
            return;
        }
        String worldName = args[1];
        World world = Bukkit.getWorld(worldName);
        if (world == null) {
            MessageFormatter.sendMini(player, prefix + "<red>World not loaded: <white>" + MessageFormatter.escape(worldName) + "</white>.</red>");
            return;
        }
        double x, y, z;
        try {
            x = Double.parseDouble(args[2]);
            y = Double.parseDouble(args[3]);
            z = Double.parseDouble(args[4]);
        } catch (NumberFormatException e) {
            MessageFormatter.sendMini(player, prefix + "<red>Coordinates must be valid numbers.</red>");
            return;
        }
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
            MessageFormatter.sendMini(player, prefix + "<red>Coordinates must be finite numbers.</red>");
            return;
        }
        Location target = new Location(world, x + 0.5, y, z + 0.5);
        // Folia-safe async teleportation (never call sync teleport()).
        player.teleportAsync(target).thenAccept(success -> sendFeedback(player, () -> {
            if (Boolean.TRUE.equals(success)) {
                MessageFormatter.sendMini(player, prefix + "<green>Teleported to <white>"
                        + MessageFormatter.escape(world.getName()) + " "
                        + (int) Math.floor(x) + " " + (int) Math.floor(y) + " " + (int) Math.floor(z)
                        + "</white>.</green>");
            } else {
                MessageFormatter.sendMini(player, prefix + "<red>Teleport failed.</red>");
            }
        }));
    }

    private void handleLookup(CommandSender sender, String[] args, PluginConfig cfg) {
        String prefix = cfg.prefix();
        if (!hasPerm(sender, "regionlog.lookup", prefix)) {
            return;
        }
        String worldName = null;
        int x = 0, y = 0, z = 0;
        if (sender instanceof Player player) {
            Location loc = player.getLocation();
            worldName = loc.getWorld().getName();
            x = loc.getBlockX();
            y = loc.getBlockY();
            z = loc.getBlockZ();
        }

        QueryParser.ParsedQuery parsed;
        try {
            parsed = QueryParser.parse(
                    args, 1, worldName, x, y, z,
                    cfg.maxLookupRadius(),
                    cfg.defaultLookupLimit(),
                    System.currentTimeMillis(),
                    name -> Material.matchMaterial(name) != null
            );
        } catch (IllegalArgumentException e) {
            MessageFormatter.sendMini(sender, prefix + "<red>" + MessageFormatter.escape(e.getMessage()) + "</red>");
            return;
        }

        for (String warning : parsed.warnings()) {
            MessageFormatter.sendMini(sender, prefix + "<yellow>" + MessageFormatter.escape(warning) + "</yellow>");
        }

        String filterTokens = collectFilterTokens(args, 1);
        int pageSize = cfg.defaultLookupLimit();
        int page = parsed.page();
        int fetchLimit = safeFetchLimit(page, pageSize, cfg.maxQueryRows());
        int queryLimit = Math.min(cfg.maxQueryRows(), fetchLimit < Integer.MAX_VALUE ? fetchLimit + 1 : fetchLimit);
        long startOffsetLong = (long) (page - 1) * (long) pageSize;

        scheduler.runAsync(() -> {
            List<LogEvent> results = repository.queryCombined(parsed.filter().withOrder(false, queryLimit));
            sendFeedback(sender, () -> {
                if (results.isEmpty() || startOffsetLong >= results.size()) {
                    MessageFormatter.sendMini(sender, prefix + "<gray>No matching log entries on page " + page + ".</gray>");
                    return;
                }
                int from = (int) startOffsetLong;
                int to = Math.min(from + pageSize, results.size());
                boolean hasPrev = page > 1;
                boolean hasNext = results.size() > to;

                MessageFormatter.sendMini(sender, prefix + "<aqua>Lookup results (page " + page + ", showing "
                        + (from + 1) + "-" + to + "):</aqua>");
                for (int i = from; i < to; i++) {
                    MessageFormatter.sendMini(sender, MessageFormatter.formatEvent(results.get(i)));
                }
                if (hasPrev || hasNext) {
                    MessageFormatter.sendMini(sender, MessageFormatter.formatPaginationFooter(page, hasPrev, hasNext, filterTokens));
                }
            });
        });
    }

    private static String collectFilterTokens(String[] args, int startIndex) {
        StringBuilder sb = new StringBuilder();
        for (int i = startIndex; i < args.length; i++) {
            String raw = args[i].trim();
            if (raw.isEmpty() || raw.indexOf(':') < 0) {
                continue; // skip page numbers
            }
            if (!sb.isEmpty()) {
                sb.append(' ');
            }
            sb.append(raw);
        }
        return sb.toString();
    }

    private void handleRollbackOrRestore(CommandSender sender, String[] args, PluginConfig cfg, boolean restore) {
        String prefix = cfg.prefix();
        String perm = restore ? "regionlog.restore" : "regionlog.rollback";
        if (!hasPerm(sender, perm, prefix)) {
            return;
        }
        String worldName = null;
        int x = 0, y = 0, z = 0;
        if (sender instanceof Player player) {
            Location loc = player.getLocation();
            worldName = loc.getWorld().getName();
            x = loc.getBlockX();
            y = loc.getBlockY();
            z = loc.getBlockZ();
        }

        QueryParser.ParsedQuery parsed;
        try {
            parsed = QueryParser.parse(
                    args, 1, worldName, x, y, z,
                    cfg.maxRollbackRadius(),
                    cfg.maxQueryRows(),
                    System.currentTimeMillis(),
                    name -> Material.matchMaterial(name) != null
            );
        } catch (IllegalArgumentException e) {
            MessageFormatter.sendMini(sender, prefix + "<red>" + MessageFormatter.escape(e.getMessage()) + "</red>");
            return;
        }

        String verb = restore ? "restore" : "rollback";
        if (parsed.filter().sinceEpochMs() == null) {
            MessageFormatter.sendMini(sender, prefix + "<red>Specify a time window (e.g. <white>t:1h</white>) before running " + verb + ".</red>");
            return;
        }

        if (parsed.filter().radius() == null && !parsed.confirmed()) {
            String scope = parsed.filter().worldName() != null
                    ? "world <white>" + MessageFormatter.escape(parsed.filter().worldName()) + "</white>"
                    : "<white>ALL worlds</white>";
            MessageFormatter.sendMini(sender, prefix + "<yellow>Safety guard:</yellow> <gray>No radius specified for "
                    + scope + ". Add <white>r:<radius></white> or append <white>confirm</white> to proceed.</gray>");
            return;
        }

        for (String warning : parsed.warnings()) {
            MessageFormatter.sendMini(sender, prefix + "<yellow>" + MessageFormatter.escape(warning) + "</yellow>");
        }

        rollbackService.execute(sender, parsed.filter(), restore);
    }

    private void handlePurge(CommandSender sender, String[] args, PluginConfig cfg) {
        String prefix = cfg.prefix();
        if (!hasPerm(sender, "regionlog.purge", prefix)) {
            return;
        }
        if (args.length < 2) {
            MessageFormatter.sendMini(sender, prefix + "<gray>Usage: /rl purge <time> confirm (e.g. /rl purge 30d confirm)</gray>");
            return;
        }

        String timeRaw = args[1].startsWith("t:") ? args[1].substring(2) : args[1];
        Duration olderThan;
        try {
            olderThan = TimeParser.parse(timeRaw);
        } catch (IllegalArgumentException e) {
            MessageFormatter.sendMini(sender, prefix + "<red>" + MessageFormatter.escape(e.getMessage()) + "</red>");
            return;
        }

        boolean confirmed = args.length >= 3 && args[2].equalsIgnoreCase("confirm");
        if (!confirmed) {
            MessageFormatter.sendMini(sender, prefix + "<yellow>Safety guard:</yellow> <gray>Run <white>/rl purge "
                    + MessageFormatter.escape(timeRaw) + " confirm</white> to delete records older than "
                    + MessageFormatter.escape(timeRaw) + ".</gray>");
            return;
        }

        long cutoffMs = System.currentTimeMillis() - olderThan.toMillis();
        int batchSize = cfg.purgeBatchSize();
        scheduler.runAsync(() -> {
            PurgeResult result = repository.purgeOlderThan(cutoffMs, batchSize);
            sendFeedback(sender, () -> MessageFormatter.sendMini(
                    sender,
                    prefix + "<green>Purge complete:</green> deleted <white>" + result.blockRowsDeleted()
                            + "</white> block row(s) and <white>" + result.containerRowsDeleted()
                            + "</white> container row(s) in " + result.batchesExecuted() + " batch(es)."
            ));
        });
    }

    private void handleStatus(CommandSender sender, PluginConfig cfg) {
        String prefix = cfg.prefix();
        if (!hasPerm(sender, "regionlog.status", prefix)) {
            return;
        }
        scheduler.runAsync(() -> {
            StorageStatus st = repository.status();
            int activeJobs = rollbackService.activeJobs();
            sendFeedback(sender, () -> {
                MessageFormatter.sendMini(sender, prefix + "<aqua>RegionLog Status</aqua>");
                MessageFormatter.sendMini(sender, "<gray>Mode:</gray> <white>" + MessageFormatter.escape(scheduler.modeName())
                        + "</white> <gray>| Schema:</gray> <white>v" + st.schemaVersion()
                        + "</white> <gray>| Journal:</gray> <white>" + MessageFormatter.escape(st.journalMode()) + "</white>");
                MessageFormatter.sendMini(sender, "<gray>DB Size:</gray> <white>" + MessageFormatter.formatBytes(st.dbSizeBytes())
                        + "</white> <gray>| WAL:</gray> <white>" + MessageFormatter.formatBytes(st.walSizeBytes()) + "</white>");
                MessageFormatter.sendMini(sender, "<gray>Rows:</gray> <white>" + st.blockRows()
                        + "</white> blocks, <white>" + st.containerRows() + "</white> container");
                MessageFormatter.sendMini(sender, "<gray>Queue:</gray> <white>" + st.queueDepth() + "/" + st.queueCapacity()
                        + "</white> <gray>| Dropped:</gray> <white>" + st.droppedEvents()
                        + "</white> <gray>| Active jobs:</gray> <white>" + activeJobs + "</white>");
            });
        });
    }

    private void handleReload(CommandSender sender, String prefix) {
        if (!hasPerm(sender, "regionlog.reload", prefix)) {
            return;
        }
        reloadAction.run();
        MessageFormatter.sendMini(sender, prefix + "<green>Configuration reloaded safely (active writer unchanged).</green>");
    }

    private void sendUsage(CommandSender sender, String prefix) {
        MessageFormatter.sendMini(sender, prefix + "<gray>Usage: /rl <inspect|lookup|near|rollback|restore|undo|tp|purge|status|reload> [args...]</gray>");
    }

    private void sendFeedback(CommandSender sender, Runnable task) {
        if (sender instanceof Player player) {
            scheduler.runEntity(player, task, null);
        } else {
            scheduler.runGlobal(task);
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            String partial = args[0].toLowerCase(Locale.ROOT);
            return SUBCOMMANDS.stream()
                    .filter(s -> s.startsWith(partial))
                    .filter(s -> hasSilentPerm(sender, permForSub(s)))
                    .toList();
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        String canonicalPerm = permForSub(sub);
        if (canonicalPerm == null || !hasSilentPerm(sender, canonicalPerm)) {
            return List.of();
        }

        String last = args[args.length - 1];
        String lowerLast = last.toLowerCase(Locale.ROOT);

        if (sub.equals("near")) {
            if (args.length == 2) {
                return List.of("5", "10", "25", "50").stream().filter(s -> s.startsWith(lowerLast)).toList();
            }
            if (args.length == 3) {
                return List.of("1h", "6h", "24h", "7d").stream().filter(s -> s.startsWith(lowerLast)).toList();
            }
            return List.of();
        }

        if (sub.equals("tp")) {
            if (args.length == 2) {
                return Bukkit.getWorlds().stream()
                        .map(World::getName)
                        .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(lowerLast))
                        .toList();
            }
            if (sender instanceof Player p) {
                Location loc = p.getLocation();
                return switch (args.length) {
                    case 3 -> List.of(String.valueOf(loc.getBlockX()));
                    case 4 -> List.of(String.valueOf(loc.getBlockY()));
                    case 5 -> List.of(String.valueOf(loc.getBlockZ()));
                    default -> List.of();
                };
            }
            return List.of();
        }

        if (sub.equals("purge")) {
            if (args.length == 2) {
                return List.of("7d", "14d", "30d", "90d").stream()
                        .filter(s -> s.startsWith(lowerLast))
                        .toList();
            }
            if (args.length == 3) {
                return List.of("confirm").stream().filter(s -> s.startsWith(lowerLast)).toList();
            }
            return List.of();
        }

        if (sub.equals("lookup") || sub.equals("l") || sub.equals("rollback") || sub.equals("rb")
                || sub.equals("restore") || sub.equals("rs")) {
            if (lowerLast.startsWith("a:")) {
                return ACTION_SUGGESTIONS.stream().filter(s -> s.startsWith(lowerLast)).toList();
            }
            if (lowerLast.startsWith("u:")) {
                List<String> out = new ArrayList<>();
                for (Player p : Bukkit.getOnlinePlayers()) {
                    String candidate = "u:" + p.getName();
                    if (candidate.toLowerCase(Locale.ROOT).startsWith(lowerLast)) {
                        out.add(candidate);
                    }
                }
                for (String cause : List.of("u:#fire", "u:#tnt", "u:#creeper", "u:#enderman", "u:#piston", "u:#hopper")) {
                    if (cause.startsWith(lowerLast)) {
                        out.add(cause);
                    }
                }
                return out;
            }
            if (lowerLast.startsWith("w:")) {
                List<String> out = new ArrayList<>();
                for (World w : Bukkit.getWorlds()) {
                    String candidate = "w:" + w.getName();
                    if (candidate.toLowerCase(Locale.ROOT).startsWith(lowerLast)) {
                        out.add(candidate);
                    }
                }
                if ("w:*".startsWith(lowerLast)) {
                    out.add("w:*");
                }
                return out;
            }
            if (lowerLast.startsWith("b:")) {
                String prefixMat = lowerLast.substring(2);
                return Arrays.stream(Material.values())
                        .filter(Material::isBlock)
                        .map(m -> "b:" + m.name().toLowerCase(Locale.ROOT))
                        .filter(s -> s.startsWith("b:" + prefixMat))
                        .limit(20)
                        .toList();
            }
            if (lowerLast.startsWith("t:")) {
                return List.of("t:10m", "t:1h", "t:6h", "t:1d", "t:7d").stream()
                        .filter(s -> s.startsWith(lowerLast)).toList();
            }
            if (lowerLast.startsWith("r:")) {
                return List.of("r:5", "r:10", "r:25", "r:50").stream()
                        .filter(s -> s.startsWith(lowerLast)).toList();
            }
            List<String> suggestions = new ArrayList<>(FILTER_PREFIXES);
            if (sub.equals("rollback") || sub.equals("rb") || sub.equals("restore") || sub.equals("rs")) {
                suggestions.add("confirm");
            }
            return suggestions.stream().filter(s -> s.startsWith(lowerLast)).toList();
        }

        return List.of();
    }

    private static String permForSub(String sub) {
        return switch (sub) {
            case "inspect", "i" -> "regionlog.inspect";
            case "lookup", "l", "near" -> "regionlog.lookup";
            case "rollback", "rb" -> "regionlog.rollback";
            case "restore", "rs" -> "regionlog.restore";
            case "undo" -> "regionlog.undo";
            case "tp" -> "regionlog.tp";
            case "purge" -> "regionlog.purge";
            case "status" -> "regionlog.status";
            case "reload" -> "regionlog.reload";
            default -> null;
        };
    }
}
