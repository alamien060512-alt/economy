package dev.smpcore.moderation;

import dev.smpcore.menu.ConfirmMenu;
import dev.smpcore.Module;
import dev.smpcore.SMPCorePlugin;
import dev.smpcore.command.BaseCommand;
import dev.smpcore.database.DatabaseManager;
import dev.smpcore.menu.Menu;
import dev.smpcore.player.PlayerDirectory.KnownPlayer;
import dev.smpcore.util.Formats;
import dev.smpcore.util.Items;
import dev.smpcore.util.Messages;
import dev.smpcore.util.Text;
import io.papermc.paper.ban.BanListType;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.persistence.PersistentDataType;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** /report and /sus, plus registration of the anti-cheat hooks, built-in checks and freezing. */
public final class ModerationFeature extends BaseCommand implements Module, Listener {

    private static final int PER_PAGE = 45;
    private static final int SHOWN = 8;
    private static final long REPORT_SCORE_WINDOW = Duration.ofDays(1).toMillis();
    private static final Map<Material, String> REASONS = reasons();

    /** Where a spectating staff member came from, kept on the player so it survives a restart. */
    private final NamespacedKey spectateKey;
    private final Map<UUID, Long> cooldowns = new HashMap<>();

    private record Suspect(UUID id, String name, int score, int reports) {
    }

    private record Entry(String title, String detail, long at) {
    }

    private record Dossier(int score, long reportCount, List<Entry> flags, List<Entry> reports) {
    }

    public ModerationFeature(SMPCorePlugin plugin) {
        super(plugin);
        this.spectateKey = new NamespacedKey(plugin, "spectate_return");
    }

    private static Map<Material, String> reasons() {
        Map<Material, String> reasons = new java.util.LinkedHashMap<>();
        reasons.put(Material.FEATHER, "Fly/Speed");
        reasons.put(Material.REPEATER, "Baritone/Bot");
        reasons.put(Material.IRON_SWORD, "KillAura/Combat Cheat");
        reasons.put(Material.DIAMOND_ORE, "X-Ray");
        reasons.put(Material.END_CRYSTAL, "AutoClicker/FastCrystal");
        reasons.put(Material.PAPER, "Other/Griefing");
        return reasons;
    }

    @Override
    public void enable() {
        register("report", "sus");
        var manager = plugin.getServer().getPluginManager();
        manager.registerEvents(this, plugin);
        manager.registerEvents(new FreezeListener(plugin), plugin);
        manager.registerEvents(new BuiltInChecks(plugin), plugin);
        // Anti-cheats may enable after us, so hook them on the first tick.
        plugin.getServer().getScheduler().runTask(plugin, () -> new AntiCheatHooks(plugin).register());
    }

    private void report(Player reporter, KnownPlayer target, String reason) {
        UUID id = reporter.getUniqueId();
        if (target.uuid().equals(id)) {
            Messages.send(reporter, "<red>You cannot report yourself.");
            return;
        }
        long now = System.currentTimeMillis();
        long wait = cooldowns.getOrDefault(id, 0L) - now;
        if (wait > 0) {
            Messages.send(reporter, "<red>Wait " + Formats.duration((wait + 999) / 1000) + " before reporting again.");
            return;
        }
        cooldowns.put(id, now + plugin.configs().main().getLong("reports.cooldown-seconds", 60) * 1000);
        int weight = plugin.configs().main().getInt("reports.suspicion-per-report", 5);
        String reporterName = reporter.getName();
        plugin.tasks().then(plugin.database().transaction(connection -> {
            // One reporter only raises a target's score once a day, so reports cannot be farmed.
            boolean counted;
            try (PreparedStatement statement = DatabaseManager.prepare(connection,
                    "SELECT 1 FROM reports WHERE reporter_uuid = ? AND target_uuid = ? AND created_at > ?",
                    id.toString(), target.uuid().toString(), now - REPORT_SCORE_WINDOW);
                 ResultSet result = statement.executeQuery()) {
                counted = result.next();
            }
            DatabaseManager.execute(connection,
                    "INSERT INTO reports (reporter_uuid, target_uuid, reason, created_at) VALUES (?, ?, ?, ?)",
                    id.toString(), target.uuid().toString(), reason, now);
            return !counted;
        }), scores -> {
            if (scores) {
                plugin.sus().addScore(target.uuid(), weight);
            }
            Messages.send(reporter, "<green>Thank you. Staff have been told.");
            plugin.sus().alert(target.name(), "<gray>reported by <white><reporter></white>: <yellow><reason>",
                    Messages.value("reporter", reporterName), Messages.value("reason", reason));
        }, failure -> Messages.error(reporter, failure));
    }

