package dev.smpcore.bounty;

import dev.smpcore.Module;
import dev.smpcore.SMPCorePlugin;
import dev.smpcore.command.BaseCommand;
import dev.smpcore.database.DatabaseManager;
import dev.smpcore.database.TradeException;
import dev.smpcore.economy.Ledger;
import dev.smpcore.economy.Stat;
import dev.smpcore.menu.Menu;
import dev.smpcore.player.PlayerDirectory.KnownPlayer;
import dev.smpcore.setting.Setting;
import dev.smpcore.social.SocialService;
import dev.smpcore.util.Formats;
import dev.smpcore.util.Items;
import dev.smpcore.util.Messages;
import dev.smpcore.util.Text;
import net.kyori.adventure.text.Component;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.OptionalLong;
import java.util.UUID;

/** /bounty, /bountyadmin and payouts on PvP kills. */
public final class BountyFeature extends BaseCommand implements Module, Listener {

    private static final int PER_PAGE = 45;
    private static final int SHOWN_CONTRIBUTORS = 5;

    private record Contribution(String name, long cents) {
    }

    private record Bounty(UUID target, String name, long totalCents, List<Contribution> contributors) {
    }

    /** Either {@code paidCents} is positive or {@code blocked} says why the claim was refused. */
    private record Claim(long paidCents, String blocked) {
    }

    public BountyFeature(SMPCorePlugin plugin) {
        super(plugin);
    }

