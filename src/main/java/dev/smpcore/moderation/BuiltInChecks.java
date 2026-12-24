package dev.smpcore.moderation;

import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.player.PlayerVelocityEvent;
import org.bukkit.Location;
import dev.smpcore.util.Text;
import dev.smpcore.util.Bedrock;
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
 * The built-in anti-cheat: heuristics that alert staff, undo impossible movement and hits, and can kick
 * repeat offenders. A dedicated anti-cheat is more thorough.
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
        private final Deque<Long> violations = new ArrayDeque<>();
        private Location windowStart;
        private long windowStarted;
        private double travelled;
        private int fast;
        private Location safe;
        private long iceUntil;
        private int fakeGround;
    }

    private final SMPCorePlugin plugin;
    private final Map<UUID, State> states = new HashMap<>();

    BuiltInChecks(SMPCorePlugin plugin) {
        this.plugin = plugin;
    }

    private State state(Player player) {
        return states.computeIfAbsent(player.getUniqueId(), id -> new State());
    }

    private boolean setting(String key, boolean fallback) {
        return plugin.configs().main().getBoolean("anticheat." + key, fallback);
    }

    private boolean exempt(Player player) {
        return !setting("enabled", true)
                || player.getGameMode() == GameMode.CREATIVE || player.getGameMode() == GameMode.SPECTATOR
                || player.hasPermission("core.anticheat.bypass")
                // Two anti-cheats correcting the same movement would fight each other.
                || setting("defer-to-grim", true) && plugin.getServer().getPluginManager().isPluginEnabled("GrimAC")
                // Bedrock movement and aiming differ too much for these checks.
                || setting("skip-bedrock", true) && Bedrock.is(player);
    }

    /** Flags, and kicks after too many violations within a minute if that is turned on. */
    private void violation(Player player, String check, String details, int weight) {
        plugin.sus().flag(player, "Core", check, details, weight);
        int limit = plugin.configs().main().getInt("anticheat.kick-after-flags", 0);
        if (limit <= 0) {
            return;
        }
        Deque<Long> violations = state(player).violations;
        long now = System.currentTimeMillis();
        violations.addLast(now);
        while (!violations.isEmpty() && now - violations.peekFirst() > 60_000) {
            violations.removeFirst();
        }
        if (violations.size() >= limit) {
            violations.clear();
            // Kicking from inside a movement or attack event waits a tick.
            plugin.getServer().getScheduler().runTask(plugin,
                    () -> player.kick(Text.mm("<red>Kicked by the anti-cheat: " + check)));
        }
    }

    private void setback(Player player, Location to) {
        if (setting("setback", true) && to != null && to.getWorld().equals(player.getWorld())) {
            Location back = to.clone();
            back.setYaw(player.getLocation().getYaw());
            back.setPitch(player.getLocation().getPitch());
            plugin.getServer().getScheduler().runTask(plugin, () -> player.teleport(back));
        }
    }

    /** Forgets movement history, so server-made motion is not mistaken for cheating. */
    private void excuse(Player player, long millis) {
        State state = state(player);
        state.movedExemptUntil = Math.max(state.movedExemptUntil, System.currentTimeMillis() + millis);
        state.windowStart = null;
        state.airborne = 0;
        state.fast = 0;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onVelocity(PlayerVelocityEvent event) {
        excuse(event.getPlayer(), 2500);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        excuse(event.getPlayer(), 1500);
        state(event.getPlayer()).safe = null;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        excuse(event.getPlayer(), 3000);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRespawn(PlayerRespawnEvent event) {
        excuse(event.getPlayer(), 3000);
        state(event.getPlayer()).safe = null;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onAttack(PrePlayerAttackEntityEvent event) {
        Player player = event.getPlayer();
        if (exempt(player)) {
            return;
        }
        if (click(player) && setting("setback", true)) {
            event.setCancelled(true);
            return;
        }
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
            violation(player, "Reach", String.format("%.2f blocks", reach), 4);
            event.setCancelled(setting("setback", true));
            return;
        }
        Vector toTarget = box.getCenter().subtract(eye);
        // Nobody can hit something behind them; very close targets give unreliable angles.
        if (reach > 1.5 && toTarget.lengthSquared() > 0
                && player.getEyeLocation().getDirection().angle(toTarget) > Math.toRadians(100)) {
            violation(player, "KillAura", "hit a target behind them", 6);
            event.setCancelled(setting("setback", true));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onSwing(PlayerInteractEvent event) {
        if (event.getAction() == Action.LEFT_CLICK_AIR && !exempt(event.getPlayer())) {
            click(event.getPlayer());
        }
    }

    /** Records a click and says whether it was over the limit. */
    private boolean click(Player player) {
        Deque<Long> attacks = state(player).attacks;
        long now = System.currentTimeMillis();
        attacks.addLast(now);
        while (!attacks.isEmpty() && now - attacks.peekFirst() > 1000) {
            attacks.removeFirst();
        }
        int limit = plugin.configs().main().getInt("anticheat.max-cps", 20);
        if (attacks.size() > limit) {
            violation(player, "AutoClicker", attacks.size() + " CPS", 3);
            attacks.clear();
            return true;
        }
        return false;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMine(BlockBreakEvent event) {
        Player player = event.getPlayer();
        // Bedrock players can use x-ray packs too, so only the game mode and bypass matter here.
        if (!setting("enabled", true) || player.getGameMode() == GameMode.CREATIVE
                || player.hasPermission("core.anticheat.bypass")) {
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
            violation(player, "X-Ray",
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
                || player.isSwimming() || player.isInWater() || player.isInsideVehicle() || player.isClimbing()
                || player.hasPotionEffect(PotionEffectType.LEVITATION)
                || player.hasPotionEffect(PotionEffectType.SLOW_FALLING)
                || Tag.ITEMS_SPEARS.isTagged(player.getInventory().getItemInMainHand().getType())) {
            excuse(player, 3000);
            return;
        }
        if (now < state.movedExemptUntil) {
            return;
        }
        speed(player, state, event.getFrom(), event.getTo(), now);

        double rise = event.getTo().getY() - event.getFrom().getY();
        boolean supported = supported(player);
        if (supported) {
            state.safe = event.getTo().clone();
            state.airborne = 0;
            state.fakeGround = 0;
            return;
        }
        // A client claiming to stand on nothing is trying to avoid fall damage.
        @SuppressWarnings("deprecation")
        boolean claimsGround = player.isOnGround();
        if (claimsGround && rise < -0.3 && ++state.fakeGround > 4) {
            violation(player, "NoFall", "claimed to land in mid-air", 4);
            state.fakeGround = 0;
        }
        // Falling and recent knockback are not hovering.
        if (rise < -0.08 || player.getNoDamageTicks() > 0) {
            state.airborne = 0;
            return;
        }
        int limit = Math.max(20, plugin.configs().main().getInt("anticheat.flight-airborne-ticks", 60));
        if (++state.airborne > limit) {
            violation(player, "Flight", state.airborne + " moves without support", 6);
            setback(player, state.safe);
            state.airborne = 0;
        }
    }

    /** Averages ground speed over a second and acts after three fast seconds in a row. */
    private void speed(Player player, State state, Location from, Location to, long now) {
        for (int depth = 1; depth <= 2; depth++) {
            if (Tag.ICE.isTagged(to.getBlock().getRelative(0, -depth, 0).getType())) {
                state.iceUntil = now + 3000;
            }
        }
        if (state.windowStart == null || !state.windowStart.getWorld().equals(to.getWorld())
                || now - state.windowStarted > 2000) {
            state.windowStart = from.clone();
            state.windowStarted = now;
            state.travelled = 0;
        }
        state.travelled += Math.hypot(to.getX() - from.getX(), to.getZ() - from.getZ());
        long elapsed = now - state.windowStarted;
        if (elapsed < 1000) {
            return;
        }
        AttributeInstance attribute = player.getAttribute(Attribute.MOVEMENT_SPEED);
        // 0.13 is the sprinting value; speed effects and boots raise it.
        double boost = attribute == null ? 1 : Math.max(1, attribute.getValue() / 0.13);
        double limit = plugin.configs().main().getDouble("anticheat.max-speed", 11) * boost
                * (now < state.iceUntil ? 2.2 : 1);
        double speed = state.travelled * 1000 / elapsed;
        state.fast = speed > limit ? state.fast + 1 : 0;
        if (state.fast >= 3) {
            violation(player, "Speed", String.format("%.1f blocks a second", speed), 5);
            setback(player, state.windowStart);
            state.fast = 0;
        }
        state.windowStart = to.clone();
        state.windowStarted = now;
        state.travelled = 0;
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
                violation(player, "FastCrystal", "placed and hit in " + millis + "ms", 3);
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
            violation(event.getPlayer(), "AutoTotem", "re-equipped in " + millis + "ms", 5);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        states.remove(event.getPlayer().getUniqueId());
    }
}
