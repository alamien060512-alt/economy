package dev.smpcore.social;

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
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** /stat: a read-only profile of any player who has joined. */
public final class StatFeature extends BaseCommand implements Module {

    private record Profile(long money, long shards, String team, long kills, long deaths, long claimed,
                           long playtime, long friends, long followers, long following,
                           long sales, long purchases, long earned, long spent, long listings, long orders) {
    }

    public StatFeature(SMPCorePlugin plugin) {
        super(plugin);
    }

    @Override
    public void enable() {
        register("stat");
    }

    private static long number(Connection connection, String sql, Object... parameters) throws SQLException {
        try (PreparedStatement statement = DatabaseManager.prepare(connection, sql, parameters);
             ResultSet result = statement.executeQuery()) {
            return result.next() ? result.getLong(1) : 0;
        }
    }

    private static Profile load(Connection connection, UUID player) throws SQLException {
        String id = player.toString();
        String team = "None";
        try (PreparedStatement statement = DatabaseManager.prepare(connection,
                "SELECT t.name FROM team_members m JOIN teams t ON t.id = m.team_id WHERE m.uuid = ?", id);
             ResultSet result = statement.executeQuery()) {
            if (result.next()) {
                team = result.getString(1);
            }
        }
        return new Profile(
                number(connection, "SELECT money_cents FROM balances WHERE uuid = ?", id),
                number(connection, "SELECT shards FROM balances WHERE uuid = ?", id),
                team,
                number(connection, "SELECT kills FROM stats WHERE uuid = ?", id),
                number(connection, "SELECT deaths FROM stats WHERE uuid = ?", id),
                number(connection, "SELECT bounties_claimed FROM stats WHERE uuid = ?", id),
                number(connection, "SELECT playtime_seconds FROM stats WHERE uuid = ?", id),
                number(connection, """
                        SELECT COUNT(*) FROM follows a JOIN follows b
                        ON b.follower_uuid = a.target_uuid AND b.target_uuid = a.follower_uuid
                        WHERE a.follower_uuid = ?""", id),
                number(connection, "SELECT COUNT(*) FROM follows WHERE target_uuid = ?", id),
                number(connection, "SELECT COUNT(*) FROM follows WHERE follower_uuid = ?", id),
                number(connection, "SELECT market_sales FROM stats WHERE uuid = ?", id),
                number(connection, "SELECT market_purchases FROM stats WHERE uuid = ?", id),
                number(connection, "SELECT money_earned_cents FROM stats WHERE uuid = ?", id),
                number(connection, "SELECT money_spent_cents FROM stats WHERE uuid = ?", id),
                number(connection, "SELECT COUNT(*) FROM auction_listings WHERE seller_uuid = ?", id),
                number(connection, "SELECT COUNT(*) FROM buy_orders WHERE buyer_uuid = ?", id));
    }

    private void show(Player viewer, KnownPlayer target) {
        plugin.tasks().then(plugin.database().transaction(connection -> load(connection, target.uuid())),
                profile -> plugin.menus().open(viewer, new StatMenu(target, profile)),
                failure -> Messages.error(viewer, failure));
    }

    private final class StatMenu extends Menu {

        StatMenu(KnownPlayer target, Profile profile) {
            super(3, Text.mm("<dark_aqua>Stats of " + target.name()));
            button(4, Items.head(target.uuid(), target.name(), Items.line("<white>" + target.name()), List.of(
                    Items.line(plugin.getServer().getPlayer(target.uuid()) != null
                            ? "<green>Online" : "<gray>Offline"))), null);
            button(10, Items.icon(Material.EMERALD, "<green>Money", "<white>" + Formats.money(profile.money())), null);
            button(11, Items.icon(Material.AMETHYST_SHARD, "<light_purple>Shards",
                    "<white>" + Formats.number(profile.shards())), null);
            button(12, Items.icon(Material.SHIELD, "<aqua>Team", "<white>" + profile.team()), null);
            button(13, Items.icon(Material.DIAMOND_SWORD, "<red>Combat",
                    "<gray>Kills: <white>" + Formats.number(profile.kills()),
                    "<gray>Deaths: <white>" + Formats.number(profile.deaths()),
                    "<gray>K/D: <white>" + String.format(Locale.US, "%.2f",
                            (double) profile.kills() / Math.max(1, profile.deaths())),
                    "<gray>Bounties claimed: <white>" + Formats.number(profile.claimed())), null);
            button(14, Items.icon(Material.CLOCK, "<yellow>Playtime",
                    "<white>" + Formats.duration(profile.playtime())), null);
            button(15, Items.icon(Material.PLAYER_HEAD, "<light_purple>Social",
                    "<gray>Friends: <white>" + profile.friends(),
                    "<gray>Followers: <white>" + profile.followers(),
                    "<gray>Following: <white>" + profile.following()), null);
            button(16, Items.icon(Material.CHEST, "<gold>Market",
                    "<gray>Sales: <white>" + Formats.number(profile.sales()),
                    "<gray>Purchases: <white>" + Formats.number(profile.purchases()),
                    "<gray>Total earned: <green>" + Formats.money(profile.earned()),
                    "<gray>Total spent: <red>" + Formats.money(profile.spent()),
                    "<gray>Auctions listed: <white>" + profile.listings(),
                    "<gray>Buy orders: <white>" + profile.orders()), null);
        }
    }

    @Override
    protected boolean run(CommandSender sender, String command, String[] args) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return true;
        }
        if (args.length == 0) {
            show(player, new KnownPlayer(player.getUniqueId(), player.getName()));
        } else {
            withPlayer(player, args[0], target -> show(player, target));
        }
        return true;
    }

    @Override
    protected List<String> suggest(CommandSender sender, String command, String[] args) {
        return args.length == 1 ? onlineNames(sender) : List.of();
    }
}