    @Override
    public void enable() {
        register("bounty", "bountyadmin");
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    @Override
    protected boolean run(CommandSender sender, String command, String[] args) {
        if (command.equals("bountyadmin")) {
            if (args.length != 2 || !args[0].equalsIgnoreCase("clear")) {
                return false;
            }
            withPlayer(sender, args[1], target -> clear(sender, target));
            return true;
        }
        if (args.length == 0) {
            Player player = requirePlayer(sender);
            if (player != null) {
                board(player, 0);
            }
            return true;
        }
        String action = args[0].toLowerCase(Locale.ROOT);
        if (action.equals("check") && args.length == 2) {
            withPlayer(sender, args[1], target -> check(sender, target));
            return true;
        }
        if ((action.equals("add") || action.equals("set")) && args.length == 3) {
            Player player = requirePlayer(sender);
            if (player == null) {
                return true;
            }
            long minimum = Formats.toCents(plugin.configs().main().getDouble("bounty.minimum", 500));
            OptionalLong amount = Formats.parseCents(args[2]);
            if (amount.isEmpty() || amount.getAsLong() < minimum) {
                Messages.send(player, "<red>The smallest bounty is <amount>.", Messages.money("amount", minimum));
                return true;
            }
            withPlayer(player, args[1], target -> place(player, target, amount.getAsLong()));
            return true;
        }
        return false;
    }

    private void place(Player sender, KnownPlayer target, long cents) {
        UUID id = sender.getUniqueId();
        if (target.uuid().equals(id)) {
            Messages.send(sender, "<red>You cannot put a bounty on yourself.");
            return;
        }
        String senderName = sender.getName();
        plugin.tasks().then(plugin.economy().execute(ledger -> {
            Connection connection = ledger.connection();
            if (SocialService.storedIgnore(connection, target.uuid(), id)) {
                throw new TradeException("<red>You cannot place a bounty on that player.");
            }
            ledger.withdraw(id, cents);
            DatabaseManager.execute(connection, """
                    INSERT INTO bounties (target_uuid, total_cents, updated_at) VALUES (?, ?, ?)
                    ON CONFLICT(target_uuid) DO UPDATE SET total_cents = total_cents + excluded.total_cents,
                        updated_at = excluded.updated_at""",
                    target.uuid().toString(), cents, System.currentTimeMillis());
            DatabaseManager.execute(connection, """
                    INSERT INTO bounty_contributions (target_uuid, contributor_uuid, amount_cents, contributor_ip_hash)
                    VALUES (?, ?, ?, (SELECT ip_hash FROM players WHERE uuid = ?))
                    ON CONFLICT(target_uuid, contributor_uuid) DO UPDATE SET
                        amount_cents = amount_cents + excluded.amount_cents,
                        contributor_ip_hash = excluded.contributor_ip_hash""",
                    target.uuid().toString(), id.toString(), cents, id.toString());
            return total(connection, target.uuid());
        }), total -> {
            plugin.placeholders().reload(target.uuid());
            alert(Text.mm("<red><bold>BOUNTY</bold> <yellow><name></yellow> <gray>added <green><amount></green> "
                            + "on <yellow><target></yellow> <gray>(total <green><total></green>)",
                    Messages.value("name", senderName), Messages.money("amount", cents),
                    Messages.value("target", target.name()), Messages.money("total", total)));
        }, failure -> Messages.error(sender, failure));
    }

    private static long total(Connection connection, UUID target) throws SQLException {
        try (PreparedStatement statement = DatabaseManager.prepare(connection,
                "SELECT total_cents FROM bounties WHERE target_uuid = ?", target.toString());
             ResultSet result = statement.executeQuery()) {
            return result.next() ? result.getLong(1) : 0;
        }
    }

    private void alert(Component message) {
        for (Player viewer : plugin.getServer().getOnlinePlayers()) {
            if (plugin.settings().enabled(viewer.getUniqueId(), Setting.BOUNTY_ALERTS)) {
                viewer.sendMessage(message);
            }
        }
        plugin.getServer().getConsoleSender().sendMessage(message);
    }

    private void check(CommandSender sender, KnownPlayer target) {
        plugin.tasks().then(plugin.database().transaction(connection -> total(connection, target.uuid())), total -> {
            if (total == 0) {
                Messages.send(sender, "<gray><name> has no bounty.", Messages.value("name", target.name()));
            } else {
                Messages.send(sender, "<gray>Bounty on <name>: <green><amount>",
                        Messages.value("name", target.name()), Messages.money("amount", total));
            }
        }, failure -> Messages.error(sender, failure));
    }

    private void clear(CommandSender sender, KnownPlayer target) {
        plugin.tasks().then(plugin.economy().execute(ledger -> {
            long total = total(ledger.connection(), target.uuid());
            if (total == 0) {
                throw new TradeException("<red>That player has no bounty.");
            }
            refundContributors(ledger, target.uuid());
            DatabaseManager.execute(ledger.connection(), "DELETE FROM bounties WHERE target_uuid = ?",
                    target.uuid().toString());
            return total;
        }), total -> {
            plugin.placeholders().reload(target.uuid());
            Messages.send(sender, "<green>Cleared the bounty on <name> and refunded <amount>.",
                    Messages.value("name", target.name()), Messages.money("amount", total));
        }, failure -> Messages.error(sender, failure));
    }

    private static void refundContributors(Ledger ledger, UUID target) throws SQLException {
        try (PreparedStatement statement = DatabaseManager.prepare(ledger.connection(),
                "SELECT contributor_uuid, amount_cents FROM bounty_contributions WHERE target_uuid = ?",
                target.toString());
             ResultSet result = statement.executeQuery()) {
            while (result.next()) {
                ledger.refund(UUID.fromString(result.getString(1)), result.getLong(2));
            }
        }
    }

    private void board(Player player, int page) {
        plugin.tasks().then(plugin.database().transaction(connection -> {
            List<Bounty> bounties = new ArrayList<>();
            try (PreparedStatement statement = DatabaseManager.prepare(connection, """
                    SELECT b.target_uuid, COALESCE(p.name, 'Unknown'), b.total_cents FROM bounties b
                    LEFT JOIN players p ON p.uuid = b.target_uuid
                    ORDER BY b.total_cents DESC, b.target_uuid LIMIT ? OFFSET ?""",
                    PER_PAGE + 1, page * PER_PAGE);
                 ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    UUID target = UUID.fromString(result.getString(1));
                    bounties.add(new Bounty(target, result.getString(2), result.getLong(3),
                            contributors(connection, target)));
                }
            }
            return bounties;
        }), bounties -> plugin.menus().open(player, new BoardMenu(player, page, bounties)),
                failure -> Messages.error(player, failure));
    }

    private static List<Contribution> contributors(Connection connection, UUID target) throws SQLException {
        List<Contribution> contributors = new ArrayList<>();
        try (PreparedStatement statement = DatabaseManager.prepare(connection, """
                SELECT COALESCE(p.name, 'Unknown'), c.amount_cents FROM bounty_contributions c
                LEFT JOIN players p ON p.uuid = c.contributor_uuid
                WHERE c.target_uuid = ? ORDER BY c.amount_cents DESC""", target.toString());
             ResultSet result = statement.executeQuery()) {
            while (result.next()) {
                contributors.add(new Contribution(result.getString(1), result.getLong(2)));
            }
        }
        return contributors;
    }

    private final class BoardMenu extends Menu {

