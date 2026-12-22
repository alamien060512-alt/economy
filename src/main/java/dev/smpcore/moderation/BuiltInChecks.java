package dev.smpcore.moderation;

import com.destroystokyo.paper.event.player.PlayerJumpEvent;
import dev.smpcore.SMPCorePlugin;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.event.player.PrePlayerAttackEntityEvent;
import io.papermc.paper.event.player.PlayerInventorySlotChangeEvent;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.entity.EnderCrystal;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityPlaceEvent;
import org.bukkit.event.entity.EntityResurrectEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Lightweight heuristics for servers without a dedicated anti-cheat. They only raise suspicion and
 * alert staff; nothing here moves or punishes a player.
 */
final class BuiltInChecks implements Listener {

    private static final class State {
        private final Deque<Long> attacks = new ArrayDeque<>();
        private int stone;
        private int diamonds;
        private int netherrack;
        private int debris;
        private int airborne;
        private long movedExemptUntil;
        private long crystalPlaced;
        private long totemPopped;
    }

    private final SMPCorePlugin plugin;
    private final Map<UUID, State> states = new HashMap<>();

    BuiltInChecks(SMPCorePlugin plugin) {
        this.plugin = plugin;
    }

    private State state(Player player) {
        return states.computeIfAbsent(player.getUniqueId(), id -> new State());
    }

