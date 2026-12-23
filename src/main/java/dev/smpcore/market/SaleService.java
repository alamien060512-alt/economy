package dev.smpcore.market;

import dev.smpcore.SMPCorePlugin;
import dev.smpcore.database.DatabaseManager;
import dev.smpcore.economy.Ledger;
import dev.smpcore.economy.Stat;
import dev.smpcore.util.Items;
import dev.smpcore.util.Messages;
import org.bukkit.Material;
import org.bukkit.entity.Player;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Sells items, filling buy orders that beat the server price first. Used by /sell and by anything
 * else that sells in bulk.
 */
public final class SaleService {

    public record Line(Material material, long amount, long cents) {
    }

    /** {@code unsold} holds what neither an order nor the server would take. */
    public record Result(List<Line> orderSales, List<Line> serverSales, Map<Material, Long> unsold,
                         Map<UUID, Long> deliveredToBuyers) {

        public long totalCents() {
            return orderSales.stream().mapToLong(Line::cents).sum()
                    + serverSales.stream().mapToLong(Line::cents).sum();
        }
    }

    private record Order(long id, UUID buyer, long remaining, long priceCents) {
    }

    private final SMPCorePlugin plugin;

    public SaleService(SMPCorePlugin plugin) {
        this.plugin = plugin;
    }

    public CompletableFuture<Result> sell(UUID seller, Map<Material, Long> items) {
        Map<Material, Long> copy = Map.copyOf(items);
        return plugin.economy().execute(ledger -> sell(ledger, seller, copy));
    }

    /**
     * Sells plain items by material, plus already appraised items (gear, shard items, filled boxes) that
     * only the server buys.
     */
    public CompletableFuture<Result> sell(UUID seller, Map<Material, Long> items, List<Line> appraised) {
        Map<Material, Long> copy = Map.copyOf(items);
        List<Line> extra = List.copyOf(appraised);
        return plugin.economy().execute(ledger -> sell(ledger, seller, copy, extra));
    }

    /** Sells within an existing transaction, so the source of the items can be updated atomically. */
    public Result sell(Ledger ledger, UUID seller, Map<Material, Long> items) throws SQLException {
        return sell(ledger, seller, items, List.of());
    }

    private Result sell(Ledger ledger, UUID seller, Map<Material, Long> items, List<Line> appraised)
            throws SQLException {
        List<Line> orderSales = new ArrayList<>();
        List<Line> serverSales = new ArrayList<>(appraised);
        Map<Material, Long> unsold = new EnumMap<>(Material.class);
        Map<UUID, Long> delivered = new HashMap<>();

        for (Map.Entry<Material, Long> entry : items.entrySet()) {
            Material material = entry.getKey();
            long remaining = entry.getValue();
            long serverPrice = plugin.prices().sellCents(material);
            long orderAmount = 0;
            long orderCents = 0;

            for (Order order : matchingOrders(ledger, seller, material, serverPrice)) {
                if (remaining <= 0) {
                    break;
                }
                long amount = Math.min(remaining, order.remaining());
                fill(ledger, order.id(), order.buyer(), material, amount);
                orderAmount += amount;
                orderCents += amount * order.priceCents();
                remaining -= amount;
                delivered.merge(order.buyer(), amount, Long::sum);
            }
            if (orderAmount > 0) {
                orderSales.add(new Line(material, orderAmount, orderCents));
            }
            if (remaining > 0 && serverPrice > 0) {
                serverSales.add(new Line(material, remaining, remaining * serverPrice));
                remaining = 0;
            }
            if (remaining > 0) {
                unsold.put(material, remaining);
            }
        }

        Result result = new Result(orderSales, serverSales, unsold, delivered);
        if (result.totalCents() > 0) {
            ledger.deposit(seller, result.totalCents());
            ledger.stat(seller, Stat.MARKET_SALES, 1);
        }
        return result;
    }

    /** Records items handed to an order: the buyer's claim box grows and the order advances. */
    static void fill(Ledger ledger, long orderId, UUID buyer, Material material, long amount) throws SQLException {
        DatabaseManager.execute(ledger.connection(), """
                UPDATE buy_orders SET amount_filled = amount_filled + ?,
                    status = CASE WHEN amount_filled + ? >= amount_total THEN 'COMPLETE' ELSE status END
                WHERE id = ?""", amount, amount, orderId);
        addClaim(ledger.connection(), buyer, material, amount);
    }

    /** Adds to the player's claim box, collected through /order. */
    public static void addClaim(Connection connection, UUID owner, Material material, long amount)
            throws SQLException {
        DatabaseManager.execute(connection, """
                INSERT INTO order_claims (owner_uuid, material, amount) VALUES (?, ?, ?)
                ON CONFLICT(owner_uuid, material) DO UPDATE SET amount = amount + excluded.amount""",
                owner.toString(), material.name(), amount);
    }

    private static List<Order> matchingOrders(Ledger ledger, UUID seller, Material material, long serverPrice)
            throws SQLException {
        List<Order> orders = new ArrayList<>();
        try (PreparedStatement statement = DatabaseManager.prepare(ledger.connection(), """
                SELECT id, buyer_uuid, amount_total - amount_filled, price_each_cents FROM buy_orders
                WHERE status = 'ACTIVE' AND material = ? AND price_each_cents > ? AND buyer_uuid <> ?
                ORDER BY price_each_cents DESC, created_at, id""",
                material.name(), serverPrice, seller.toString());
             ResultSet result = statement.executeQuery()) {
            while (result.next()) {
                orders.add(new Order(result.getLong(1), UUID.fromString(result.getString(2)),
                        result.getLong(3), result.getLong(4)));
            }
        }
        return orders;
    }

    /** Sends the seller a receipt and tells online buyers their orders received items. Main thread. */
    public void announce(Player seller, Result result) {
        if (result.totalCents() == 0) {
            Messages.send(seller, "<red>Nothing there could be sold.");
            return;
        }
        Messages.send(seller, "<gold><bold>Sale Receipt");
        receipt(seller, "<aqua>Buy orders", result.orderSales());
        receipt(seller, "<yellow>Server shop", result.serverSales());
        Messages.send(seller, "<gray>Total: <green><total>", Messages.money("total", result.totalCents()));
        result.deliveredToBuyers().forEach((buyer, amount) -> {
            Player online = plugin.getServer().getPlayer(buyer);
            if (online != null) {
                Messages.send(online, "<green><amount> items arrived for your buy orders. "
                        + "<click:run_command:'/order'><yellow>[Claim]</click>",
                        Messages.value("amount", Long.toString(amount)));
            }
        });
    }

    private static void receipt(Player seller, String heading, List<Line> lines) {
        if (lines.isEmpty()) {
            return;
        }
        Messages.send(seller, heading + ":");
        for (Line line : lines) {
            Messages.send(seller, "  <white><amount>x <item> <dark_gray>- <green><value>",
                    Messages.value("amount", Long.toString(line.amount())),
                    Messages.value("item", Items.displayName(line.material())),
                    Messages.money("value", line.cents()));
        }
    }
}
