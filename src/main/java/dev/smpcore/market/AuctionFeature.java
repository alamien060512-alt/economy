package dev.smpcore.market;

import dev.smpcore.Module;
import dev.smpcore.SMPCorePlugin;
import dev.smpcore.command.BaseCommand;
import dev.smpcore.database.DatabaseManager;
import dev.smpcore.database.TradeException;
import dev.smpcore.economy.Stat;
import dev.smpcore.item.ShardTags;
import dev.smpcore.menu.Menu;
import dev.smpcore.menu.Prompt;
import dev.smpcore.util.Formats;
import dev.smpcore.util.Items;
import dev.smpcore.util.Messages;
import dev.smpcore.util.Text;
import io.papermc.paper.datacomponent.DataComponentTypes;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitTask;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.OptionalLong;
import java.util.UUID;

/** /ah: the player auction house. */
public final class AuctionFeature extends BaseCommand implements Module {

    private static final int PER_PAGE = 45;
    /** Most listings scanned by a search. */
    private static final int SEARCH_LIMIT = 2_000;

    private enum Sort {
        NEWEST("Newest first", "a.created_at DESC, a.id DESC"),
        CHEAPEST("Lowest price", "a.price_cents ASC, a.id"),
        DEAREST("Highest price", "a.price_cents DESC, a.id");

        private final String label;
        private final String order;

        Sort(String label, String order) {
            this.label = label;
            this.order = order;
        }
    }

    /** What the viewer is looking at; {@code search} is empty for everything. */
    private record Filter(Sort sort, String search) {
        static final Filter NONE = new Filter(Sort.NEWEST, "");
    }

    /** {@code shardExpiresAt} is 0 for items without a timer. */
    private record Listing(long id, UUID seller, String sellerName, ItemStack item, long priceCents,
                           long expiresAt, long shardExpiresAt) {

        boolean shardExpired(long now) {
            return shardExpiresAt > 0 && shardExpiresAt <= now;
        }
    }

    private BukkitTask purgeTask;

    public AuctionFeature(SMPCorePlugin plugin) {
        super(plugin);
    }

    @Override
    public void enable() {
        register("ah");
        purgeTask = plugin.getServer().getScheduler().runTaskTimer(plugin, this::purge, 20L, 100L);
    }

    @Override
    public void disable() {
        if (purgeTask != null) {
            purgeTask.cancel();
        }
    }

    /** Expires old listings and deletes those whose timed item has run out. */
    private void purge() {
        long now = System.currentTimeMillis();
        plugin.database().transaction(connection -> {
            DatabaseManager.execute(connection,
                    "DELETE FROM auction_listings WHERE shard_expires_at IS NOT NULL AND shard_expires_at <= ?", now);
            DatabaseManager.execute(connection,
                    "UPDATE auction_listings SET status = 'EXPIRED' WHERE status = 'ACTIVE' AND expires_at <= ?", now);
            return null;
        });
    }

