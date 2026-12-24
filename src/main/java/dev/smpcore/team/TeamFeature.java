package dev.smpcore.team;

import dev.smpcore.menu.ConfirmMenu;
import dev.smpcore.Module;
import dev.smpcore.SMPCorePlugin;
import dev.smpcore.command.BaseCommand;
import dev.smpcore.database.DatabaseManager;
import dev.smpcore.database.TradeException;
import dev.smpcore.menu.Menu;
import dev.smpcore.player.PlayerDirectory.KnownPlayer;
import dev.smpcore.teleport.StoredLocation;
import dev.smpcore.util.Formats;
import dev.smpcore.util.Items;
import dev.smpcore.util.Messages;
import dev.smpcore.util.Text;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** /team and /tc. Every change is validated and written in a transaction before the cache is updated. */
public final class TeamFeature extends BaseCommand implements Module, Listener {

    private static final List<String> SUBCOMMANDS = List.of("create", "invite", "join", "leave", "kick", "promote",
            "demote", "disband", "sethome", "home", "bank", "deposit", "withdraw", "ff", "top", "chat");
    private static final long INVITE_MILLIS = 120_000;

    private record Membership(long teamId, Team.Rank rank) {
    }

    private final Map<Long, Team> teams = new HashMap<>();
    /** Also read by the chat thread, as is {@code chatMode}. */
    private final Map<UUID, Team> byMember = new ConcurrentHashMap<>();
    private final Map<UUID, Map<Long, Long>> invites = new HashMap<>();
    private final Set<UUID> chatMode = ConcurrentHashMap.newKeySet();

    public TeamFeature(SMPCorePlugin plugin) {
        super(plugin);
    }

