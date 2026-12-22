package dev.smpcore.spawner;

import dev.smpcore.Module;
import dev.smpcore.SMPCorePlugin;
import dev.smpcore.command.BaseCommand;
import dev.smpcore.config.ConfigManager.ConfigFile;
import dev.smpcore.database.DatabaseManager;
import dev.smpcore.market.SaleService;
import dev.smpcore.menu.Menu;
import dev.smpcore.util.BlockKey;
import dev.smpcore.util.Formats;
import dev.smpcore.util.Items;
import dev.smpcore.util.Messages;
import dev.smpcore.util.Text;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.block.Block;
import org.bukkit.block.CreatureSpawner;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.SpawnerSpawnEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/** Stacked spawners that generate loot into their own storage instead of spawning mobs. */
public final class SpawnerFeature extends BaseCommand implements Module, Listener {

    private static final long FLUSH_TICKS = 20L * 30;
    private static final int STORAGE_SLOTS = 45;

    private final Map<String, SpawnerType> types = new LinkedHashMap<>();
    private final Map<BlockKey, Spawner> spawners = new HashMap<>();
    private long nextId = 1;
    private int maxStack;
    private int itemsPerSpawner;
    private int breakBatch;
    private int maxGroundStacks;
    private boolean requireLoadedChunk;
    private double hologramHeight;
    private String hologramFormat;

    public SpawnerFeature(SMPCorePlugin plugin) {
        super(plugin);
    }

