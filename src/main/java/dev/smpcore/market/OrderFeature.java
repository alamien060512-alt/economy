package dev.smpcore.market;

import dev.smpcore.menu.ConfirmMenu;
import dev.smpcore.Module;
import dev.smpcore.SMPCorePlugin;
import dev.smpcore.command.BaseCommand;
import dev.smpcore.database.DatabaseManager;
import dev.smpcore.database.TradeException;
import dev.smpcore.economy.Stat;
import dev.smpcore.menu.Menu;
import dev.smpcore.menu.Prompt;
import dev.smpcore.util.Formats;
import dev.smpcore.util.Items;
import dev.smpcore.util.Messages;
import dev.smpcore.util.Text;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.ItemStack;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.OptionalLong;
import java.util.UUID;

/** /order: players escrow money to request items, and others deliver them. */
public final class OrderFeature extends BaseCommand implements Module {

    private static final int PER_PAGE = 45;
    private static final List<String> SHARD_ITEM_IDS = List.of("pickaxe", "shovel", "axe", "sellaxe", "elytra");

    private record View(long id, UUID buyer, String buyerName, Material material, long remaining, long priceCents) {
    }

    private enum Sort {
        DEAREST("Highest pay", "o.price_each_cents DESC, o.id"),
        NEWEST("Newest first", "o.created_at DESC, o.id DESC");

        private final String label;
        private final String order;

        Sort(String label, String order) {
            this.label = label;
            this.order = order;
        }
    }

    private record Filter(Sort sort, String search, boolean mine) {
        static final Filter NONE = new Filter(Sort.DEAREST, "", false);
    }

    public OrderFeature(SMPCorePlugin plugin) {
        super(plugin);
    }

    @Override
    public void enable() {
        register("order");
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
        if (args.length == 4 && args[0].equalsIgnoreCase("create")) {
            create(player, args[1], args[2], args[3], () -> {
            });
            return true;
        }
        return false;
    }

    private void create(Player player, String materialName, String amountText, String priceText, Runnable posted) {
        String lower = materialName.toLowerCase(Locale.ROOT);
        if (SHARD_ITEM_IDS.contains(lower) || lower.startsWith("shard_") || lower.equals("amethyst_elytra")) {
            Messages.send(player, "<red>Shard items cannot be ordered.");
            return;
        }
        Material material = Material.matchMaterial(materialName);
        if (material == null || !orderable(material)) {
            Messages.send(player, "<red>That item cannot be ordered.");
            return;
        }
        long amount;
        try {
            amount = Long.parseLong(amountText);
        } catch (NumberFormatException exception) {
            Messages.send(player, "<red>The amount must be a whole number.");
            return;
        }
        long maxAmount = plugin.configs().main().getLong("orders.max-amount", 100_000);
        if (amount < 1 || amount > maxAmount) {
            Messages.send(player, "<red>The amount must be between 1 and " + maxAmount + ".");
            return;
        }
        long minimum = Formats.toCents(plugin.configs().main().getDouble("orders.min-price-each", 0.5));
        OptionalLong price = Formats.parseCents(priceText);
        if (price.isEmpty() || price.getAsLong() < minimum
                || price.getAsLong() > plugin.economy().maxCents() / amount) {
            Messages.send(player, "<red>Enter a price per item of at least <amount>.",
                    Messages.money("amount", minimum));
            return;
        }
        long each = price.getAsLong();
        long escrow = each * amount;
        int maxActive = plugin.configs().main().getInt("orders.max-active-per-player", 10);
        UUID id = player.getUniqueId();
        plugin.tasks().then(plugin.economy().execute(ledger -> {
            try (PreparedStatement statement = DatabaseManager.prepare(ledger.connection(),
                    "SELECT COUNT(*) FROM buy_orders WHERE buyer_uuid = ? AND status = 'ACTIVE'", id.toString());
                 ResultSet result = statement.executeQuery()) {
                if (result.next() && result.getInt(1) >= maxActive) {
                    throw new TradeException("<red>You already have the maximum number of orders.");
                }
            }
            ledger.withdraw(id, escrow);
            DatabaseManager.execute(ledger.connection(), """
                    INSERT INTO buy_orders (buyer_uuid, material, amount_total, price_each_cents, created_at)
                    VALUES (?, ?, ?, ?, ?)""",
                    id.toString(), material.name(), amount, each, System.currentTimeMillis());
            return null;
        }), ignored -> {
            Messages.send(player, "<green>Order posted: <white><amount>x <item></white> at <price> each "
                            + "(<total> held in escrow).",
                    Messages.value("amount", Long.toString(amount)),
                    Messages.value("item", Items.displayName(material)),
                    Messages.money("price", each), Messages.money("total", escrow));
            posted.run();
        }, failure -> Messages.error(player, failure));
    }