        BoardMenu(Player player, int page, List<Bounty> bounties) {
            super(6, Text.mm("<dark_red>Bounty Board"));
            for (int i = 0; i < Math.min(PER_PAGE, bounties.size()); i++) {
                Bounty bounty = bounties.get(i);
                List<Component> lore = new ArrayList<>();
                lore.add(Items.line("<gray>Reward: <green>" + Formats.money(bounty.totalCents())));
                lore.add(Items.line("<gray>Contributors:"));
                bounty.contributors().stream().limit(SHOWN_CONTRIBUTORS).forEach(contribution -> lore.add(
                        Items.line("<dark_gray>- <white>" + contribution.name() + " <green>"
                                + Formats.money(contribution.cents()))));
                if (bounty.contributors().size() > SHOWN_CONTRIBUTORS) {
                    lore.add(Items.line("<dark_gray>...and "
                            + (bounty.contributors().size() - SHOWN_CONTRIBUTORS) + " more"));
                }
                button(i, Items.head(bounty.target(), bounty.name(), Items.line("<red>" + bounty.name()), lore), null);
            }
            pageButtons(page, bounties.size() > PER_PAGE, next -> board(player, next));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(PlayerDeathEvent event) {
        Player victim = event.getPlayer();
        Player killer = victim.getKiller();
        if (killer != null && !killer.equals(victim)) {
            claim(killer, victim);
        }
    }

    /** Pays the bounty on the victim to the killer, unless an anti-farming rule applies. */
    public void claim(Player killer, Player victim) {
        UUID killerId = killer.getUniqueId();
        UUID victimId = victim.getUniqueId();
        String killerName = killer.getName();
        String victimName = victim.getName();
        boolean blockFriends = plugin.configs().main().getBoolean("bounty.anti-abuse.block-friends", true);
        boolean blockTeam = plugin.configs().main().getBoolean("bounty.anti-abuse.block-team-members", true);
        boolean blockIp = plugin.configs().main().getBoolean("bounty.anti-abuse.block-same-ip", true);
        long cooldown = plugin.configs().main().getLong("bounty.anti-abuse.claim-cooldown-minutes", 60) * 60_000L;

        plugin.tasks().then(plugin.economy().execute(ledger -> {
            Connection connection = ledger.connection();
            long total = total(connection, victimId);
            if (total == 0) {
                return new Claim(0, null);
            }
            if (blockFriends && SocialService.storedFriends(connection, killerId, victimId)) {
                return new Claim(0, "you are friends");
            }
            if (blockTeam && exists(connection, """
                    SELECT 1 FROM team_members a JOIN team_members b ON a.team_id = b.team_id
                    WHERE a.uuid = ? AND b.uuid = ?""", killerId.toString(), victimId.toString())) {
                return new Claim(0, "you are in the same team");
            }
            if (blockIp && exists(connection, """
                    SELECT 1 FROM players a JOIN players b ON a.ip_hash = b.ip_hash
                    WHERE a.uuid = ? AND b.uuid = ?""", killerId.toString(), victimId.toString())) {
                return new Claim(0, "you share a network");
            }
            long now = System.currentTimeMillis();
            if (exists(connection, """
                    SELECT 1 FROM bounty_claims WHERE killer_uuid = ? AND target_uuid = ? AND claimed_at > ?""",
                    killerId.toString(), victimId.toString(), now - cooldown)) {
                return new Claim(0, "you claimed this player too recently");
            }
            DatabaseManager.execute(connection, "DELETE FROM bounties WHERE target_uuid = ?", victimId.toString());
            DatabaseManager.execute(connection,
                    "INSERT INTO bounty_claims (killer_uuid, target_uuid, amount_cents, claimed_at) VALUES (?, ?, ?, ?)",
                    killerId.toString(), victimId.toString(), total, now);
            ledger.deposit(killerId, total);
            ledger.stat(killerId, Stat.BOUNTIES_CLAIMED, 1);
            return new Claim(total, null);
        }), claim -> {
            if (claim.blocked() != null) {
                Messages.send(killer, "<red>Bounty not paid: " + claim.blocked() + ".");
            } else if (claim.paidCents() > 0) {
                plugin.placeholders().reload(victimId);
                plugin.getServer().broadcast(Text.mm("<red><bold>BOUNTY</bold> <yellow><killer></yellow> "
                                + "<gray>claimed <green><amount></green> for killing <yellow><victim></yellow>!",
                        Messages.value("killer", killerName), Messages.money("amount", claim.paidCents()),
                        Messages.value("victim", victimName)));
            }
        });
    }

    private static boolean exists(Connection connection, String sql, Object... parameters) throws SQLException {
        try (PreparedStatement statement = DatabaseManager.prepare(connection, sql, parameters);
             ResultSet result = statement.executeQuery()) {
            return result.next();
        }
    }

    @Override
    protected List<String> suggest(CommandSender sender, String command, String[] args) {
        if (args.length == 1) {
            return command.equals("bounty") ? List.of("add", "set", "check") : List.of("clear");
        }
        return args.length == 2 ? onlineNames(sender) : List.of();
    }
}
