package dev.smpcore.item.shard;

import dev.smpcore.SMPCorePlugin;
import dev.smpcore.item.ShardTags;
import org.bukkit.Color;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Tag;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.TileState;
import org.bukkit.block.data.type.Leaves;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.CrafterCraftEvent;
import org.bukkit.event.inventory.PrepareGrindstoneEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Vector;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Area mining, tree felling, the elytra trail, and keeping shard items from being turned permanent. */
final class ShardAbilities implements Listener {

    private static final int MAX_TREE_BLOCKS = 128;
    private static final int MAX_LEAF_REACH = 4;

    private final SMPCorePlugin plugin;
    private final Map<UUID, BlockFace> minedFace = new HashMap<>();
    /** Players whose extra blocks are being broken, so those breaks do not trigger more. */
    private final Set<UUID> breaking = new HashSet<>();

    ShardAbilities(SMPCorePlugin plugin) {
        this.plugin = plugin;
    }

    void start() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::trail, 2L, 2L);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onHit(PlayerInteractEvent event) {
        if (event.getAction() == Action.LEFT_CLICK_BLOCK) {
            minedFace.put(event.getPlayer().getUniqueId(), event.getBlockFace());
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        minedFace.remove(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        Player player = event.getPlayer();
        if (breaking.contains(player.getUniqueId())) {
            return;
        }
        ShardItemType type = ShardItems.typeOf(player.getInventory().getItemInMainHand());
        if (type == null) {
            return;
        }
        Block center = event.getBlock();
        // Collecting a spawner or container must not tear up its surroundings.
        if (center.getState(false) instanceof TileState) {
            return;
        }
        List<Block> extra = switch (type) {
            case PICKAXE -> area(player, center, Tag.MINEABLE_PICKAXE);
            case SHOVEL -> area(player, center, Tag.MINEABLE_SHOVEL);
            case AXE -> Tag.LOGS.isTagged(center.getType()) ? tree(center) : List.of();
            default -> List.of();
        };
        if (extra.isEmpty()) {
            return;
        }
        // After this event, so the block being mined is gone before its neighbours.
        plugin.getServer().getScheduler().runTask(plugin, () -> breakAll(player, type, extra));
    }

    private void breakAll(Player player, ShardItemType type, List<Block> blocks) {
        UUID id = player.getUniqueId();
        breaking.add(id);
        try {
            for (Block block : blocks) {
                // Stop if the tool was swapped away or has just expired.
                ItemStack tool = player.getInventory().getItemInMainHand();
                if (!player.isOnline() || ShardItems.typeOf(tool) != type || ShardTags.isExpired(tool)) {
                    break;
                }
                if (breakable(block)) {
                    // Fires its own BlockBreakEvent for protection plugins and applies enchantments.
                    player.breakBlock(block);
                }
            }
        } finally {
            breaking.remove(id);
        }
    }

    private boolean breakable(Block block) {
        return !block.isEmpty() && !block.isLiquid() && block.getType().getHardness() >= 0
                && !(block.getState(false) instanceof TileState)
                && !plugin.crates().isCrate(block);
    }

    private List<Block> area(Player player, Block center, Tag<Material> tag) {
        if (!tag.isTagged(center.getType())) {
            return List.of();
        }
        BlockFace face = minedFace.get(player.getUniqueId());
        if (face == null) {
            float pitch = player.getLocation().getPitch();
            face = Math.abs(pitch) > 45 ? BlockFace.UP : player.getFacing();
        }
        boolean horizontal = face == BlockFace.UP || face == BlockFace.DOWN;
        boolean alongZ = face == BlockFace.NORTH || face == BlockFace.SOUTH;
        List<Block> blocks = new ArrayList<>(8);
        for (int first = -1; first <= 1; first++) {
            for (int second = -1; second <= 1; second++) {
                if (first == 0 && second == 0) {
                    continue;
                }
                Block block = horizontal ? center.getRelative(first, 0, second)
                        : alongZ ? center.getRelative(first, second, 0)
                        : center.getRelative(0, second, first);
                if (tag.isTagged(block.getType()) && breakable(block)) {
                    blocks.add(block);
                }
            }
        }
        return blocks;
    }

    /**
     * The connected logs and their leaves, nearest first. Returns nothing unless natural leaves are
     * attached, so that log walls and cabins are not demolished.
     */
    private List<Block> tree(Block origin) {
        record Node(Block block, int leafSteps) {
        }
        Set<Block> found = new LinkedHashSet<>();
        Deque<Node> queue = new ArrayDeque<>();
        queue.add(new Node(origin, 0));
        found.add(origin);
        boolean natural = false;
        while (!queue.isEmpty() && found.size() < MAX_TREE_BLOCKS) {
            Node node = queue.poll();
            for (int x = -1; x <= 1; x++) {
                for (int y = -1; y <= 1; y++) {
                    for (int z = -1; z <= 1; z++) {
                        Block next = node.block().getRelative(x, y, z);
                        if (found.size() >= MAX_TREE_BLOCKS || found.contains(next)) {
                            continue;
                        }
                        Material material = next.getType();
                        // Logs are only followed from logs, never through a neighbouring canopy.
                        if (node.leafSteps() == 0 && Tag.LOGS.isTagged(material)) {
                            found.add(next);
                            queue.add(new Node(next, 0));
                        } else if (node.leafSteps() < MAX_LEAF_REACH && isNaturalFoliage(next)) {
                            natural = true;
                            found.add(next);
                            queue.add(new Node(next, node.leafSteps() + 1));
                        }
                    }
                }
            }
        }
        if (!natural) {
            return List.of();
        }
        found.remove(origin);
        return List.copyOf(found);
    }

    private static boolean isNaturalFoliage(Block block) {
        if (block.getBlockData() instanceof Leaves leaves) {
            return !leaves.isPersistent();
        }
        return Tag.WART_BLOCKS.isTagged(block.getType()) || block.getType() == Material.SHROOMLIGHT;
    }

    private void trail() {
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            if (!player.isGliding()
                    || ShardItems.typeOf(player.getInventory().getChestplate()) != ShardItemType.ELYTRA) {
                continue;
            }
            Vector behind = player.getVelocity().normalize().multiply(-0.8);
            player.getWorld().spawnParticle(Particle.DUST, player.getLocation().add(behind), 6,
                    0.2, 0.2, 0.2, 0, new Particle.DustOptions(Color.fromRGB(0x9A5CC6), 1.3f));
        }
    }

    // Combining two tools in a grid or grindstone yields a fresh item without the timer.

    @EventHandler
    public void onPrepareCraft(PrepareItemCraftEvent event) {
        if (Arrays.stream(event.getInventory().getMatrix()).anyMatch(ShardTags::isShardItem)) {
            event.getInventory().setResult(null);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onCrafter(CrafterCraftEvent event) {
        if (event.getBlock().getState(false) instanceof org.bukkit.block.Crafter crafter
                && Arrays.stream(crafter.getInventory().getContents()).anyMatch(ShardTags::isShardItem)) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onGrindstone(PrepareGrindstoneEvent event) {
        ItemStack upper = event.getInventory().getUpperItem();
        ItemStack lower = event.getInventory().getLowerItem();
        boolean combining = upper != null && !upper.isEmpty() && lower != null && !lower.isEmpty();
        if (combining && (ShardTags.isShardItem(upper) || ShardTags.isShardItem(lower))) {
            event.setResult(null);
        }
    }
}
