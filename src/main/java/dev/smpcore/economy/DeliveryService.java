package dev.smpcore.economy;

import dev.smpcore.SMPCorePlugin;
import dev.smpcore.database.DatabaseManager;
import dev.smpcore.util.Items;
import dev.smpcore.util.Messages;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.ItemStack;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Hands items to players. Anything owed to someone who is offline or dead waits in the mailbox and
 * arrives when they next join or respawn.
 */
public final class DeliveryService implements Listener {

    private static final int MAIL_BATCH = 54;
    private final SMPCorePlugin plugin;

    public DeliveryService(SMPCorePlugin plugin) {
        this.plugin = plugin;
    }

    public void start() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.players().onReady(player -> collect(player, true));
    }

    /** Main thread only. Overflow drops at the player's feet. */
    public void give(UUID owner, List<ItemStack> items) {
        List<ItemStack> copies = new ArrayList<>();
        for (ItemStack item : items) {
            if (!Items.isEmpty(item)) {
                copies.add(item.clone());
            }
        }
        if (copies.isEmpty()) {
            return;
        }
        Player player = plugin.getServer().getPlayer(owner);
        if (player == null || player.isDead()) {
            mail(owner, copies);
            return;
        }
        for (ItemStack overflow : player.getInventory().addItem(copies.toArray(ItemStack[]::new)).values()) {
            player.getWorld().dropItem(player.getLocation(), overflow, drop -> drop.setOwner(owner));
        }
    }

    private void mail(UUID owner, List<ItemStack> items) {
        List<byte[]> data = items.stream().map(ItemStack::serializeAsBytes).toList();
        plugin.database().transaction(connection -> {
            queue(connection, owner, data);
            return null;
        });
    }

    /**
     * Puts serialised items in the mailbox as part of a larger transaction, so paying for them and
     * receiving them cannot be separated. Call {@link #collect} afterwards.
     */
    public static void queue(Connection connection, UUID owner, List<byte[]> items) throws SQLException {
        for (byte[] item : items) {
            DatabaseManager.execute(connection, "INSERT INTO mailbox (owner_uuid, item) VALUES (?, ?)",
                    owner.toString(), item);
        }
    }

    /** Hands over waiting mail. Does nothing for a dead player; it arrives on respawn. */
    public void collect(Player player, boolean announce) {
        UUID id = player.getUniqueId();
        if (player.isDead()) {
            return;
        }
        plugin.tasks().then(plugin.database().transaction(connection -> {
            List<byte[]> items = new ArrayList<>();
            List<Long> ids = new ArrayList<>();
            try (PreparedStatement statement = DatabaseManager.prepare(connection,
                    "SELECT id, item FROM mailbox WHERE owner_uuid = ? ORDER BY id LIMIT ?",
                    id.toString(), MAIL_BATCH);
                 ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    ids.add(result.getLong(1));
                    items.add(result.getBytes(2));
                }
            }
            for (long row : ids) {
                DatabaseManager.execute(connection, "DELETE FROM mailbox WHERE id = ?", row);
            }
            return items;
        }), items -> {
            if (items.isEmpty()) {
                return;
            }
            give(id, items.stream().map(ItemStack::deserializeBytes).toList());
            if (announce) {
                Messages.send(player, "<green>Items that were waiting for you have been delivered.");
            }
        });
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        Player player = event.getPlayer();
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (player.isOnline()) {
                collect(player, true);
            }
        });
    }
}