    @Override
    public void enable() {
        loadConfig();
        loadSpawners();
        register("spawner");
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        long interval = Math.max(1, plugin.configs().get(ConfigFile.SPAWNERS)
                .getLong("settings.interval-seconds", 10)) * 20L;
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::generate, interval, interval);
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::flush, FLUSH_TICKS, FLUSH_TICKS);
        spawners.values().forEach(this::updateHologram);
    }

    @Override
    public void disable() {
        flush();
        spawners.values().forEach(this::removeHologram);
    }

    public SpawnerType type(String id) {
        return id == null ? null : types.get(id.toUpperCase(Locale.ROOT));
    }

    public boolean isSpawner(Block block) {
        return block.getType() == Material.SPAWNER && spawners.containsKey(BlockKey.of(block));
    }

    private void loadConfig() {
        ConfigurationSection config = plugin.configs().get(ConfigFile.SPAWNERS);
        maxStack = Math.max(1, config.getInt("settings.max-stack", 128));
        itemsPerSpawner = Math.max(1, config.getInt("settings.max-items-per-spawner", 1728));
        breakBatch = Math.clamp(config.getInt("settings.break-batch", 64), 1, 64);
        maxGroundStacks = Math.clamp(config.getInt("settings.max-ground-stacks", 256), 1, 2000);
        requireLoadedChunk = config.getBoolean("settings.require-loaded-chunk", false);
        hologramHeight = config.getDouble("settings.hologram.height", 1.35);
        hologramFormat = config.getString("settings.hologram.format",
                "<gold><bold><count>x <yellow><name> <dark_gray>| <green><items> Items");

        types.clear();
        ConfigurationSection section = config.getConfigurationSection("types");
        if (section == null) {
            return;
        }
        for (String key : section.getKeys(false)) {
            String id = key.toUpperCase(Locale.ROOT);
            EntityType entity;
            try {
                entity = EntityType.valueOf(section.getString(key + ".entity-type", id).toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException exception) {
                plugin.getLogger().warning("spawners.yml: " + key + " has no matching entity type.");
                continue;
            }
            List<SpawnerType.Loot> loot = new ArrayList<>();
            for (Map<?, ?> entry : section.getMapList(key + ".loot")) {
                Material material = Material.matchMaterial(String.valueOf(entry.get("material")));
                if (material == null || !material.isItem()) {
                    plugin.getLogger().warning("spawners.yml: unknown loot material in " + key + ".");
                    continue;
                }
                int min = Math.max(0, number(entry.get("min"), 1).intValue());
                int max = Math.max(min, number(entry.get("max"), min).intValue());
                loot.add(new SpawnerType.Loot(material, min, max,
                        Math.clamp(number(entry.get("chance"), 1).doubleValue(), 0, 1)));
            }
            types.put(id, new SpawnerType(id, section.getString(key + ".display-name", id), entity, loot));
        }
    }

    private static Number number(Object value, Number fallback) {
        return value instanceof Number number ? number : fallback;
    }

    // Persistence

    private void loadSpawners() {
        record Row(long id, BlockKey position, String type, int count, Map<Material, Long> drops) {
        }
        List<Row> rows = plugin.database().transaction(connection -> {
            Map<Long, Row> loaded = new LinkedHashMap<>();
            try (PreparedStatement statement = DatabaseManager.prepare(connection,
                    "SELECT id, world, x, y, z, type, stack_count FROM spawners");
                 ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    loaded.put(result.getLong(1), new Row(result.getLong(1),
                            new BlockKey(result.getString(2), result.getInt(3), result.getInt(4), result.getInt(5)),
                            result.getString(6), result.getInt(7), new EnumMap<>(Material.class)));
                }
            }
            try (PreparedStatement statement = DatabaseManager.prepare(connection,
                    "SELECT spawner_id, material, amount FROM spawner_drops");
                 ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    Row row = loaded.get(result.getLong(1));
                    Material material = Material.matchMaterial(result.getString(2));
                    if (row != null && material != null) {
                        row.drops().put(material, result.getLong(3));
                    }
                }
            }
            return List.copyOf(loaded.values());
        }).join();

        for (Row row : rows) {
            nextId = Math.max(nextId, row.id() + 1);
            SpawnerType type = type(row.type());
            if (type == null) {
                plugin.getLogger().warning("A spawner of unknown type " + row.type() + " was left untouched.");
                continue;
            }
            Spawner spawner = new Spawner(row.id(), row.position(), type, row.count());
            spawner.drops.putAll(row.drops());
            spawners.put(row.position(), spawner);
        }
    }

    /** Writes a spawner. While it is locked, the pending sale owns the stored contents. */
    private void save(Spawner spawner) {
        long id = spawner.id;
        BlockKey at = spawner.position;
        String type = spawner.type.id();
        int count = spawner.count;
        Map<Material, Long> drops = spawner.locked ? null : new EnumMap<>(spawner.drops);
        spawner.dirty = spawner.locked;
        plugin.database().transaction(connection -> {
            DatabaseManager.execute(connection, """
                    INSERT INTO spawners (id, world, x, y, z, type, stack_count) VALUES (?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT(id) DO UPDATE SET stack_count = excluded.stack_count""",
                    id, at.world(), at.x(), at.y(), at.z(), type, count);
            if (drops != null) {
                writeDrops(connection, id, drops);
            }
            return null;
        });
    }

    private static void writeDrops(Connection connection, long id, Map<Material, Long> drops) throws SQLException {
        DatabaseManager.execute(connection, "DELETE FROM spawner_drops WHERE spawner_id = ?", id);
        for (Map.Entry<Material, Long> entry : drops.entrySet()) {
            DatabaseManager.execute(connection,
                    "INSERT INTO spawner_drops (spawner_id, material, amount) VALUES (?, ?, ?)",
                    id, entry.getKey().name(), entry.getValue());
        }
    }

    private void flush() {
        spawners.values().stream().filter(spawner -> spawner.dirty).forEach(this::save);
    }

    private void remove(Spawner spawner) {
        removeHologram(spawner);
        spawners.remove(spawner.position);
        plugin.database().update("DELETE FROM spawners WHERE id = ?", spawner.id);
    }

    // Loot and holograms

    private void generate() {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        for (Spawner spawner : List.copyOf(spawners.values())) {
            Block block = spawner.position.loadedBlock();
            if (block == null && requireLoadedChunk) {
                continue;
            }
            if (block != null && block.getType() != Material.SPAWNER) {
                // Removed by something that bypasses events, such as a world editor.
                remove(spawner);
                continue;
            }
            long room = (long) itemsPerSpawner * spawner.count - spawner.storedItems();
            if (room <= 0) {
                continue;
            }
            for (SpawnerType.Loot loot : spawner.type.loot()) {
                long produced = 0;
                for (int i = 0; i < spawner.count; i++) {
                    if (random.nextDouble() < loot.chance()) {
                        produced += random.nextInt(loot.min(), loot.max() + 1);
                    }
                }
                produced = Math.min(produced, room);
                if (produced > 0) {
                    spawner.drops.merge(loot.material(), produced, Long::sum);
                    spawner.dirty = true;
                    room -= produced;
                }
            }
            updateHologram(spawner);
        }
    }

    private void updateHologram(Spawner spawner) {
        Block block = spawner.position.loadedBlock();
        if (block == null || !plugin.isEnabled()) {
            return;
        }
        Entity existing = spawner.hologram == null ? null : plugin.getServer().getEntity(spawner.hologram);
        TextDisplay display;
        if (existing instanceof TextDisplay found && found.isValid()) {
            display = found;
        } else {
            Location location = block.getLocation().add(0.5, hologramHeight, 0.5);
            display = block.getWorld().spawn(location, TextDisplay.class, entity -> {
                // Never saved with the chunk, so stale holograms cannot be left behind.
                entity.setPersistent(false);
                entity.setBillboard(Display.Billboard.CENTER);
            });
            spawner.hologram = display.getUniqueId();
        }
        display.text(Text.mm(hologramFormat,
                Placeholder.unparsed("count", Formats.number(spawner.count)),
                Placeholder.unparsed("name", spawner.type.displayName()),
                Placeholder.unparsed("items", Formats.number(spawner.storedItems()))));
    }

    private void removeHologram(Spawner spawner) {
        Entity existing = spawner.hologram == null ? null : plugin.getServer().getEntity(spawner.hologram);
        if (existing != null) {
            existing.remove();
        }
        spawner.hologram = null;
    }

    private static void configureBlock(Block block, SpawnerType type) {
        if (block.getState() instanceof CreatureSpawner state) {
            state.setSpawnedType(type.entity());
            // No player is ever close enough, so vanilla never even tries to spawn.
            state.setRequiredPlayerRange(0);
            state.update(true, false);
        }
    }

    @EventHandler
    public void onChunkLoad(ChunkLoadEvent event) {
        List<Spawner> inChunk = spawners.values().stream()
                .filter(spawner -> spawner.position.world().equals(event.getWorld().getName())
                        && spawner.position.x() >> 4 == event.getChunk().getX()
                        && spawner.position.z() >> 4 == event.getChunk().getZ())
                .toList();
        if (!inChunk.isEmpty()) {
            plugin.getServer().getScheduler().runTask(plugin, () -> inChunk.forEach(spawner -> {
                if (spawners.get(spawner.position) == spawner) {
                    updateHologram(spawner);
                }
            }));
        }
    }

    // Placing, stacking and mining

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        String typeId = SpawnerItems.typeId(event.getItemInHand());
        if (typeId == null) {
            return;
        }
        SpawnerType type = type(typeId);
        if (type == null) {
            event.setCancelled(true);
            Messages.send(event.getPlayer(), "<red>That spawner type is disabled.");
            return;
        }
        Block block = event.getBlockPlaced();
        Spawner spawner = new Spawner(nextId++, BlockKey.of(block), type, 1);
        Spawner previous = spawners.put(spawner.position, spawner);
        if (previous != null) {
            removeHologram(previous);
            plugin.database().update("DELETE FROM spawners WHERE id = ?", previous.id);
        }
        save(spawner);
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (spawners.get(spawner.position) == spawner) {
                configureBlock(block, type);
                updateHologram(spawner);
            }
        });
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onInteract(PlayerInteractEvent event) {
        Block block = event.getClickedBlock();
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK || block == null || !isSpawner(block)
                || event.useInteractedBlock() == Event.Result.DENY) {
            return;
        }
        Player player = event.getPlayer();
        ItemStack held = event.getItem();
        String typeId = SpawnerItems.typeId(held);
        // Sneaking with another block places it against the spawner, as in vanilla.
        if (player.isSneaking() && typeId == null && held != null) {
            return;
        }
        event.setCancelled(true);
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        Spawner spawner = spawners.get(BlockKey.of(block));
        if (typeId != null && typeId.equals(spawner.type.id())) {
            stack(player, spawner, held);
        } else {
            plugin.menus().open(player, new StorageMenu(player, spawner));
        }
    }

    private void stack(Player player, Spawner spawner, ItemStack held) {
        int added = Math.min(maxStack - spawner.count, player.isSneaking() ? held.getAmount() : 1);
        if (added <= 0) {
            Messages.send(player, "<red>This spawner is at the maximum stack of " + maxStack + ".");
            return;
        }
        held.setAmount(held.getAmount() - added);
        spawner.count += added;
        save(spawner);
        updateHologram(spawner);
        player.sendActionBar(Text.mm("<green>Stacked to <yellow>" + spawner.count + "x"));
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        Block block = event.getBlock();
        if (!isSpawner(block)) {
            return;
        }
        Player player = event.getPlayer();
        Spawner spawner = spawners.get(BlockKey.of(block));
        if (!Tag.ITEMS_PICKAXES.isTagged(player.getInventory().getItemInMainHand().getType())) {
            event.setCancelled(true);
            Messages.send(player, "<red>Use a pickaxe to collect spawners.");
            return;
        }
        if (spawner.locked) {
            event.setCancelled(true);
            return;
        }
        int taken = player.isSneaking() ? 1 : Math.min(breakBatch, spawner.count);
        Location center = block.getLocation().add(0.5, 0.5, 0.5);
        event.setDropItems(false);
        event.setExpToDrop(0);
        block.getWorld().dropItemNaturally(center, SpawnerItems.create(spawner.type, taken));
        if (taken < spawner.count) {
            event.setCancelled(true);
            spawner.count -= taken;
            save(spawner);
            updateHologram(spawner);
            return;
        }
        Map<Material, Long> remainder = dropOnGround(center, spawner.drops);
        remove(spawner);
        if (!remainder.isEmpty()) {
            UUID id = player.getUniqueId();
            plugin.database().transaction(connection -> {
                for (Map.Entry<Material, Long> entry : remainder.entrySet()) {
                    SaleService.addClaim(connection, id, entry.getKey(), entry.getValue());
                }
                return null;
            });
            Messages.send(player, "<yellow>Too much loot to drop safely; the rest is in "
                    + "<click:run_command:'/order'><gold>/order</click> under Claim Fulfilled Items.");
        }
    }

    /** Drops a bounded number of stacks and returns what did not fit within that bound. */
    private Map<Material, Long> dropOnGround(Location location, Map<Material, Long> items) {
        Map<Material, Long> remainder = new EnumMap<>(Material.class);
        int stacks = 0;
        for (Map.Entry<Material, Long> entry : items.entrySet()) {
            long left = entry.getValue();
            while (left > 0 && stacks < maxGroundStacks) {
                int amount = (int) Math.min(left, entry.getKey().getMaxStackSize());
                location.getWorld().dropItemNaturally(location, ItemStack.of(entry.getKey(), amount));
                left -= amount;
                stacks++;
            }
            if (left > 0) {
                remainder.put(entry.getKey(), left);
            }
        }
        return remainder;
    }

    // Protection

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onSpawn(SpawnerSpawnEvent event) {
        if (event.getSpawner() != null && isSpawner(event.getSpawner().getBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        event.blockList().removeIf(this::isSpawner);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        event.blockList().removeIf(this::isSpawner);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onEntityChange(EntityChangeBlockEvent event) {
        if (isSpawner(event.getBlock())) {
            event.setCancelled(true);
        }
    }

    // Storage actions

    private boolean usable(Player player, Spawner spawner) {
        if (spawners.get(spawner.position) != spawner) {
            plugin.getServer().getScheduler().runTask(plugin, () -> player.closeInventory());
            return false;
        }
        return !spawner.locked;
    }

    private void takeToInventory(Player player, Spawner spawner) {
        if (!usable(player, spawner)) {
            return;
        }
        long moved = 0;
        for (Material material : List.copyOf(spawner.drops.keySet())) {
            long left = spawner.drops.get(material);
            while (left > 0) {
                int amount = (int) Math.min(left, material.getMaxStackSize());
                int rejected = player.getInventory().addItem(ItemStack.of(material, amount)).values().stream()
                        .mapToInt(ItemStack::getAmount).sum();
                left -= amount - rejected;
                moved += amount - rejected;
                if (rejected > 0) {
                    break;
                }
            }
            if (left > 0) {
                spawner.drops.put(material, left);
            } else {
                spawner.drops.remove(material);
            }
        }
        finishRemoval(spawner);
        Messages.send(player, "<green>Moved " + Formats.number(moved) + " items into your inventory.");
    }

    private void dropAll(Player player, Spawner spawner) {
        if (!usable(player, spawner) || spawner.drops.isEmpty()) {
            return;
        }
        Map<Material, Long> remainder = dropOnGround(player.getLocation(), spawner.drops);
        spawner.drops.clear();
        spawner.drops.putAll(remainder);
        finishRemoval(spawner);
        if (!remainder.isEmpty()) {
            Messages.send(player, "<yellow>Some loot stayed in storage; drop again to get more.");
        }
    }

    private void finishRemoval(Spawner spawner) {
        save(spawner);
        updateHologram(spawner);
    }

    private void sellAll(Player player, Spawner spawner) {
        if (!usable(player, spawner)) {
            return;
        }
        if (spawner.drops.isEmpty()) {
            Messages.send(player, "<red>The storage is empty.");
            return;
        }
        // The contents leave memory before the sale is queued, so no second click can sell them.
        Map<Material, Long> taken = new EnumMap<>(spawner.drops);
        spawner.drops.clear();
        spawner.locked = true;
        updateHologram(spawner);
        UUID seller = player.getUniqueId();
        plugin.tasks().then(plugin.economy().execute(ledger -> {
            SaleService.Result result = plugin.sales().sell(ledger, seller, taken);
            writeDrops(ledger.connection(), spawner.id, result.unsold());
            return result;
        }), result -> {
            spawner.locked = false;
            spawner.addDrops(result.unsold());
            updateHologram(spawner);
            if (player.isOnline()) {
                plugin.sales().announce(player, result);
            }
        }, failure -> {
            spawner.locked = false;
            spawner.addDrops(taken);
            updateHologram(spawner);
            Messages.error(player, failure);
        });
    }

    private final class StorageMenu extends Menu {

        private final Player player;
        private final Spawner spawner;

        StorageMenu(Player player, Spawner spawner) {
            super(6, Text.mm("<dark_gray><name> Storage", Placeholder.unparsed("name", spawner.type.displayName())));
            this.player = player;
            this.spawner = spawner;
            render();
        }

        @Override
        public void tick() {
            render();
        }

        private void render() {
            clear();
            int slot = 0;
            for (Map.Entry<Material, Long> entry : spawner.drops.entrySet()) {
                if (slot >= STORAGE_SLOTS) {
                    break;
                }
                Material material = entry.getKey();
                long amount = entry.getValue();
                long price = plugin.prices().sellCents(material);
                button(slot++, Items.icon(
                        ItemStack.of(material, (int) Math.min(amount, material.getMaxStackSize())), null,
                        List.of(Items.line("<gray>Stored: <white>" + Formats.number(amount)),
                                Items.line(price > 0
                                        ? "<gray>Sell value: <green>" + Formats.money(price * amount)
                                        : "<dark_gray>Not bought by the server"))), null);
            }
            button(45, Items.icon(Material.SPAWNER, "<yellow>" + spawner.count + "x " + spawner.type.displayName(),
                    "<gray>Stored: <white>" + Formats.number(spawner.storedItems()) + "<gray> / <white>"
                            + Formats.number((long) itemsPerSpawner * spawner.count)), null);
            button(47, Items.icon(Material.HOPPER, "<yellow><bold>Drop All Items",
                    "<yellow>Left-click <gray>to move into your inventory",
                    "<yellow>Right-click <gray>to drop on the ground"), click -> {
                        if (click == ClickType.LEFT) {
                            takeToInventory(player, spawner);
                        } else if (click == ClickType.RIGHT) {
                            dropAll(player, spawner);
                        }
                        render();
                    });
            button(49, Items.icon(Material.BARRIER, "<red><bold>Close"),
                    click -> plugin.getServer().getScheduler().runTask(plugin, () -> player.closeInventory()));
            button(51, Items.icon(Material.EMERALD, "<green><bold>Sell All Contents",
                    "<gray>Buy orders that pay more are filled first"), click -> {
                        sellAll(player, spawner);
                        render();
                    });
        }
    }

    // /spawner give

    @Override
    protected boolean run(CommandSender sender, String command, String[] args) {
        if (args.length < 3 || args.length > 4 || !args[0].equalsIgnoreCase("give")) {
            return false;
        }
        SpawnerType type = type(args[2]);
        if (type == null) {
            Messages.send(sender, "<red>Unknown spawner type.");
            return true;
        }
        int amount = 1;
        if (args.length == 4) {
            try {
                amount = Integer.parseInt(args[3]);
            } catch (NumberFormatException exception) {
                return false;
            }
        }
        if (amount < 1 || amount > 2304) {
            Messages.send(sender, "<red>The amount must be between 1 and 2304.");
            return true;
        }
        int total = amount;
        withPlayer(sender, args[1], target -> {
            List<ItemStack> items = new ArrayList<>();
            for (int left = total; left > 0; left -= 64) {
                items.add(SpawnerItems.create(type, Math.min(64, left)));
            }
            plugin.delivery().give(target.uuid(), items);
            Messages.send(sender, "<green>Gave <name> " + total + "x <type>.",
                    Messages.value("name", target.name()), Messages.value("type", type.displayName()));
        });
        return true;
    }

    @Override
    protected List<String> suggest(CommandSender sender, String command, String[] args) {
        return switch (args.length) {
            case 1 -> List.of("give");
            case 2 -> onlineNames(sender);
            case 3 -> types.keySet().stream().map(id -> id.toLowerCase(Locale.ROOT)).toList();
            default -> List.of();
        };
    }

    /** A new spawner item of the given type, or null if the type is unknown. */
    public ItemStack createItem(String typeId, int amount) {
        SpawnerType type = type(typeId);
        return type == null ? null : SpawnerItems.create(type, amount);
    }
}