    @Override
    protected boolean run(CommandSender sender, String command, String[] args) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return true;
        }
        if (args.length == 0) {
            browse(player, 0, Filter.NONE);
            return true;
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("sell")) {
            sell(player, args[1]);
            return true;
        }
        return false;
    }

    private void sell(Player player, String priceText) {
        list(player, player.getInventory().getHeldItemSlot(), player.getInventory().getItemInMainHand(), priceText,
                () -> {
                });
    }

    /**
     * Lists the stack in an inventory slot.
     *
     * @param expected what the player chose; the slot must still hold exactly that
     */
    private void list(Player player, int slot, ItemStack expected, String priceText, Runnable listed) {
        long minimum = Formats.toCents(plugin.configs().main().getDouble("auction.min-price", 1));
        long maximum = Formats.toCents(plugin.configs().main().getDouble("auction.max-price", 1_000_000_000));
        OptionalLong price = Formats.parseCents(priceText);
        if (price.isEmpty() || price.getAsLong() < minimum || price.getAsLong() > maximum) {
            Messages.send(player, "<red>The price must be between <min> and <max>.",
                    Messages.money("min", minimum), Messages.money("max", maximum));
            return;
        }
        ItemStack current = player.getInventory().getItem(slot);
        if (Items.isEmpty(current) || !current.equals(expected) || Items.isMenuIcon(current)
                || ShardTags.isExpired(current)) {
            Messages.send(player, "<red>Hold or pick the item you want to sell.");
            return;
        }
        ItemStack item = current.clone();
        byte[] data = item.serializeAsBytes();
        OptionalLong shardExpiry = ShardTags.expiresAt(item);
        long duration = Math.max(1, plugin.configs().main().getLong("auction.listing-duration-hours", 48))
                * 3_600_000L;
        int limit = plugin.configs().main().getInt("auction.max-listings-per-player", 10);
        UUID id = player.getUniqueId();
        // The item leaves the inventory before anything asynchronous happens.
        player.getInventory().setItem(slot, null);
        plugin.tasks().then(plugin.database().transaction(connection -> {
            try (PreparedStatement statement = DatabaseManager.prepare(connection,
                    "SELECT COUNT(*) FROM auction_listings WHERE seller_uuid = ?", id.toString());
                 ResultSet result = statement.executeQuery()) {
                if (result.next() && result.getInt(1) >= limit) {
                    throw new TradeException("<red>Your listings are full. Collect or cancel some in /ah.");
                }
            }
            long now = System.currentTimeMillis();
            DatabaseManager.execute(connection, """
                    INSERT INTO auction_listings
                        (seller_uuid, item, price_cents, created_at, expires_at, shard_expires_at)
                    VALUES (?, ?, ?, ?, ?, ?)""",
                    id.toString(), data, price.getAsLong(), now, now + duration,
                    shardExpiry.isPresent() ? shardExpiry.getAsLong() : null);
            return null;
        }), ignored -> {
            Messages.send(player, "<green>Listed <item> <green>for <price>.",
                    Messages.component("item", item.displayName()), Messages.money("price", price.getAsLong()));
            listed.run();
        }, failure -> {
            plugin.delivery().give(id, List.of(item));
            Messages.error(player, failure);
        });
    }

    private void pickItem(Player player, Filter filter) {
        plugin.menus().open(player, new PickItemMenu("<dark_gray>Sell an Item", slot -> {
            ItemStack chosen = player.getInventory().getItem(slot);
            if (!Items.isEmpty(chosen)) {
                askPrice(player, slot, chosen.clone(), filter);
            }
        }, () -> browse(player, 0, filter)));
    }

    private void askPrice(Player player, int slot, ItemStack chosen, Filter filter) {
        Prompt.titled(plugin, "<gold>List on the Auction House")
                .item(chosen)
                .text("<gray>Selling the whole stack of " + chosen.getAmount()
                        + ". Prices like <white>500</white> or <white>2.5k</white> work.")
                .field("price", "Total price", "")
                .show(player, "<green>List item",
                        values -> list(player, slot, chosen, values.get("price"), () -> mine(player, 0)),
                        () -> browse(player, 0, filter));
    }

    private void askSearch(Player player, Filter filter) {
        Prompt.titled(plugin, "<gold>Search the Auction House")
                .text("<gray>Type part of an item name. Leave it empty to show everything.")
                .field("search", "Item", filter.search())
                .show(player, "<green>Search",
                        values -> browse(player, 0, new Filter(filter.sort(), values.get("search"))),
                        () -> browse(player, 0, filter));
    }

    private static boolean matches(ItemStack item, String search) {
        String wanted = search.toLowerCase(Locale.ROOT).replace('_', ' ');
        return item.getType().name().toLowerCase(Locale.ROOT).replace('_', ' ').contains(wanted)
                || PlainTextComponentSerializer.plainText().serialize(item.displayName())
                .toLowerCase(Locale.ROOT).contains(wanted);
    }

    private static List<Listing> read(Connection connection, String where, Object... parameters)
            throws SQLException {
        List<Listing> listings = new ArrayList<>();
        try (PreparedStatement statement = DatabaseManager.prepare(connection, """
                SELECT a.id, a.seller_uuid, COALESCE(p.name, 'Unknown'), a.item, a.price_cents, a.expires_at,
                       COALESCE(a.shard_expires_at, 0)
                FROM auction_listings a LEFT JOIN players p ON p.uuid = a.seller_uuid """ + " " + where,
                parameters);
             ResultSet result = statement.executeQuery()) {
            while (result.next()) {
                listings.add(new Listing(result.getLong(1), UUID.fromString(result.getString(2)),
                        result.getString(3), ItemStack.deserializeBytes(result.getBytes(4)), result.getLong(5),
                        result.getLong(6), result.getLong(7)));
            }
        }
        return listings;
    }

    private void browse(Player player, int page, Filter filter) {
        plugin.tasks().then(plugin.database().transaction(connection -> {
            long now = System.currentTimeMillis();
            String where = "WHERE a.status = 'ACTIVE' AND a.expires_at > ? "
                    + "AND (a.shard_expires_at IS NULL OR a.shard_expires_at > ?) "
                    + "ORDER BY " + filter.sort().order + " LIMIT ? OFFSET ?";
            if (filter.search().isEmpty()) {
                return read(connection, where, now, now, PER_PAGE + 1, page * PER_PAGE);
            }
            return read(connection, where, now, now, SEARCH_LIMIT, 0).stream()
                    .filter(listing -> matches(listing.item(), filter.search()))
                    .skip((long) page * PER_PAGE)
                    .limit(PER_PAGE + 1)
                    .toList();
        }), listings -> plugin.menus().open(player, new BrowseMenu(player, page, filter, listings)),
                failure -> Messages.error(player, failure));
    }

    private void mine(Player player, int page) {
        plugin.tasks().then(plugin.database().transaction(connection -> read(connection,
                        "WHERE a.seller_uuid = ? ORDER BY a.created_at DESC, a.id DESC LIMIT ? OFFSET ?",
                        player.getUniqueId().toString(), PER_PAGE + 1, page * PER_PAGE)),
                listings -> plugin.menus().open(player, new MineMenu(player, page, listings)),
                failure -> Messages.error(player, failure));
    }

    private static ItemStack icon(Listing listing, String action) {
        long now = System.currentTimeMillis();
        List<Component> lore = new ArrayList<>();
        lore.add(Items.line("<gray>Seller: <white>" + listing.sellerName()));
        lore.add(Items.line("<gray>Price: <green>" + Formats.money(listing.priceCents())));
        lore.add(Items.line(listing.expiresAt() > now
                ? "<gray>Listing ends in: <yellow>" + Formats.duration((listing.expiresAt() - now) / 1000)
                : "<red>Listing expired"));
        if (listing.shardExpiresAt() > 0) {
            lore.add(Items.line("<gray>Item expires in: <red>"
                    + Formats.duration((listing.shardExpiresAt() - now) / 1000)));
        }
        lore.add(Items.line(action));
        ItemStack base = listing.item().clone();
        // The packet timer is not wanted on top of the one in the listing lore.
        base.editPersistentDataContainer(data -> data.remove(ShardTags.EXPIRES_AT));
        return Items.icon(base, base.getData(DataComponentTypes.CUSTOM_NAME), lore);
    }

    /** Shows listings with countdowns that update while the menu is open. */
    private abstract class ListingMenu extends Menu {

        private final List<Listing> shown;

        ListingMenu(String title, List<Listing> listings) {
            super(6, Text.mm(title));
            this.shown = listings.subList(0, Math.min(PER_PAGE, listings.size()));
        }

        abstract String action(Listing listing);

        abstract void choose(Listing listing);

        final void render() {
            long now = System.currentTimeMillis();
            for (int i = 0; i < shown.size(); i++) {
                Listing listing = shown.get(i);
                if (listing.shardExpired(now)) {
                    button(i, null, null);
                } else {
                    button(i, icon(listing, action(listing)), click -> choose(listing));
                }
            }
        }

        @Override
        public void tick() {
            render();
        }
    }

    private final class BrowseMenu extends ListingMenu {

        private final Player player;

        private final Filter filter;

        BrowseMenu(Player player, int page, Filter filter, List<Listing> listings) {
            super("<dark_gray>Auction House", listings);
            this.player = player;
            this.filter = filter;
            render();
            pageButtons(page, listings.size() > PER_PAGE, next -> browse(player, next, filter));
            button(47, Items.icon(Material.SUNFLOWER, "<yellow>Refresh"), click -> browse(player, page, filter));
            button(48, Items.icon(Material.OAK_SIGN, "<yellow>Search", filter.search().isEmpty()
                            ? "<gray>Showing everything" : "<gray>Showing: <white>" + Text.escape(filter.search())),
                    click -> askSearch(player, filter));
            button(49, Items.icon(Material.CHEST, "<gold><bold>My Listings / Expired Items",
                    "<gray>Cancel listings and collect items"), click -> mine(player, 0));
            Sort next = Sort.values()[(filter.sort().ordinal() + 1) % Sort.values().length];
            button(50, Items.icon(Material.COMPARATOR, "<yellow>Sort", "<gray>" + filter.sort().label,
                    "<gray>Click for: " + next.label),
                    click -> browse(player, 0, new Filter(next, filter.search())));
            button(51, Items.icon(Material.EMERALD, "<green><bold>Sell an Item",
                    "<gray>Put something up for sale"), click -> pickItem(player, filter));
        }

        @Override
        String action(Listing listing) {
            return listing.seller().equals(player.getUniqueId())
                    ? "<gray>This is your listing" : "<yellow>Click <gray>to buy";
        }

        @Override
        void choose(Listing listing) {
            if (!listing.seller().equals(player.getUniqueId())) {
                plugin.menus().open(player, new ConfirmMenu(player, listing));
            }
        }
    }

    private final class MineMenu extends ListingMenu {

        private final Player player;
        private final int page;

        MineMenu(Player player, int page, List<Listing> listings) {
            super("<dark_gray>My Listings", listings);
            this.player = player;
            this.page = page;
            render();
            pageButtons(page, listings.size() > PER_PAGE, next -> mine(player, next));
            button(49, Items.icon(Material.BARRIER, "<red>Back"), click -> browse(player, 0, Filter.NONE));
            button(51, Items.icon(Material.EMERALD, "<green><bold>Sell an Item",
                    "<gray>Put something up for sale"), click -> pickItem(player, Filter.NONE));
        }

        @Override
        String action(Listing listing) {
            return "<yellow>Click <gray>to take the item back";
        }

        @Override
        void choose(Listing listing) {
            reclaim(player, listing.id(), page);
        }
    }

    private final class ConfirmMenu extends Menu {

        ConfirmMenu(Player player, Listing listing) {
            super(3, Text.mm("<dark_gray>Confirm Purchase"));
            button(11, Items.icon(Material.LIME_CONCRETE, "<green><bold>Buy for "
                    + Formats.money(listing.priceCents())), click -> buy(player, listing));
            button(13, icon(listing, "<gray>Is this what you want?"), null);
            button(15, Items.icon(Material.RED_CONCRETE, "<red><bold>Cancel"), click -> browse(player, 0, Filter.NONE));
        }
    }

    private void buy(Player player, Listing listing) {
        UUID id = player.getUniqueId();
        if (!plugin.actionLock().acquire(id)) {
            return;
        }
        // Closing from inside the click event is not safe, so it waits a tick.
        plugin.getServer().getScheduler().runTask(plugin, () -> player.closeInventory());
        plugin.tasks().then(plugin.economy().execute(ledger -> {
            long now = System.currentTimeMillis();
            List<Listing> current = read(ledger.connection(), "WHERE a.id = ? AND a.status = 'ACTIVE' "
                    + "AND a.expires_at > ? AND (a.shard_expires_at IS NULL OR a.shard_expires_at > ?)",
                    listing.id(), now, now);
            if (current.isEmpty()) {
                throw new TradeException("<red>That listing is no longer available.");
            }
            Listing live = current.getFirst();
            if (live.seller().equals(id)) {
                throw new TradeException("<red>You cannot buy your own listing.");
            }
            ledger.withdraw(id, live.priceCents());
            ledger.deposit(live.seller(), live.priceCents());
            ledger.stat(id, Stat.MARKET_PURCHASES, 1);
            ledger.stat(live.seller(), Stat.MARKET_SALES, 1);
            DatabaseManager.execute(ledger.connection(), "DELETE FROM auction_listings WHERE id = ?", live.id());
            return live;
        }), bought -> {
            plugin.actionLock().release(id);
            plugin.delivery().give(id, List.of(bought.item()));
            Messages.send(player, "<green>You bought <item> <green>for <price>.",
                    Messages.component("item", bought.item().displayName()),
                    Messages.money("price", bought.priceCents()));
            Player seller = plugin.getServer().getPlayer(bought.seller());
            if (seller != null) {
                Messages.send(seller, "<green><name> bought your <item> <green>for <price>.",
                        Messages.value("name", player.getName()),
                        Messages.component("item", bought.item().displayName()),
                        Messages.money("price", bought.priceCents()));
            }
            plugin.social().announcePurchase(player, Text.mm("<gray><name> bought <item> <gray>on the auction house.",
                    Messages.value("name", player.getName()),
                    Messages.component("item", bought.item().displayName())));
        }, failure -> {
            plugin.actionLock().release(id);
            Messages.error(player, failure);
        });
    }

    private void reclaim(Player player, long listingId, int page) {
        UUID id = player.getUniqueId();
        plugin.tasks().then(plugin.database().transaction(connection -> {
            List<Listing> current = read(connection, "WHERE a.id = ? AND a.seller_uuid = ?",
                    listingId, id.toString());
            if (current.isEmpty()) {
                throw new TradeException("<red>That listing is gone.");
            }
            DatabaseManager.execute(connection, "DELETE FROM auction_listings WHERE id = ?", listingId);
            return current.getFirst();
        }), listing -> {
            if (!listing.shardExpired(System.currentTimeMillis())) {
                plugin.delivery().give(id, List.of(listing.item()));
            }
            mine(player, page);
        }, failure -> Messages.error(player, failure));
    }

    @Override
    protected List<String> suggest(CommandSender sender, String command, String[] args) {
        return args.length == 1 ? List.of("sell") : List.of();
    }
}