    @Override
    public void enable() {
        register("team", "tc");
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        // Loaded before any player can act, so membership checks never see a half-filled cache.
        plugin.database().transaction(connection -> {
            try (PreparedStatement statement = DatabaseManager.prepare(connection, """
                    SELECT id, name, tag, bank_cents, friendly_fire, kills,
                           home_world, home_x, home_y, home_z, home_yaw, home_pitch FROM teams""");
                 ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    Team team = new Team(result.getLong(1), result.getString(2), result.getString(3));
                    team.bankCents = result.getLong(4);
                    team.friendlyFire = result.getInt(5) != 0;
                    team.kills = result.getLong(6);
                    team.home = result.getString(7) == null ? null : StoredLocation.read(result, 7);
                    teams.put(team.id(), team);
                }
            }
            try (PreparedStatement statement = DatabaseManager.prepare(connection,
                    "SELECT uuid, team_id, rank FROM team_members");
                 ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    Team team = teams.get(result.getLong(2));
                    if (team != null) {
                        UUID member = UUID.fromString(result.getString(1));
                        team.members().put(member, Team.Rank.valueOf(result.getString(3)));
                        byMember.put(member, team);
                    }
                }
            }
            return null;
        }).join();
    }

    public Team teamOf(UUID player) {
        return byMember.get(player);
    }

    public boolean sameTeam(UUID first, UUID second) {
        Team team = byMember.get(first);
        return team != null && team == byMember.get(second);
    }

    public boolean inChatMode(UUID player) {
        return chatMode.contains(player) && byMember.containsKey(player);
    }

    public void chat(Player sender, Component message) {
        Team team = byMember.get(sender.getUniqueId());
        if (team == null) {
            Messages.send(sender, "<red>You are not in a team.");
            return;
        }
        Component line = Text.mm("<aqua>[Team] <white><name><gray>: <aqua><message>",
                Messages.value("name", sender.getName()), Messages.component("message", message));
        for (UUID member : team.members().keySet()) {
            Player online = plugin.getServer().getPlayer(member);
            if (online != null && !plugin.social().isIgnoring(member, sender.getUniqueId())) {
                online.sendMessage(line);
            }
        }
        plugin.getServer().getConsoleSender().sendMessage(line);
    }

    private void announce(Team team, String message, net.kyori.adventure.text.minimessage.tag.resolver.TagResolver... resolvers) {
        for (UUID member : team.members().keySet()) {
            Player online = plugin.getServer().getPlayer(member);
            if (online != null) {
                Messages.send(online, message, resolvers);
            }
        }
    }

    private static Membership membership(Connection connection, UUID player) throws SQLException {
        try (PreparedStatement statement = DatabaseManager.prepare(connection,
                "SELECT team_id, rank FROM team_members WHERE uuid = ?", player.toString());
             ResultSet result = statement.executeQuery()) {
            return result.next() ? new Membership(result.getLong(1), Team.Rank.valueOf(result.getString(2))) : null;
        }
    }

    private static Membership require(Connection connection, UUID player, Team.Rank rank) throws SQLException {
        Membership membership = membership(connection, player);
        if (membership == null) {
            throw new TradeException("<red>You are not in a team.");
        }
        if (!membership.rank().atLeast(rank)) {
            throw new TradeException("<red>You need to be " + rank.name().toLowerCase(Locale.ROOT) + " or higher.");
        }
        return membership;
    }

    private <T> void transact(Player actor, DatabaseManager.SqlFunction<T> function,
                              java.util.function.Consumer<T> committed) {
        plugin.tasks().then(plugin.database().transaction(function), committed,
                failure -> Messages.error(actor, failure));
    }

    private int maxMembers() {
        return plugin.configs().main().getInt("team.max-members", 20);
    }

    private void create(Player player, String name, String tag) {
        var config = plugin.configs().main();
        int nameMin = config.getInt("team.name-min-length", 3);
        int nameMax = config.getInt("team.name-max-length", 16);
        int tagMin = config.getInt("team.tag-min-length", 2);
        int tagMax = config.getInt("team.tag-max-length", 5);
        if (!name.matches("[A-Za-z0-9_]{" + nameMin + "," + nameMax + "}")) {
            Messages.send(player, "<red>Names are " + nameMin + "-" + nameMax + " letters, numbers or _.");
            return;
        }
        if (!tag.matches("[A-Za-z0-9_]{" + tagMin + "," + tagMax + "}")) {
            Messages.send(player, "<red>Tags are " + tagMin + "-" + tagMax + " letters, numbers or _.");
            return;
        }
        UUID id = player.getUniqueId();
        transact(player, connection -> {
            if (membership(connection, id) != null) {
                throw new TradeException("<red>Leave your current team first.");
            }
            try (PreparedStatement statement = DatabaseManager.prepare(connection,
                    "SELECT 1 FROM teams WHERE name = ? OR tag = ?", name, tag);
                 ResultSet result = statement.executeQuery()) {
                if (result.next()) {
                    throw new TradeException("<red>That name or tag is taken.");
                }
            }
            DatabaseManager.execute(connection, "INSERT INTO teams (name, tag, created_at) VALUES (?, ?, ?)",
                    name, tag, System.currentTimeMillis());
            long teamId;
            try (PreparedStatement statement = DatabaseManager.prepare(connection, "SELECT last_insert_rowid()");
                 ResultSet result = statement.executeQuery()) {
                result.next();
                teamId = result.getLong(1);
            }
            DatabaseManager.execute(connection,
                    "INSERT INTO team_members (uuid, team_id, rank) VALUES (?, ?, 'LEADER')", id.toString(), teamId);
            return teamId;
        }, teamId -> {
            Team team = new Team(teamId, name, tag);
            team.members().put(id, Team.Rank.LEADER);
            teams.put(teamId, team);
            byMember.put(id, team);
            plugin.placeholders().reload(id);
            Messages.send(player, "<green>Team <name> created.", Messages.value("name", name));
        });
    }

    private void invite(Player player, Player target) {
        Team team = byMember.get(player.getUniqueId());
        if (team == null || !team.members().get(player.getUniqueId()).atLeast(Team.Rank.OFFICER)) {
            Messages.send(player, "<red>Only officers and the leader can invite.");
            return;
        }
        if (byMember.containsKey(target.getUniqueId())) {
            Messages.send(player, "<red>That player is already in a team.");
            return;
        }
        if (plugin.social().isIgnoring(target.getUniqueId(), player.getUniqueId())) {
            Messages.send(player, "<red>That player is not accepting your invitations.");
            return;
        }
        invites.computeIfAbsent(target.getUniqueId(), key -> new HashMap<>())
                .put(team.id(), System.currentTimeMillis() + INVITE_MILLIS);
        Messages.send(player, "<green>Invited <name>.", Messages.value("name", target.getName()));
        Messages.send(target, "<gray>You were invited to <aqua><team></aqua>. "
                        + "<click:run_command:'/team join " + team.name() + "'><green><bold>[Join]</bold></green></click>",
                Messages.value("team", team.name()));
    }

    private void join(Player player, String name) {
        Team team = teams.values().stream().filter(candidate -> candidate.name().equalsIgnoreCase(name))
                .findFirst().orElse(null);
        Map<Long, Long> mine = invites.getOrDefault(player.getUniqueId(), Map.of());
        if (team == null || mine.getOrDefault(team.id(), 0L) < System.currentTimeMillis()) {
            Messages.send(player, "<red>You have no invitation from that team.");
            return;
        }
        UUID id = player.getUniqueId();
        int max = maxMembers();
        transact(player, connection -> {
            if (membership(connection, id) != null) {
                throw new TradeException("<red>Leave your current team first.");
            }
            try (PreparedStatement statement = DatabaseManager.prepare(connection,
                    "SELECT COUNT(*), (SELECT COUNT(*) FROM teams WHERE id = ?) FROM team_members WHERE team_id = ?",
                    team.id(), team.id());
                 ResultSet result = statement.executeQuery()) {
                result.next();
                if (result.getInt(2) == 0) {
                    throw new TradeException("<red>That team no longer exists.");
                }
                if (result.getInt(1) >= max) {
                    throw new TradeException("<red>That team is full.");
                }
            }
            DatabaseManager.execute(connection,
                    "INSERT INTO team_members (uuid, team_id, rank) VALUES (?, ?, 'MEMBER')", id.toString(), team.id());
            return null;
        }, ignored -> {
            invites.remove(id);
            team.members().put(id, Team.Rank.MEMBER);
            byMember.put(id, team);
            plugin.placeholders().reload(id);
            announce(team, "<aqua><name> joined the team.", Messages.value("name", player.getName()));
        });
    }

    private void leave(Player player) {
        UUID id = player.getUniqueId();
        transact(player, connection -> {
            Membership membership = require(connection, id, Team.Rank.MEMBER);
            if (membership.rank() == Team.Rank.LEADER) {
                throw new TradeException("<red>The leader cannot leave. Use /team disband, or promote an officer first.");
            }
            DatabaseManager.execute(connection, "DELETE FROM team_members WHERE uuid = ?", id.toString());
            return membership.teamId();
        }, teamId -> {
            Team team = remove(id);
            Messages.send(player, "<yellow>You left the team.");
            if (team != null) {
                announce(team, "<gray><name> left the team.", Messages.value("name", player.getName()));
            }
        });
    }

    private Team remove(UUID member) {
        Team team = byMember.remove(member);
        if (team != null) {
            team.members().remove(member);
        }
        chatMode.remove(member);
        plugin.placeholders().reload(member);
        return team;
    }

    private void kick(Player player, KnownPlayer target) {
        UUID id = player.getUniqueId();
        transact(player, connection -> {
            Membership actor = require(connection, id, Team.Rank.OFFICER);
            Membership other = membership(connection, target.uuid());
            if (other == null || other.teamId() != actor.teamId()) {
                throw new TradeException("<red>That player is not in your team.");
            }
            if (other.rank().atLeast(actor.rank())) {
                throw new TradeException("<red>You can only kick members below your rank.");
            }
            DatabaseManager.execute(connection, "DELETE FROM team_members WHERE uuid = ?", target.uuid().toString());
            return null;
        }, ignored -> {
            Team team = remove(target.uuid());
            if (team != null) {
                announce(team, "<gray><name> was kicked from the team.", Messages.value("name", target.name()));
            }
            Player online = plugin.getServer().getPlayer(target.uuid());
            if (online != null) {
                Messages.send(online, "<red>You were kicked from your team.");
            }
        });
    }

    /** Promoting an officer hands over leadership. */
    private void changeRank(Player player, KnownPlayer target, boolean promote) {
        UUID id = player.getUniqueId();
        transact(player, connection -> {
            Membership actor = require(connection, id, Team.Rank.LEADER);
            Membership other = membership(connection, target.uuid());
            if (other == null || other.teamId() != actor.teamId() || target.uuid().equals(id)) {
                throw new TradeException("<red>That player is not another member of your team.");
            }
            Team.Rank next;
            if (promote) {
                next = other.rank() == Team.Rank.MEMBER ? Team.Rank.OFFICER : Team.Rank.LEADER;
            } else if (other.rank() == Team.Rank.OFFICER) {
                next = Team.Rank.MEMBER;
            } else {
                throw new TradeException("<red>That player is already a member.");
            }
            DatabaseManager.execute(connection, "UPDATE team_members SET rank = ? WHERE uuid = ?",
                    next.name(), target.uuid().toString());
            if (next == Team.Rank.LEADER) {
                DatabaseManager.execute(connection, "UPDATE team_members SET rank = 'OFFICER' WHERE uuid = ?",
                        id.toString());
            }
            return next;
        }, next -> {
            Team team = byMember.get(id);
            if (team == null) {
                return;
            }
            team.members().put(target.uuid(), next);
            if (next == Team.Rank.LEADER) {
                team.members().put(id, Team.Rank.OFFICER);
            }
            announce(team, "<aqua><name> is now " + next.name().toLowerCase(Locale.ROOT) + ".",
                    Messages.value("name", target.name()));
        });
    }

    private void disband(Player player) {
        UUID id = player.getUniqueId();
        plugin.tasks().then(plugin.economy().execute(ledger -> {
            Membership actor = require(ledger.connection(), id, Team.Rank.LEADER);
            long bank;
            try (PreparedStatement statement = DatabaseManager.prepare(ledger.connection(),
                    "SELECT bank_cents FROM teams WHERE id = ?", actor.teamId());
                 ResultSet result = statement.executeQuery()) {
                bank = result.next() ? result.getLong(1) : 0;
            }
            // The bank goes back to the leader, atomically with the deletion.
            ledger.refund(id, bank);
            DatabaseManager.execute(ledger.connection(), "DELETE FROM team_members WHERE team_id = ?", actor.teamId());
            DatabaseManager.execute(ledger.connection(), "DELETE FROM teams WHERE id = ?", actor.teamId());
            return actor.teamId();
        }), teamId -> {
            Team team = teams.remove(teamId);
            if (team != null) {
                announce(team, "<red>Your team was disbanded.");
                for (UUID member : List.copyOf(team.members().keySet())) {
                    remove(member);
                }
            }
        }, failure -> Messages.error(player, failure));
    }

    private void setHome(Player player) {
        UUID id = player.getUniqueId();
        StoredLocation here = StoredLocation.of(player.getLocation());
        transact(player, connection -> {
            Membership actor = require(connection, id, Team.Rank.OFFICER);
            DatabaseManager.execute(connection, """
                    UPDATE teams SET home_world = ?, home_x = ?, home_y = ?, home_z = ?, home_yaw = ?, home_pitch = ?
                    WHERE id = ?""", here.world(), here.x(), here.y(), here.z(), here.yaw(), here.pitch(),
                    actor.teamId());
            return actor.teamId();
        }, teamId -> {
            Team team = teams.get(teamId);
            if (team != null) {
                team.home = here;
                announce(team, "<aqua>The team home was moved.");
            }
        });
    }

    private void home(Player player) {
        Team team = byMember.get(player.getUniqueId());
        if (team == null || team.home == null) {
            Messages.send(player, "<red>Your team has no home.");
            return;
        }
        long teamId = team.id();
        plugin.teleports().teleport(player, "team-home", () -> {
            // Re-checked after the warmup in case the player was removed meanwhile.
            Team current = byMember.get(player.getUniqueId());
            return current == null || current.id() != teamId || current.home == null
                    ? null : current.home.toLocation();
        });
    }

    private void toggleFriendlyFire(Player player, Runnable done) {
        UUID id = player.getUniqueId();
        transact(player, connection -> {
            Membership actor = require(connection, id, Team.Rank.OFFICER);
            DatabaseManager.execute(connection,
                    "UPDATE teams SET friendly_fire = 1 - friendly_fire WHERE id = ?", actor.teamId());
            return actor.teamId();
        }, teamId -> {
            Team team = teams.get(teamId);
            if (team != null) {
                team.friendlyFire = !team.friendlyFire;
                announce(team, "<gray>Friendly fire: " + (team.friendlyFire ? "<red>ON" : "<green>OFF"));
                done.run();
            }
        });
    }

    private void bank(Player player, String input, boolean deposit) {
        OptionalLong amount = Formats.parseCents(input);
        if (amount.isEmpty() || amount.getAsLong() <= 0) {
            Messages.send(player, "<red>Enter a positive amount.");
            return;
        }
        long cents = amount.getAsLong();
        UUID id = player.getUniqueId();
        long max = plugin.economy().maxCents();
        plugin.tasks().then(plugin.economy().execute(ledger -> {
            Membership actor = require(ledger.connection(), id, Team.Rank.OFFICER);
            if (deposit) {
                ledger.withdraw(id, cents);
                if (DatabaseManager.execute(ledger.connection(),
                        "UPDATE teams SET bank_cents = bank_cents + ? WHERE id = ? AND bank_cents <= ?",
                        cents, actor.teamId(), max - cents) == 0) {
                    throw new TradeException("<red>The team bank cannot hold that much.");
                }
            } else {
                if (DatabaseManager.execute(ledger.connection(),
                        "UPDATE teams SET bank_cents = bank_cents - ? WHERE id = ? AND bank_cents >= ?",
                        cents, actor.teamId(), cents) == 0) {
                    throw new TradeException("<red>The team bank does not have that much.");
                }
                ledger.deposit(id, cents);
            }
            return actor.teamId();
        }), teamId -> {
            Team team = teams.get(teamId);
            if (team != null) {
                team.bankCents += deposit ? cents : -cents;
                team.members().keySet().forEach(plugin.placeholders()::reload);
                announce(team, "<gray><name> " + (deposit ? "deposited" : "withdrew") + " <green><amount></green>.",
                        Messages.value("name", player.getName()), Messages.money("amount", cents));
            }
        }, failure -> Messages.error(player, failure));
    }

    private void showBank(Player player) {
        Team team = byMember.get(player.getUniqueId());
        if (team == null) {
            Messages.send(player, "<red>You are not in a team.");
        } else {
            Messages.send(player, "<gray>Team bank: <green><amount>", Messages.money("amount", team.bankCents));
        }
    }

    private void top(CommandSender sender) {
        Messages.send(sender, "<gold><bold>Top teams by kills");
        rank(sender, Comparator.comparingLong(Team::kills), team -> Formats.number(team.kills()) + " kills");
        Messages.send(sender, "<gold><bold>Top teams by bank");
        rank(sender, Comparator.comparingLong(Team::bankCents), team -> Formats.money(team.bankCents()));
    }

    private void rank(CommandSender sender, Comparator<Team> order, java.util.function.Function<Team, String> value) {
        List<Team> sorted = teams.values().stream().sorted(order.reversed()).limit(10).toList();
        for (int i = 0; i < sorted.size(); i++) {
            Messages.send(sender, "<gray>" + (i + 1) + ". <aqua><team></aqua> <dark_gray>- <white>"
                    + value.apply(sorted.get(i)), Messages.value("team", sorted.get(i).name()));
        }
    }

    private void menu(Player player) {
        Team team = byMember.get(player.getUniqueId());
        if (team == null) {
            Messages.send(player, "<gray>You are not in a team. <yellow>/team create <white>\\<name> \\<tag></white> "
                    + "<gray>or <yellow>/team join <white>\\<name></white>.");
            return;
        }
        Set<UUID> ids = Set.copyOf(team.members().keySet());
        transact(player, connection -> {
            Map<UUID, String> names = new HashMap<>();
            for (UUID member : ids) {
                try (PreparedStatement statement = DatabaseManager.prepare(connection,
                        "SELECT name FROM players WHERE uuid = ?", member.toString());
                     ResultSet result = statement.executeQuery()) {
                    names.put(member, result.next() ? result.getString(1) : "Unknown");
                }
            }
            return names;
        }, names -> {
            Team current = byMember.get(player.getUniqueId());
            if (current != null) {
                plugin.menus().open(player, new TeamMenu(player, current, names));
            }
        });
    }

    private final class MemberMenu extends Menu {

        MemberMenu(Player viewer, KnownPlayer target) {
            super(3, Text.mm("<dark_aqua>Manage " + target.name()));
            button(10, Items.icon(Material.EMERALD, "<green>Promote"), click -> {
                viewer.closeInventory();
                changeRank(viewer, target, true);
            });
            button(12, Items.icon(Material.REDSTONE, "<yellow>Demote"), click -> {
                viewer.closeInventory();
                changeRank(viewer, target, false);
            });
            button(14, Items.icon(Material.BARRIER, "<red>Kick from team"), click ->
                    plugin.menus().open(viewer, new ConfirmMenu("<dark_red>Kick " + target.name() + "?",
                            Items.head(target.uuid(), target.name(), Items.line("<white>" + target.name()), List.of()),
                            "<red><bold>Kick", () -> {
                                viewer.closeInventory();
                                kick(viewer, target);
                            }, () -> menu(viewer))));
            button(16, Items.icon(Material.ARROW, "<gray>Back"), click -> menu(viewer));
        }
    }

    private final class TeamMenu extends Menu {

        TeamMenu(Player viewer, Team team, Map<UUID, String> names) {
            super(6, Text.mm("<dark_aqua>Team " + team.name() + " [" + team.tag() + "]"));
            List<Map.Entry<UUID, Team.Rank>> members = new ArrayList<>(team.members().entrySet());
            members.sort(Map.Entry.comparingByValue());
            boolean leader = team.members().get(viewer.getUniqueId()) == Team.Rank.LEADER;
            for (int i = 0; i < Math.min(45, members.size()); i++) {
                UUID id = members.get(i).getKey();
                String name = names.getOrDefault(id, "Unknown");
                List<Component> lore = new ArrayList<>();
                lore.add(Items.line("<gray>Rank: <yellow>" + members.get(i).getValue().name()));
                lore.add(Items.line(plugin.getServer().getPlayer(id) != null ? "<green>Online" : "<red>Offline"));
                boolean manageable = leader && !id.equals(viewer.getUniqueId());
                if (manageable) {
                    lore.add(Items.line("<yellow>Click to manage"));
                }
                button(i, Items.head(id, name, Items.line("<white>" + name), lore), click -> {
                    if (manageable) {
                        plugin.menus().open(viewer, new MemberMenu(viewer, new KnownPlayer(id, name)));
                    }
                });
            }
            button(46, Items.icon(Material.GOLD_INGOT, "<gold>Team Bank",
                    "<green>" + Formats.money(team.bankCents), "<gray>/team deposit, /team withdraw"), null);
            button(48, Items.icon(Material.RED_BED, "<aqua>Team Home",
                    team.home == null ? "<gray>Not set" : "<yellow>Click to teleport"), click -> {
                viewer.closeInventory();
                home(viewer);
            });
            button(50, Items.icon(Material.IRON_SWORD, "<yellow>Friendly Fire",
                    team.friendlyFire ? "<red>ON" : "<green>OFF", "<gray>Officers can toggle"),
                    click -> toggleFriendlyFire(viewer, () -> menu(viewer)));
            button(52, Items.icon(Material.OAK_SIGN, "<gold>Leaderboard",
                    "<gray>Team kills: <white>" + Formats.number(team.kills), "<yellow>Click to see the top teams"),
                    click -> {
                        viewer.closeInventory();
                        top(viewer);
                    });
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(PlayerDeathEvent event) {
        Player killer = event.getPlayer().getKiller();
        if (killer == null || killer.equals(event.getPlayer())) {
            return;
        }
        Team team = byMember.get(killer.getUniqueId());
        if (team != null && team != byMember.get(event.getPlayer().getUniqueId())) {
            team.kills++;
            plugin.database().update("UPDATE teams SET kills = kills + 1 WHERE id = ?", team.id());
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        chatMode.remove(event.getPlayer().getUniqueId());
    }

    @Override
    protected boolean run(CommandSender sender, String command, String[] args) {
        if (command.equals("team") && args.length == 1 && args[0].equalsIgnoreCase("top")) {
            top(sender);
            return true;
        }
        Player player = requirePlayer(sender);
        if (player == null) {
            return true;
        }
        if (command.equals("tc")) {
            if (args.length == 0) {
                return false;
            }
            chat(player, Component.text(String.join(" ", args)));
            return true;
        }
        if (args.length == 0) {
            menu(player);
            return true;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        String first = args.length > 1 ? args[1] : null;
        switch (sub) {
            case "create" -> {
                if (args.length != 3) {
                    Messages.send(player, "<red>Usage: /team create \\<name> \\<tag>");
                } else {
                    create(player, args[1], args[2]);
                }
            }
            case "invite" -> {
                Player target = first == null ? null : plugin.getServer().getPlayerExact(first);
                if (target == null) {
                    Messages.send(player, "<red>That player is not online.");
                } else {
                    invite(player, target);
                }
            }
            case "join" -> {
                if (first == null) {
                    return false;
                }
                join(player, first);
            }
            case "leave" -> leave(player);
            case "kick", "promote", "demote" -> {
                if (first == null) {
                    return false;
                }
                withPlayer(player, first, target -> {
                    if (sub.equals("kick")) {
                        kick(player, target);
                    } else {
                        changeRank(player, target, sub.equals("promote"));
                    }
                });
            }
            case "disband" -> {
                if (first == null || !first.equalsIgnoreCase("confirm")) {
                    Messages.send(player, "<yellow>This cannot be undone. Type <red>/team disband confirm</red>.");
                } else {
                    disband(player);
                }
            }
            case "sethome" -> setHome(player);
            case "home" -> home(player);
            case "bank" -> showBank(player);
            case "deposit", "withdraw" -> {
                if (first == null) {
                    return false;
                }
                bank(player, first, sub.equals("deposit"));
            }
            case "ff" -> toggleFriendlyFire(player, () -> {
            });
            case "chat" -> {
                if (args.length > 1) {
                    chat(player, Component.text(String.join(" ", Arrays.copyOfRange(args, 1, args.length))));
                } else if (byMember.containsKey(player.getUniqueId())) {
                    boolean on = chatMode.add(player.getUniqueId());
                    if (!on) {
                        chatMode.remove(player.getUniqueId());
                    }
                    Messages.send(player, "<gray>Team chat: " + (on ? "<green>ON" : "<red>OFF"));
                } else {
                    Messages.send(player, "<red>You are not in a team.");
                }
            }
            default -> {
                return false;
            }
        }
        return true;
    }

    @Override
    protected List<String> suggest(CommandSender sender, String command, String[] args) {
        if (!command.equals("team")) {
            return List.of();
        }
        if (args.length == 1) {
            return SUBCOMMANDS;
        }
        return args.length == 2 && List.of("invite", "kick", "promote", "demote")
                .contains(args[0].toLowerCase(Locale.ROOT)) ? onlineNames(sender) : List.of();
    }
}