    private final class ReportMenu extends Menu {

        ReportMenu(Player reporter, KnownPlayer target) {
            super(3, Text.mm("<dark_red>Report " + target.name()));
            int slot = 10;
            for (Map.Entry<Material, String> reason : REASONS.entrySet()) {
                button(slot++, Items.icon(reason.getKey(), "<yellow>" + reason.getValue(), "<gray>Click to report"),
                        click -> {
                            reporter.closeInventory();
                            report(reporter, target, reason.getValue());
                        });
            }
        }
    }

    private void overview(Player staff, int page) {
        plugin.tasks().then(plugin.database().transaction(connection -> {
            List<Suspect> suspects = new ArrayList<>();
            try (PreparedStatement statement = DatabaseManager.prepare(connection, """
                    SELECT s.uuid, COALESCE(p.name, 'Unknown'), s.score,
                           (SELECT COUNT(*) FROM reports r WHERE r.target_uuid = s.uuid)
                    FROM sus_scores s LEFT JOIN players p ON p.uuid = s.uuid
                    WHERE s.score > 0 OR s.frozen = 1
                    ORDER BY s.score DESC, s.uuid LIMIT ? OFFSET ?""", PER_PAGE + 1, page * PER_PAGE);
                 ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    suspects.add(new Suspect(UUID.fromString(result.getString(1)), result.getString(2),
                            result.getInt(3), result.getInt(4)));
                }
            }
            return suspects;
        }), suspects -> plugin.menus().open(staff, new OverviewMenu(staff, page, suspects)),
                failure -> Messages.error(staff, failure));
    }

    private final class OverviewMenu extends Menu {

        OverviewMenu(Player staff, int page, List<Suspect> suspects) {
            super(6, Text.mm("<dark_red>Suspicious Players"));
            for (int i = 0; i < Math.min(PER_PAGE, suspects.size()); i++) {
                Suspect suspect = suspects.get(i);
                button(i, Items.head(suspect.id(), suspect.name(), Items.line(colour(suspect.score()) + suspect.name()),
                                List.of(Items.line("<gray>Suspicion: " + colour(suspect.score()) + suspect.score() + "%"),
                                        Items.line("<gray>Reports: <white>" + suspect.reports()),
                                        Items.line("<yellow>Click to inspect"))),
                        click -> inspect(staff, new KnownPlayer(suspect.id(), suspect.name())));
            }
            pageButtons(page, suspects.size() > PER_PAGE, next -> overview(staff, next));
        }
    }

    private static String colour(int score) {
        return score >= 70 ? "<red>" : score >= 35 ? "<gold>" : "<yellow>";
    }

    private void inspect(Player staff, KnownPlayer target) {
        String id = target.uuid().toString();
        plugin.tasks().then(plugin.database().transaction(connection -> {
            int score = 0;
            try (PreparedStatement statement = DatabaseManager.prepare(connection,
                    "SELECT score FROM sus_scores WHERE uuid = ?", id);
                 ResultSet result = statement.executeQuery()) {
                if (result.next()) {
                    score = result.getInt(1);
                }
            }
            long reportCount = 0;
            try (PreparedStatement statement = DatabaseManager.prepare(connection,
                    "SELECT COUNT(*) FROM reports WHERE target_uuid = ?", id);
                 ResultSet result = statement.executeQuery()) {
                if (result.next()) {
                    reportCount = result.getLong(1);
                }
            }
            List<Entry> flags = new ArrayList<>();
            try (PreparedStatement statement = DatabaseManager.prepare(connection, """
                    SELECT source || ': ' || check_name, COALESCE(details, ''), created_at FROM sus_logs
                    WHERE target_uuid = ? ORDER BY created_at DESC LIMIT ?""", id, SHOWN);
                 ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    flags.add(new Entry(result.getString(1), result.getString(2), result.getLong(3)));
                }
            }
            List<Entry> reports = new ArrayList<>();
            try (PreparedStatement statement = DatabaseManager.prepare(connection, """
                    SELECT r.reason, COALESCE(p.name, 'Unknown'), r.created_at FROM reports r
                    LEFT JOIN players p ON p.uuid = r.reporter_uuid
                    WHERE r.target_uuid = ? ORDER BY r.created_at DESC LIMIT ?""", id, SHOWN);
                 ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    reports.add(new Entry(result.getString(1), "by " + result.getString(2), result.getLong(3)));
                }
            }
            return new Dossier(score, reportCount, flags, reports);
        }), dossier -> plugin.menus().open(staff, new InspectMenu(staff, target, dossier)),
                failure -> Messages.error(staff, failure));
    }

    private static List<Component> history(List<Entry> entries) {
        List<Component> lore = new ArrayList<>();
        long now = System.currentTimeMillis();
        for (Entry entry : entries) {
            // Titles and details come from players and other plugins, so they are never parsed as tags.
            lore.add(Component.text(entry.title() + " - " + Formats.duration((now - entry.at()) / 1000) + " ago")
                    .color(net.kyori.adventure.text.format.NamedTextColor.WHITE)
                    .decoration(net.kyori.adventure.text.format.TextDecoration.ITALIC, false));
            String detail = entry.detail().length() > 50 ? entry.detail().substring(0, 50) + "..." : entry.detail();
            lore.add(Component.text("  " + detail)
                    .color(net.kyori.adventure.text.format.NamedTextColor.GRAY)
                    .decoration(net.kyori.adventure.text.format.TextDecoration.ITALIC, false));
        }
        if (lore.isEmpty()) {
            lore.add(Items.line("<gray>None"));
        }
        return lore;
    }

    private final class InspectMenu extends Menu {

        InspectMenu(Player staff, KnownPlayer target, Dossier dossier) {
            super(3, Text.mm("<dark_red>Inspect " + target.name()));
            Player online = plugin.getServer().getPlayer(target.uuid());
            boolean frozen = plugin.sus().isFrozen(target.uuid());
            button(4, Items.head(target.uuid(), target.name(), Items.line("<white>" + target.name()), List.of(
                    Items.line("<gray>Suspicion: " + colour(dossier.score()) + dossier.score() + "%"),
                    Items.line("<gray>Total reports: <white>" + dossier.reportCount()),
                    Items.line(online == null ? "<red>Offline" : "<green>Online, " + online.getPing() + "ms"),
                    Items.line(frozen ? "<aqua>Frozen" : "<gray>Not frozen"))), null);
            button(11, Items.icon(org.bukkit.inventory.ItemStack.of(Material.WRITABLE_BOOK),
                    Items.line("<gold>Anti-cheat flags"), history(dossier.flags())), null);
            button(15, Items.icon(org.bukkit.inventory.ItemStack.of(Material.BOOK),
                    Items.line("<gold>Player reports"), history(dossier.reports())), null);
            button(18, Items.icon(Material.ENDER_EYE, "<light_purple>Silent spectate",
                    "<gray>/sus stop returns you"), click -> {
                staff.closeInventory();
                spectate(staff, target);
            });
            button(19, Items.icon(Material.ENDER_PEARL, "<light_purple>Teleport"), click -> {
                staff.closeInventory();
                visit(staff, target);
            });
            button(21, Items.icon(frozen ? Material.WATER_BUCKET : Material.PACKED_ICE,
                    frozen ? "<aqua>Unfreeze" : "<aqua>Freeze"), click -> {
                plugin.sus().setFrozen(target.uuid(), !frozen);
                Player current = plugin.getServer().getPlayer(target.uuid());
                if (current != null) {
                    current.closeInventory();
                    Messages.send(current, frozen ? "<green>You have been unfrozen."
                            : "<red>You have been frozen by staff. Do not log out. Use /msg to talk.");
                }
                inspect(staff, target);
            });
            button(23, Items.icon(Material.MILK_BUCKET, "<green>Clear record",
                    "<gray>Resets the score, flags and reports"), click -> {
                plugin.database().update("DELETE FROM sus_logs WHERE target_uuid = ?", target.uuid().toString());
                plugin.database().update("DELETE FROM reports WHERE target_uuid = ?", target.uuid().toString());
                plugin.database().update("UPDATE sus_scores SET score = 0 WHERE uuid = ?", target.uuid().toString());
                inspect(staff, target);
            });
            button(26, Items.icon(Material.NETHERITE_AXE, "<red>Punish"),
                    click -> plugin.menus().open(staff, new PunishMenu(staff, target)));
        }
    }

    private final class PunishMenu extends Menu {

        PunishMenu(Player staff, KnownPlayer target) {
            super(3, Text.mm("<dark_red>Punish " + target.name()));
            button(10, Items.icon(Material.LEATHER_BOOTS, "<yellow>Kick"), click -> {
                staff.closeInventory();
                Player online = plugin.getServer().getPlayer(target.uuid());
                if (online != null) {
                    online.kick(Text.mm("<red>You were kicked by staff."));
                    Messages.send(staff, "<green>Kicked <name>.", Messages.value("name", target.name()));
                } else {
                    Messages.send(staff, "<red>That player is offline.");
                }
            });
            ban(staff, target, 12, Material.IRON_BARS, "<gold>Ban 1 day", Duration.ofDays(1));
            ban(staff, target, 14, Material.IRON_BLOCK, "<gold>Ban 7 days", Duration.ofDays(7));
            ban(staff, target, 16, Material.BEDROCK, "<red>Permanent ban", null);
            button(22, Items.icon(Material.ARROW, "<gray>Back"), click -> inspect(staff, target));
        }

        private void ban(Player staff, KnownPlayer target, int slot, Material icon, String label, Duration length) {
            button(slot, Items.icon(icon, label, "<gray>Asks you to confirm"), click ->
                    plugin.menus().open(staff, new ConfirmMenu("<dark_red>Ban " + target.name() + "?",
                            Items.icon(icon, label), "<red><bold>Ban", () -> {
                staff.closeInventory();
                Bukkit.getBanList(BanListType.PROFILE).addBan(Bukkit.createProfile(target.uuid(), target.name()),
                        "Cheating or rule breaking", length, staff.getName());
                Player online = plugin.getServer().getPlayer(target.uuid());
                if (online != null) {
                    online.kick(Text.mm("<red>You have been banned."));
                }
                Messages.send(staff, "<green>Banned <name>.", Messages.value("name", target.name()));
            }, () -> inspect(staff, target))));
        }
    }

    private boolean visit(Player staff, KnownPlayer target) {
        Player online = plugin.getServer().getPlayer(target.uuid());
        if (online == null) {
            Messages.send(staff, "<red>That player is offline.");
            return false;
        }
        staff.teleport(online.getLocation());
        return true;
    }

    private void spectate(Player staff, KnownPlayer target) {
        Player online = plugin.getServer().getPlayer(target.uuid());
        if (online == null || online.equals(staff)) {
            Messages.send(staff, "<red>That player cannot be spectated.");
            return;
        }
        var data = staff.getPersistentDataContainer();
        if (!data.has(spectateKey)) {
            Location here = staff.getLocation();
            data.set(spectateKey, PersistentDataType.STRING, here.getWorld().getName() + ";" + here.getX() + ";"
                    + here.getY() + ";" + here.getZ() + ";" + here.getYaw() + ";" + here.getPitch() + ";"
                    + staff.getGameMode().name());
        }
        for (Player viewer : plugin.getServer().getOnlinePlayers()) {
            if (!viewer.hasPermission("core.sus.staff")) {
                viewer.hidePlayer(plugin, staff);
            }
        }
        staff.setGameMode(GameMode.SPECTATOR);
        staff.teleport(online.getLocation());
        Messages.send(staff, "<light_purple>Spectating <name> silently. /sus stop to return.",
                Messages.value("name", target.name()));
    }

    private void stopSpectating(Player staff) {
        var data = staff.getPersistentDataContainer();
        String stored = data.get(spectateKey, PersistentDataType.STRING);
        if (stored == null) {
            Messages.send(staff, "<red>You are not spectating anyone.");
            return;
        }
        String[] parts = stored.split(";");
        var world = plugin.getServer().getWorld(parts[0]);
        if (world != null) {
            staff.teleport(new Location(world, Double.parseDouble(parts[1]), Double.parseDouble(parts[2]),
                    Double.parseDouble(parts[3]), Float.parseFloat(parts[4]), Float.parseFloat(parts[5])));
        }
        staff.setGameMode(GameMode.valueOf(parts[6]));
        data.remove(spectateKey);
        plugin.getServer().getOnlinePlayers().forEach(viewer -> viewer.showPlayer(plugin, staff));
        Messages.send(staff, "<green>Returned.");
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player joining = event.getPlayer();
        if (joining.getPersistentDataContainer().has(spectateKey)) {
            stopSpectating(joining);
        }
        // Keep spectating staff hidden from people who arrive later.
        for (Player staff : plugin.getServer().getOnlinePlayers()) {
            if (!staff.equals(joining) && staff.getPersistentDataContainer().has(spectateKey)
                    && !joining.hasPermission("core.sus.staff")) {
                joining.hidePlayer(plugin, staff);
            }
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        cooldowns.values().removeIf(until -> until < System.currentTimeMillis());
    }

    @Override
    protected boolean run(CommandSender sender, String command, String[] args) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return true;
        }
        if (command.equals("report")) {
            if (args.length == 0) {
                return false;
            }
            String reason = args.length == 1 ? null
                    : String.join(" ", java.util.Arrays.copyOfRange(args, 1, args.length));
            withPlayer(player, args[0], target -> {
                if (reason == null) {
                    if (target.uuid().equals(player.getUniqueId())) {
                        Messages.send(player, "<red>You cannot report yourself.");
                    } else {
                        plugin.menus().open(player, new ReportMenu(player, target));
                    }
                } else {
                    report(player, target, reason.length() > 100 ? reason.substring(0, 100) : reason);
                }
            });
            return true;
        }
        if (args.length == 0) {
            overview(player, 0);
        } else if (args.length == 1 && args[0].equalsIgnoreCase("stop")) {
            stopSpectating(player);
        } else if (args.length == 2 && args[0].equalsIgnoreCase("tp")) {
            withPlayer(player, args[1], target -> visit(player, target));
        } else if (args.length == 1) {
            withPlayer(player, args[0], target -> inspect(player, target));
        } else {
            return false;
        }
        return true;
    }

    @Override
    protected List<String> suggest(CommandSender sender, String command, String[] args) {
        if (args.length == 1) {
            return onlineNames(sender);
        }
        return command.equals("report") && args.length == 2
                ? REASONS.values().stream().map(reason -> reason.split("[/ ]")[0].toLowerCase(Locale.ROOT)).toList()
                : List.of();
    }
}