    private static boolean exempt(Player player) {
        return player.getGameMode() == GameMode.CREATIVE || player.getGameMode() == GameMode.SPECTATOR;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onAttack(PrePlayerAttackEntityEvent event) {
        Player player = event.getPlayer();
        if (exempt(player)) {
            return;
        }
        click(player);
        var weapon = player.getInventory().getItemInMainHand();
        // Spears and other weapons with their own reach are legitimate.
        if (Tag.ITEMS_SPEARS.isTagged(weapon.getType()) || weapon.hasData(DataComponentTypes.ATTACK_RANGE)) {
            return;
        }
        Vector eye = player.getEyeLocation().toVector();
        BoundingBox box = event.getAttacked().getBoundingBox();
        double dx = Math.max(0, Math.max(box.getMinX() - eye.getX(), eye.getX() - box.getMaxX()));
        double dy = Math.max(0, Math.max(box.getMinY() - eye.getY(), eye.getY() - box.getMaxY()));
        double dz = Math.max(0, Math.max(box.getMinZ() - eye.getZ(), eye.getZ() - box.getMaxZ()));
        double reach = Math.sqrt(dx * dx + dy * dy + dz * dz);
        AttributeInstance range = player.getAttribute(Attribute.ENTITY_INTERACTION_RANGE);
        double allowed = plugin.configs().main().getDouble("anticheat.max-reach", 3.5)
                + Math.max(0, (range == null ? 3 : range.getValue()) - 3);
        if (reach > allowed) {
            plugin.sus().flag(player, "Core", "Reach", String.format("%.2f blocks", reach), 4);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onSwing(PlayerInteractEvent event) {
        if (event.getAction() == Action.LEFT_CLICK_AIR && !exempt(event.getPlayer())) {
            click(event.getPlayer());
        }
    }

    private void click(Player player) {
        Deque<Long> attacks = state(player).attacks;
        long now = System.currentTimeMillis();
        attacks.addLast(now);
        while (!attacks.isEmpty() && now - attacks.peekFirst() > 1000) {
            attacks.removeFirst();
        }
        int limit = plugin.configs().main().getInt("anticheat.max-cps", 20);
        if (attacks.size() > limit) {
            plugin.sus().flag(player, "Core", "AutoClicker", attacks.size() + " CPS", 3);
            attacks.clear();
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMine(BlockBreakEvent event) {
        Player player = event.getPlayer();
        if (exempt(player)) {
            return;
        }
        State state = state(player);
        Material type = event.getBlock().getType();
        int sample = Math.max(20, plugin.configs().main().getInt("anticheat.xray.min-blocks-sampled", 200));
        if (type == Material.STONE || type == Material.DEEPSLATE || type == Material.TUFF) {
            state.stone++;
        } else if (type == Material.DIAMOND_ORE || type == Material.DEEPSLATE_DIAMOND_ORE) {
            state.diamonds++;
        } else if (type == Material.NETHERRACK) {
            state.netherrack++;
        } else if (type == Material.ANCIENT_DEBRIS) {
            state.debris++;
        } else {
            return;
        }
        if (state.stone + state.diamonds >= sample) {
            ratio(player, "Diamond", state.diamonds, state.stone + state.diamonds, "max-diamond-ratio", 0.08);
            state.stone = 0;
            state.diamonds = 0;
        }
        if (state.netherrack + state.debris >= sample) {
            ratio(player, "Debris", state.debris, state.netherrack + state.debris, "max-debris-ratio", 0.05);
            state.netherrack = 0;
            state.debris = 0;
        }
    }

    private void ratio(Player player, String ore, int found, int total, String key, double fallback) {
        double ratio = (double) found / total;
        if (ratio > plugin.configs().main().getDouble("anticheat.xray." + key, fallback)) {
            plugin.sus().flag(player, "Core", "X-Ray",
                    ore + " " + found + "/" + total + String.format(" (%.1f%%)", ratio * 100), 10);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJump(PlayerJumpEvent event) {
        state(event.getPlayer()).airborne = 0;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        if (!event.hasChangedPosition()) {
            return;
        }
        Player player = event.getPlayer();
        State state = state(player);
        long now = System.currentTimeMillis();
        if (exempt(player) || player.getAllowFlight() || player.isGliding() || player.isRiptiding()
                || player.isSwimming() || player.isInsideVehicle() || player.isClimbing()
                || player.hasPotionEffect(PotionEffectType.LEVITATION)
                || player.hasPotionEffect(PotionEffectType.SLOW_FALLING)) {
            state.airborne = 0;
            state.movedExemptUntil = now + 3000;
            return;
        }
        // Falling, knockback and recent elytra or vehicle use are not hovering.
        boolean falling = event.getTo().getY() - event.getFrom().getY() < -0.08;
        if (falling || now < state.movedExemptUntil || player.getNoDamageTicks() > 0 || supported(player)) {
            state.airborne = 0;
            return;
        }
        int limit = Math.max(20, plugin.configs().main().getInt("anticheat.flight-airborne-ticks", 60));
        if (++state.airborne > limit) {
            plugin.sus().flag(player, "Core", "Flight", state.airborne + " moves without support", 6);
            state.airborne = 0;
        }
    }

    /** Whether anything near the player's feet could be holding them up. */
    private static boolean supported(Player player) {
        BoundingBox box = player.getBoundingBox();
        for (double x : new double[]{box.getMinX() - 0.3, box.getCenterX(), box.getMaxX() + 0.3}) {
            for (double z : new double[]{box.getMinZ() - 0.3, box.getCenterZ(), box.getMaxZ() + 0.3}) {
                for (double y : new double[]{box.getMinY(), box.getMinY() - 0.6, box.getMinY() - 1.2}) {
                    Block block = player.getWorld().getBlockAt((int) Math.floor(x), (int) Math.floor(y),
                            (int) Math.floor(z));
                    if (!block.getType().isAir()) {
                        return true;
                    }
                }
            }
        }
        return player.getNearbyEntities(1, 1.5, 1).stream()
                .anyMatch(entity -> entity instanceof org.bukkit.entity.Boat
                        || entity instanceof org.bukkit.entity.Shulker);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onCrystalPlace(EntityPlaceEvent event) {
        if (event.getEntity() instanceof EnderCrystal && event.getPlayer() != null) {
            state(event.getPlayer()).crystalPlaced = System.nanoTime();
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onCrystalHit(EntityDamageByEntityEvent event) {
        if (event.getEntity() instanceof EnderCrystal && event.getDamager() instanceof Player player) {
            State state = state(player);
            long millis = (System.nanoTime() - state.crystalPlaced) / 1_000_000;
            if (state.crystalPlaced != 0
                    && millis < plugin.configs().main().getLong("anticheat.min-crystal-interval-millis", 40)) {
                plugin.sus().flag(player, "Core", "FastCrystal", "placed and hit in " + millis + "ms", 3);
            }
            state.crystalPlaced = 0;
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTotemPop(EntityResurrectEvent event) {
        if (event.getEntity() instanceof Player player && event.getHand() != null) {
            state(player).totemPopped = System.nanoTime();
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onSlotChange(PlayerInventorySlotChangeEvent event) {
        // Slot 40 is the off hand.
        if (event.getSlot() != 40 || event.getNewItemStack().getType() != Material.TOTEM_OF_UNDYING) {
            return;
        }
        State state = state(event.getPlayer());
        if (state.totemPopped == 0) {
            return;
        }
        long millis = (System.nanoTime() - state.totemPopped) / 1_000_000;
        state.totemPopped = 0;
        if (millis < plugin.configs().main().getLong("anticheat.min-totem-reequip-millis", 80)) {
            plugin.sus().flag(event.getPlayer(), "Core", "AutoTotem", "re-equipped in " + millis + "ms", 5);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        states.remove(event.getPlayer().getUniqueId());
    }
}