    private boolean orderable(Material material) {
        return !material.name().startsWith("LEGACY_") && material.isItem() && !material.isAir()
                && plugin.configs().main().getStringList("orders.blocked-materials").stream()
                .noneMatch(blocked -> blocked.equalsIgnoreCase(material.name()));
    }

    private void browse(Player player, int page, Filter filter) {
        String like = "%" + filter.search().toUpperCase(Locale.ROOT).replace(' ', '_') + "%";
        String owner = filter.mine() ? player.getUniqueId().toString() : "%";
        plugin.tasks().then(plugin.database().transaction(connection -> {
            List<View> orders = new ArrayList<>();
            try (PreparedStatement statement = DatabaseManager.prepare(connection, """
                    SELECT o.id, o.buyer_uuid, COALESCE(p.name, 'Unknown'), o.material,
                           o.amount_total - o.amount_filled, o.price_each_cents
                    FROM buy_orders o LEFT JOIN players p ON p.uuid = o.buyer_uuid
                    WHERE o.status = 'ACTIVE' AND o.material LIKE ? AND o.buyer_uuid LIKE ?
                    ORDER BY """ + " " + filter.sort().order + " LIMIT ? OFFSET ?",
                    like, owner, PER_PAGE + 1, page * PER_PAGE);
                 ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    Material material = Material.matchMaterial(result.getString(4));
                    if (material != null) {
                        orders.add(new View(result.getLong(1), UUID.fromString(result.getString(2)),
                                result.getString(3), material, result.getLong(5), result.getLong(6)));
                    }
                }
            }
            return orders;
        }), orders -> plugin.menus().open(player, new OrderMenu(player, page, filter, orders)),
                failure -> Messages.error(player, failure));
    }

    private final class OrderMenu extends Menu {

        OrderMenu(Player player, int page, Filter filter, List<View> orders) {
            super(6, Text.mm(filter.mine() ? "<dark_gray>My Orders" : "<dark_gray>Buy Orders"));
            for (int i = 0; i < Math.min(PER_PAGE, orders.size()); i++) {
                View order = orders.get(i);
                boolean own = order.buyer().equals(player.getUniqueId());
                button(i, Items.icon(ItemStack.of(order.material()), null, List.of(
                        Items.line("<gray>Buyer: <white>" + order.buyerName()),
                        Items.line("<gray>Wanted: <white>" + Formats.number(order.remaining())),
                        Items.line("<gray>Pays: <green>" + Formats.money(order.priceCents()) + " <gray>each"),
                        Items.line(own ? "<red>Click <gray>to cancel and refund"
                                : "<yellow>Click <gray>to deliver"))),
                        click -> {
                            if (!own) {
                                plugin.menus().open(player, new DeliverMenu(player, order, page, filter));
                            } else {
                                plugin.menus().open(player, new ConfirmMenu("<dark_red>Cancel this order?",
                                        Items.icon(order.material(), "<white>" + Items.displayName(order.material()),
                                                "<gray>Refunds " + Formats.money(
                                                        order.remaining() * order.priceCents())),
                                        "<red><bold>Cancel order", () -> {
                                    player.closeInventory();
                                    cancel(player, order, page, filter);
                                }, () -> browse(player, page, filter)));
                            }
                        });
            }
            pageButtons(page, orders.size() > PER_PAGE, next -> browse(player, next, filter));
            button(47, Items.icon(Material.BOOK, filter.mine() ? "<yellow>All Orders" : "<yellow>My Orders",
                            "<gray>Click to switch"),
                    click -> browse(player, 0, new Filter(filter.sort(), filter.search(), !filter.mine())));
            button(48, Items.icon(Material.OAK_SIGN, "<yellow>Search", filter.search().isEmpty()
                            ? "<gray>Showing everything" : "<gray>Showing: <white>" + Text.escape(filter.search())),
                    click -> askSearch(player, filter));
            button(49, Items.icon(Material.CHEST, "<green><bold>Claim Fulfilled Items",
                    "<gray>Collect what others delivered to you"), click -> claim(player));
            Sort next = Sort.values()[(filter.sort().ordinal() + 1) % Sort.values().length];
            button(50, Items.icon(Material.COMPARATOR, "<yellow>Sort", "<gray>" + filter.sort().label,
                    "<gray>Click for: " + next.label),
                    click -> browse(player, 0, new Filter(next, filter.search(), filter.mine())));
            button(51, Items.icon(Material.EMERALD, "<green><bold>New Order",
                    "<gray>Ask other players for items"),
                    click -> plugin.menus().open(player, new ChooseItemMenu(player, 0, "")));
        }
    }

    private void askSearch(Player player, Filter filter) {
        Prompt.titled(plugin, "<gold>Search Orders")
                .text("<gray>Type part of an item name. Leave it empty to show everything.")
                .field("search", "Item", filter.search())
                .show(player, "<green>Search",
                        values -> browse(player, 0, new Filter(filter.sort(), values.get("search"), filter.mine())),
                        () -> browse(player, 0, filter));
    }

    /** Every orderable item, with a search box. Clicking an item in your own inventory picks it too. */
    private final class ChooseItemMenu extends Menu {

        private final Player player;

        ChooseItemMenu(Player player, int page, String search) {
            super(6, Text.mm("<dark_gray>Choose an Item"));
            this.player = player;
            String wanted = search.toUpperCase(Locale.ROOT).replace(' ', '_');
            List<Material> items = Arrays.stream(Material.values())
                    .filter(material -> !material.name().startsWith("LEGACY_"))
                    .filter(material -> material.name().contains(wanted) && orderable(material))
                    .toList();
            for (int i = 0; i < PER_PAGE && page * PER_PAGE + i < items.size(); i++) {
                Material material = items.get(page * PER_PAGE + i);
                button(i, Items.icon(ItemStack.of(material), null,
                        List.of(Items.line("<yellow>Click to order this"))),
                        click -> askAmount(player, material));
            }
            pageButtons(page, items.size() > (page + 1) * PER_PAGE,
                    next -> plugin.menus().open(player, new ChooseItemMenu(player, next, search)));
            button(48, Items.icon(Material.OAK_SIGN, "<yellow>Search", search.isEmpty()
                    ? "<gray>Or click an item in your inventory" : "<gray>Showing: <white>" + Text.escape(search)),
                    click -> Prompt.titled(plugin, "<gold>Find an Item")
                            .field("search", "Item name", search)
                            .show(player, "<green>Search",
                                    values -> plugin.menus().open(player,
                                            new ChooseItemMenu(player, 0, values.get("search"))),
                                    () -> plugin.menus().open(player, new ChooseItemMenu(player, 0, search))));
            button(49, Items.icon(Material.BARRIER, "<red>Back"), click -> browse(player, 0, Filter.NONE));
        }

        @Override
        public void click(InventoryClickEvent event) {
            super.click(event);
            ItemStack own = event.getCurrentItem();
            if (event.getClickedInventory() == event.getView().getBottomInventory() && !Items.isEmpty(own)
                    && orderable(own.getType())) {
                askAmount(player, own.getType());
            }
        }
    }

    private void askAmount(Player player, Material material) {
        Prompt.titled(plugin, "<gold>New Buy Order")
                .item(ItemStack.of(material))
                .text("<gray>The full cost is taken now and held until others deliver.")
                .field("amount", "How many", Integer.toString(material.getMaxStackSize()))
                .field("price", "Price for each one", "")
                .show(player, "<green>Place order",
                        values -> create(player, material.name(), values.get("amount"), values.get("price"),
                                () -> browse(player, 0, new Filter(Sort.NEWEST, "", true))),
                        () -> plugin.menus().open(player, new ChooseItemMenu(player, 0, "")));
    }

    /** How many unmodified items of this kind the player carries. */
    private static long held(Player player, Material material) {
        return Arrays.stream(player.getInventory().getStorageContents())
                .filter(item -> Items.isPlain(item) && item.getType() == material)
                .mapToLong(ItemStack::getAmount).sum();
    }

    private final class DeliverMenu extends Menu {

        DeliverMenu(Player player, View order, int page, Filter filter) {
            super(3, Text.mm("<dark_gray>Confirm Delivery"));
            long amount = Math.min(held(player, order.material()), order.remaining());
            button(13, Items.icon(ItemStack.of(order.material()), null, List.of(
                    Items.line("<gray>To: <white>" + order.buyerName()),
                    Items.line("<gray>You deliver: <white>" + Formats.number(amount)),
                    Items.line("<gray>You get: <green>" + Formats.money(amount * order.priceCents())))), null);
            if (amount > 0) {
                button(15, Items.icon(Material.LIME_STAINED_GLASS_PANE, "<green><bold>Deliver"), click -> {
                    player.closeInventory();
                    deliver(player, order, page, filter);
                });
            } else {
                button(15, Items.icon(Material.GRAY_STAINED_GLASS_PANE, "<gray>You have none to deliver",
                        "<gray>Enchanted, damaged or renamed", "<gray>items do not count"), null);
            }
            button(11, Items.icon(Material.RED_STAINED_GLASS_PANE, "<red><bold>Cancel"),
                    click -> browse(player, page, filter));
        }
    }

    private void deliver(Player player, View order, int page, Filter filter) {
        UUID id = player.getUniqueId();
        ItemStack[] contents = player.getInventory().getStorageContents();
        // Only untouched items count, which also keeps shard items out of orders.
        long held = Arrays.stream(contents)
                .filter(item -> Items.isPlain(item) && item.getType() == order.material())
                .mapToLong(ItemStack::getAmount).sum();
        long offered = Math.min(held, order.remaining());
        if (offered <= 0) {
            Messages.send(player, "<red>You have no unmodified <item> to deliver.",
                    Messages.value("item", Items.displayName(order.material())));
            return;
        }
        if (!plugin.actionLock().acquire(id)) {
            return;
        }
        long left = offered;
        for (int slot = 0; slot < contents.length && left > 0; slot++) {
            ItemStack item = contents[slot];
            if (Items.isPlain(item) && item.getType() == order.material()) {
                int taken = (int) Math.min(left, item.getAmount());
                left -= taken;
                item.setAmount(item.getAmount() - taken);
                player.getInventory().setItem(slot, item.getAmount() == 0 ? null : item);
            }
        }

        plugin.tasks().then(plugin.economy().execute(ledger -> {
            long accepted;
            long price;
            UUID buyer;
            try (PreparedStatement statement = DatabaseManager.prepare(ledger.connection(), """
                    SELECT buyer_uuid, amount_total - amount_filled, price_each_cents FROM buy_orders
                    WHERE id = ? AND status = 'ACTIVE'""", order.id());
                 ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    throw new TradeException("<red>That order is no longer active.");
                }
                buyer = UUID.fromString(result.getString(1));
                accepted = Math.min(offered, result.getLong(2));
                price = result.getLong(3);
            }
            if (buyer.equals(id)) {
                throw new TradeException("<red>You cannot fill your own order.");
            }
            SaleService.fill(ledger, order.id(), buyer, order.material(), accepted);
            ledger.deposit(id, accepted * price);
            ledger.stat(id, Stat.MARKET_SALES, 1);
            return new SaleService.Line(order.material(), accepted, accepted * price);
        }), line -> {
            plugin.actionLock().release(id);
            plugin.delivery().give(id, Items.stacks(order.material(), offered - line.amount()));
            plugin.sales().announce(player, new SaleService.Result(List.of(line), List.of(),
                    java.util.Map.of(), java.util.Map.of(order.buyer(), line.amount())));
            browse(player, page, filter);
        }, failure -> {
            plugin.actionLock().release(id);
            plugin.delivery().give(id, Items.stacks(order.material(), offered));
            Messages.error(player, failure);
        });
    }

    private void cancel(Player player, View order, int page, Filter filter) {
        UUID id = player.getUniqueId();
        plugin.tasks().then(plugin.economy().execute(ledger -> {
            long refund;
            try (PreparedStatement statement = DatabaseManager.prepare(ledger.connection(), """
                    SELECT (amount_total - amount_filled) * price_each_cents FROM buy_orders
                    WHERE id = ? AND buyer_uuid = ? AND status = 'ACTIVE'""", order.id(), id.toString());
                 ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    throw new TradeException("<red>That order is no longer active.");
                }
                refund = result.getLong(1);
            }
            DatabaseManager.execute(ledger.connection(),
                    "UPDATE buy_orders SET status = 'CANCELLED' WHERE id = ?", order.id());
            ledger.refund(id, refund);
            return refund;
        }), refund -> {
            Messages.send(player, "<yellow>Order cancelled; <green><amount></green> refunded.",
                    Messages.money("amount", refund));
            browse(player, page, filter);
        }, failure -> Messages.error(player, failure));
    }

    private record Claimed(Material material, long amount) {
    }

    private void claim(Player player) {
        UUID id = player.getUniqueId();
        int freeSlots = (int) Arrays.stream(player.getInventory().getStorageContents())
                .filter(Items::isEmpty).count();
        if (freeSlots == 0) {
            Messages.send(player, "<red>Free up some inventory space first.");
            return;
        }
        if (!plugin.actionLock().acquire(id)) {
            return;
        }
        plugin.tasks().then(plugin.database().transaction(connection -> {
            List<Claimed> waiting = new ArrayList<>();
            try (PreparedStatement statement = DatabaseManager.prepare(connection,
                    "SELECT material, amount FROM order_claims WHERE owner_uuid = ? AND amount > 0", id.toString());
                 ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    Material material = Material.matchMaterial(result.getString(1));
                    if (material != null) {
                        waiting.add(new Claimed(material, result.getLong(2)));
                    }
                }
            }
            List<Claimed> taken = new ArrayList<>();
            int slots = freeSlots;
            for (Claimed claim : waiting) {
                if (slots == 0) {
                    break;
                }
                int stackSize = claim.material().getMaxStackSize();
                long amount = Math.min(claim.amount(), (long) slots * stackSize);
                slots -= (int) ((amount + stackSize - 1) / stackSize);
                taken.add(new Claimed(claim.material(), amount));
                DatabaseManager.execute(connection,
                        "UPDATE order_claims SET amount = amount - ? WHERE owner_uuid = ? AND material = ?",
                        amount, id.toString(), claim.material().name());
            }
            DatabaseManager.execute(connection, "DELETE FROM order_claims WHERE amount = 0");
            return taken;
        }), taken -> {
            plugin.actionLock().release(id);
            if (taken.isEmpty()) {
                Messages.send(player, "<gray>You have nothing to claim.");
                return;
            }
            taken.forEach(claim -> plugin.delivery().give(id, Items.stacks(claim.material(), claim.amount())));
            Messages.send(player, "<green>Claimed your delivered items.");
        }, failure -> {
            plugin.actionLock().release(id);
            Messages.error(player, failure);
        });
    }

    @Override
    protected List<String> suggest(CommandSender sender, String command, String[] args) {
        if (args.length == 1) {
            return List.of("create");
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("create")) {
            return Arrays.stream(Material.values())
                    .filter(material -> !material.name().startsWith("LEGACY_") && material.isItem())
                    .map(material -> material.name().toLowerCase(Locale.ROOT))
                    .filter(name -> name.startsWith(args[1].toLowerCase(Locale.ROOT)))
                    .toList();
        }
        return List.of();
    }
}
