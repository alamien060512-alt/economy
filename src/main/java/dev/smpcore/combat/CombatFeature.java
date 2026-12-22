package dev.smpcore.combat;

import dev.smpcore.Module;
import dev.smpcore.SMPCorePlugin;
import dev.smpcore.menu.Menu;
import dev.smpcore.placeholder.LiveStat;
import dev.smpcore.setting.Setting;
import dev.smpcore.util.Messages;
import dev.smpcore.util.Text;
import io.papermc.paper.datacomponent.DataComponentTypes;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageByBlockEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityResurrectEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** The combat tag and everything that hangs off PvP: friendly fire, logging out, deaths and alerts. */
public final class CombatFeature implements Module, Listener {

    private record Tagged(long until, UUID attacker) {
    }

    /** A recent bed or anchor use, to attribute the explosion that follows. */
    private record Detonation(UUID player, org.bukkit.Location location, long at) {
    }

    private final SMPCorePlugin plugin;
    private final Map<UUID, Tagged> tags = new ConcurrentHashMap<>();
    private final Map<UUID, Long> gearAlerts = new HashMap<>();
    private final List<Detonation> detonations = new ArrayList<>();
    private PacketTweaks packets;

    public CombatFeature(SMPCorePlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public void enable() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.placeholders().setLiveSource(LiveStat.COMBAT_SECONDS,
                id -> OptionalLong.of(secondsLeft(id)));
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, 20L, 20L);
        if (plugin.getServer().getPluginManager().isPluginEnabled("packetevents")) {
            packets = new PacketTweaks(plugin);
            packets.register();
        }
    }

    @Override
    public void disable() {
        if (packets != null) {
            packets.unregister();
            packets = null;
        }
    }

    public long secondsLeft(UUID player) {
        Tagged tagged = tags.get(player);
        return tagged == null ? 0 : Math.max(0, (tagged.until() - System.currentTimeMillis() + 999) / 1000);
    }

    public boolean isTagged(UUID player) {
        return secondsLeft(player) > 0;
    }

    private void tag(Player player, UUID attacker) {
        boolean fresh = !isTagged(player.getUniqueId());
        long duration = Math.max(1, plugin.configs().main().getLong("combat.tag-seconds", 10)) * 1000;
        tags.put(player.getUniqueId(), new Tagged(System.currentTimeMillis() + duration, attacker));
        if (fresh) {
            plugin.teleports().cancel(player.getUniqueId());
            // Selling, trading and similar menus must not stay usable in a fight.
            if (player.getOpenInventory().getTopInventory().getHolder(false) instanceof Menu) {
                plugin.getServer().getScheduler().runTask(plugin, () -> {
                    if (player.getOpenInventory().getTopInventory().getHolder(false) instanceof Menu) {
                        player.closeInventory();
                    }
                });
            }
            Messages.send(player, "<red>You are now in combat. Do not log out.");
        }
    }

    private void tick() {
        long now = System.currentTimeMillis();
        detonations.removeIf(detonation -> now - detonation.at() > 1000);
        tags.forEach((id, tagged) -> {
            Player player = plugin.getServer().getPlayer(id);
            boolean expired = tagged.until() <= now;
            if (expired) {
                tags.remove(id, tagged);
            }
            if (player == null || !plugin.settings().enabled(id, Setting.COMBAT_TIMER)) {
                return;
            }
            player.sendActionBar(Text.mm(expired ? "<green>You are no longer in combat."
                    : "<red>Combat <white>" + secondsLeft(id) + "s"));
        });
    }

    /** The player responsible for damage to {@code victim}, or null. */
    private Player attacker(EntityDamageEvent event, Player victim) {
        if (event instanceof EntityDamageByEntityEvent
                && event.getDamageSource().getCausingEntity() instanceof Player player) {
            return player.equals(victim) ? null : player;
        }
        if (event instanceof EntityDamageByBlockEvent
                && event.getCause() == EntityDamageEvent.DamageCause.BLOCK_EXPLOSION) {
            long now = System.currentTimeMillis();
            for (int i = detonations.size() - 1; i >= 0; i--) {
                Detonation detonation = detonations.get(i);
                if (now - detonation.at() <= 250 && detonation.location().getWorld().equals(victim.getWorld())
                        && detonation.location().distanceSquared(victim.getLocation()) <= 144) {
                    Player player = plugin.getServer().getPlayer(detonation.player());
                    return player == null || player.equals(victim) ? null : player;
                }
            }
        }
        return null;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDetonate(PlayerInteractEvent event) {
        Block block = event.getClickedBlock();
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK || block == null
                || event.useInteractedBlock() == org.bukkit.event.Event.Result.DENY) {
            return;
        }
        boolean anchor = block.getType() == Material.RESPAWN_ANCHOR
                && block.getWorld().getEnvironment() != World.Environment.NETHER;
        boolean bed = Tag.BEDS.isTagged(block.getType())
                && block.getWorld().getEnvironment() != World.Environment.NORMAL;
        if (anchor || bed) {
            detonations.add(new Detonation(event.getPlayer().getUniqueId(), block.getLocation(),
                    System.currentTimeMillis()));
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onFriendlyFire(EntityDamageEvent event) {
        if (event.getEntity() instanceof Player victim) {
            Player attacker = attacker(event, victim);
            if (attacker != null && plugin.teams().sameTeam(attacker.getUniqueId(), victim.getUniqueId())
                    && !plugin.teams().teamOf(victim.getUniqueId()).friendlyFire()) {
                event.setCancelled(true);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        if (!(event.getEntity() instanceof Player victim)) {
            return;
        }
        Player attacker = attacker(event, victim);
        if (attacker != null) {
            tag(victim, attacker.getUniqueId());
            tag(attacker, victim.getUniqueId());
        }
        if (isTagged(victim.getUniqueId())) {
            plugin.getServer().getScheduler().runTask(plugin, () -> checkGear(victim));
        }
    }

    private void checkGear(Player player) {
        UUID id = player.getUniqueId();
        long now = System.currentTimeMillis();
        if (!player.isOnline() || player.isDead() || gearAlerts.getOrDefault(id, 0L) > now
                || !plugin.settings().enabled(id, Setting.LOW_GEAR_ALERT)) {
            return;
        }
        for (ItemStack piece : player.getInventory().getArmorContents()) {
            if (piece == null || piece.isEmpty()) {
                continue;
            }
            Integer max = piece.getData(DataComponentTypes.MAX_DAMAGE);
            Integer damage = piece.getData(DataComponentTypes.DAMAGE);
            if (max != null && damage != null && !piece.hasData(DataComponentTypes.UNBREAKABLE)
                    && max - damage <= max / 10) {
                alert(player, "<red><bold>Your armor is about to break!");
                gearAlerts.put(id, now + 10_000);
                return;
            }
        }
    }

    private void alert(Player player, String message) {
        player.sendActionBar(Text.mm(message));
        player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_PLING, 1f, 0.6f);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTotem(EntityResurrectEvent event) {
        if (!(event.getEntity() instanceof Player player) || event.getHand() == null
                || !plugin.settings().enabled(player.getUniqueId(), Setting.LOW_GEAR_ALERT)) {
            return;
        }
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            long left = java.util.Arrays.stream(player.getInventory().getContents())
                    .filter(item -> item != null && item.getType() == Material.TOTEM_OF_UNDYING)
                    .count();
            if (player.isOnline() && left == 0) {
                alert(player, "<red><bold>That was your last totem!");
            } else if (player.isOnline() && player.getInventory().getItem(EquipmentSlot.OFF_HAND).getType()
                    != Material.TOTEM_OF_UNDYING) {
                alert(player, "<yellow>Totem popped. " + left + " left in your inventory.");
            }
        });
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        if (!isTagged(event.getPlayer().getUniqueId())) {
            return;
        }
        String label = event.getMessage().substring(1).split(" ", 2)[0].toLowerCase(Locale.ROOT);
        Command command = plugin.getServer().getCommandMap().getCommand(label);
        String name = command == null ? label : command.getName().toLowerCase(Locale.ROOT);
        if (plugin.configs().main().getStringList("combat.blocked-commands").contains(name)) {
            event.setCancelled(true);
            Messages.send(event.getPlayer(), "<red>You cannot use that command in combat ("
                    + secondsLeft(event.getPlayer().getUniqueId()) + "s).");
        }
    }

    /** Runs before other quit handlers so the death is processed while the player's data is loaded. */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        UUID id = player.getUniqueId();
        Tagged tagged = tags.get(id);
        gearAlerts.remove(id);
        boolean loggedOut = event.getReason() == PlayerQuitEvent.QuitReason.DISCONNECTED
                || event.getReason() == PlayerQuitEvent.QuitReason.TIMED_OUT;
        if (tagged != null && tagged.until() > System.currentTimeMillis() && loggedOut && !player.isDead()
                && !plugin.getServer().isStopping() && !plugin.sus().isFrozen(id)
                && plugin.configs().main().getBoolean("combat.kill-on-logout", true)) {
            Player attacker = plugin.getServer().getPlayer(tagged.attacker());
            if (attacker != null) {
                player.setKiller(attacker);
            }
            player.setHealth(0);
            plugin.getServer().broadcast(Text.mm("<red><name> logged out in combat and died.",
                    Messages.value("name", player.getName())));
        }
        tags.remove(id);
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onDeath(PlayerDeathEvent event) {
        Player victim = event.getPlayer();
        Player killer = victim.getKiller();
        UUID victimId = victim.getUniqueId();
        tags.remove(victimId);

        if (plugin.settings().enabled(victimId, Setting.DESTROY_PEARLS_ON_DEATH)) {
            victim.getEnderPearls().forEach(org.bukkit.entity.Entity::remove);
        }

        // Each viewer decides whether to see death messages, so the broadcast is sent by hand.
        Component message = event.deathMessage();
        event.deathMessage(null);
        if (message != null) {
            for (Player viewer : plugin.getServer().getOnlinePlayers()) {
                UUID viewerId = viewer.getUniqueId();
                if (!viewerId.equals(victimId) && plugin.social().isFriend(viewerId, victimId)
                        && plugin.settings().enabled(viewerId, Setting.FRIEND_DEATH_ALERTS)) {
                    viewer.sendMessage(Text.mm("<light_purple>Friend <dark_gray>» <message>",
                            Messages.component("message", message)));
                } else if (plugin.settings().enabled(viewerId, Setting.KILL_DEATH_MESSAGES)) {
                    viewer.sendMessage(message);
                }
            }
            plugin.getServer().getConsoleSender().sendMessage(message);
        }

        if (killer != null && !killer.equals(victim)
                && plugin.settings().enabled(killer.getUniqueId(), Setting.KILL_EFFECTS)) {
            victim.getWorld().strikeLightningEffect(victim.getLocation());
            killer.playSound(killer.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 1f, 1.4f);
        }
    }
}
