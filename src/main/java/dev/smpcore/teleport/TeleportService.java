package dev.smpcore.teleport;

import dev.smpcore.SMPCorePlugin;
import dev.smpcore.util.Messages;
import dev.smpcore.util.Text;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.scheduler.BukkitTask;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/** Teleport warmups. Every player-initiated teleport goes through here so combat rules apply once. */
public final class TeleportService implements Listener {

    private final class Pending {
        private final Location origin;
        private BukkitTask task;
        private int remaining;

        private Pending(Location origin, int remaining) {
            this.origin = origin;
            this.remaining = remaining;
        }
    }

    private final SMPCorePlugin plugin;
    private final Map<UUID, Pending> pending = new HashMap<>();
    private final Map<UUID, Long> instantUntil = new HashMap<>();

    public TeleportService(SMPCorePlugin plugin) {
        this.plugin = plugin;
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    /** Whether the player may start a teleport, telling them why not. */
    public boolean allowed(Player player) {
        if (plugin.combat().isTagged(player.getUniqueId())) {
            Messages.send(player, "<red>You cannot teleport while in combat.");
            return false;
        }
        if (plugin.sus().isFrozen(player.getUniqueId())) {
            Messages.send(player, "<red>You are frozen.");
            return false;
        }
        return true;
    }

    /**
     * Teleports after the warmup configured under {@code teleport.warmup-seconds.<kind>}.
     *
     * @param destination evaluated when the warmup ends; a null result aborts the teleport
     * @param arrived     run after a successful teleport
     */
    public void teleport(Player player, String kind, Supplier<Location> destination, Runnable arrived) {
        if (!allowed(player)) {
            return;
        }
        cancel(player.getUniqueId());
        Long instant = instantUntil.remove(player.getUniqueId());
        int seconds = instant != null && instant > System.currentTimeMillis() ? 0
                : Math.max(0, plugin.configs().main().getInt("teleport.warmup-seconds." + kind, 3));
        if (seconds == 0) {
            finish(player, destination, arrived);
            return;
        }
        Messages.send(player, "<gray>Teleporting in <yellow>" + seconds + "s</yellow>. Don't move.");
        Pending warmup = new Pending(player.getLocation(), seconds);
        pending.put(player.getUniqueId(), warmup);
        warmup.task = plugin.getServer().getScheduler().runTaskTimer(plugin, () -> {
            if (warmup.remaining <= 0) {
                cancel(player.getUniqueId());
                finish(player, destination, arrived);
                return;
            }
            player.sendActionBar(Text.mm("<gray>Teleporting in <yellow>" + warmup.remaining + "s"));
            warmup.remaining--;
        }, 0L, 20L);
    }

    /** Lets the player's next teleport, if it starts within 15 seconds, happen without a warmup. */
    public void skipNextWarmup(UUID player) {
        instantUntil.put(player, System.currentTimeMillis() + 15_000);
    }

    public void teleport(Player player, String kind, Supplier<Location> destination) {
        teleport(player, kind, destination, () -> {
        });
    }

    private void finish(Player player, Supplier<Location> destination, Runnable arrived) {
        if (!player.isOnline() || player.isDead() || !allowed(player)) {
            return;
        }
        Location target = destination.get();
        if (target == null || target.getWorld() == null) {
            Messages.send(player, "<red>That destination is no longer available.");
            return;
        }
        player.leaveVehicle();
        player.teleportAsync(target, PlayerTeleportEvent.TeleportCause.COMMAND).thenAccept(success -> {
            if (success) {
                player.setFallDistance(0);
                player.playSound(player.getLocation(), Sound.ENTITY_ENDERMAN_TELEPORT, 0.6f, 1.2f);
                arrived.run();
            } else {
                Messages.send(player, "<red>The teleport was blocked.");
            }
        });
    }

    public void cancel(UUID player) {
        Pending warmup = pending.remove(player);
        if (warmup != null && warmup.task != null) {
            warmup.task.cancel();
        }
    }

    private void interrupt(Player player, String reason) {
        if (pending.containsKey(player.getUniqueId())) {
            cancel(player.getUniqueId());
            Messages.send(player, "<red>Teleport cancelled: " + reason + ".");
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        Pending warmup = pending.get(event.getPlayer().getUniqueId());
        if (warmup != null && plugin.configs().main().getBoolean("teleport.cancel-on-move", true)
                && (!event.getTo().getWorld().equals(warmup.origin.getWorld())
                || event.getTo().distanceSquared(warmup.origin) > 0.36)) {
            interrupt(event.getPlayer(), "you moved");
        }
    }

    /** Teleports have their own handler list, so the move listener never sees them. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleported(PlayerTeleportEvent event) {
        interrupt(event.getPlayer(), "you were moved");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        if (event.getEntity() instanceof Player player && event.getFinalDamage() > 0
                && plugin.configs().main().getBoolean("teleport.cancel-on-damage", true)) {
            interrupt(player, "you took damage");
        }
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent event) {
        cancel(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        cancel(event.getPlayer().getUniqueId());
        instantUntil.remove(event.getPlayer().getUniqueId());
    }
}
