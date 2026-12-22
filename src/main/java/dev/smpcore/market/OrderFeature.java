package dev.smpcore.market;

import dev.smpcore.Module;
import dev.smpcore.SMPCorePlugin;
import dev.smpcore.command.BaseCommand;
import dev.smpcore.database.DatabaseManager;
import dev.smpcore.database.TradeException;
import dev.smpcore.economy.Stat;
import dev.smpcore.menu.Menu;
import dev.smpcore.util.Formats;
import dev.smpcore.util.Items;
import dev.smpcore.util.Messages;
import dev.smpcore.util.Text;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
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
            browse(player, 0);
            return true;
        }
        if (args.length == 4 && args[0].equalsIgnoreCase("create")) {
            create(player, args[1], args[2], args[3]);
            return true;
        }
        return false;
    }

    private void create(Player player, String materialName, String amountText, String priceText) {
        String lower = materialName.toLowerCase(Locale.ROOT);
        if (SHARD_ITEM_IDS.contains(lower) || lower.startsWith("shard_") || lower.equals("amethyst_elytra")) {
            Messages.send(player, "<red>Shard items cannot be ordered.");
            return;
        }
        Material material = Material.matchMaterial(materialName);
        if (material == null || !material.isItem() || material.isAir()
                || plugin.configs().main().getStringList("orders.blocked-materials").stream()
                .anyMatch(blocked -> blocked.equalsIgnoreCase(material.name()))) {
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
        }), ignored -> Messages.send(player, "<green>Order posted: <white><amount>x <item></white> at <price> each "
                        + "(<total> held in escrow).",
                Messages.value("amount", Long.toString(amount)),
                Messages.value("item", Items.displayName(material)),
                Messages.money("price", each), Messages.money("total", escrow)),
                failure -> Messages.error(player, failure));
    }

    private void browse(Player player, int page) {
        plugin.tasks().then(plugin.database().transaction(connection -> {
            List<View> orders = new ArrayList<>();
            try (PreparedStatement statement = DatabaseManager.prepare(connection, """
                    SELECT o.id, o.buyer_uuid, COALESCE(p.name, 'Unknown'), o.material,
                           o.amount_total - o.amount_filled, o.price_each_cents
                    FROM buy_orders o LEFT JOIN players p ON p.uuid = o.buyer_uuid
                    WHERE o.status = 'ACTIVE' ORDER BY o.price_each_cents DESC, o.id LIMIT ? OFFSET ?""",
                    PER_PAGE + 1, page * PER_PAGE);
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
        }), orders -> plugin.menus().open(player, new OrderMenu(player, page, orders)),
                failure -> Messages.error(player, failure));
    }

    private final class OrderMenu extends Menu {

        OrderMenu(Player player, int page, List<View> orders) {
            super(6, Text.mm("<dark_gray>Buy Orders"));
            for (int i = 0; i < Math.min(PER_PAGE, orders.size()); i++) {
                View order = orders.get(i);
                boolean own = order.buyer().equals(player.getUniqueId());
                button(i, Items.icon(ItemStack.of(order.material()), null, List.of(
                        Items.line("<gray>Buyer: <white>" + order.buyerName()),
                        Items.line("<gray>Wanted: <white>" + Formats.number(order.remaining())),
                        Items.line("<gray>Pays: <green>" + Formats.money(order.priceCents()) + " <gray>each"),
                        Items.line(own ? "<red>Shift-click <gray>to cancel and refund"
                                : "<yellow>Click <gray>to deliver from your inventory"))),
                        click -> {
                            if (!own) {
                                deliver(player, order, page);
                            } else if (click == ClickType.SHIFT_LEFT || click == ClickType.SHIFT_RIGHT) {
                                cancel(player, order, page);
                            }
                        });
            }
            pageButtons(page, orders.size() > PER_PAGE, next -> browse(player, next));
            button(49, Items.icon(Material.CHEST, "<green><bold>Claim Fulfilled Items",
                    "<gray>Collect what others delivered to you"), click -> claim(player));
        }
    }

    private void deliver(Player player, View order, int page) {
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
            browse(player, page);
        }, failure -> {
            plugin.actionLock().release(id);
            plugin.delivery().give(id, Items.stacks(order.material(), offered));
            Messages.error(player, failure);
        });
    }

    private void cancel(Player player, View order, int page) {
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
            browse(player, page);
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
