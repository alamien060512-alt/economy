package dev.smpcore.crate;

import dev.smpcore.Module;
import dev.smpcore.SMPCorePlugin;
import dev.smpcore.command.BaseCommand;
import dev.smpcore.config.ConfigManager.ConfigFile;
import dev.smpcore.database.DatabaseManager;
import dev.smpcore.economy.DeliveryService;
import dev.smpcore.item.shard.ShardItemType;
import dev.smpcore.menu.Menu;
import dev.smpcore.util.BlockKey;
import dev.smpcore.util.Formats;
import dev.smpcore.util.Items;
import dev.smpcore.util.Messages;
import dev.smpcore.util.Text;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.Particle;
import org.bukkit.Tag;
import org.bukkit.block.Block;
import org.bukkit.block.ShulkerBox;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitTask;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** Virtual-key crates, their shulker box blocks, /crate, /crateadmin and /keyall. */
public final class CrateFeature extends BaseCommand implements Module, Listener {

    private final Map<String, Crate> crates = new LinkedHashMap<>();
    private final Map<BlockKey, String> blocks = new HashMap<>();
    private final Map<UUID, Roll> rolls = new HashMap<>();
    private final java.util.Set<UUID> opening = new java.util.HashSet<>();
    /** How many running animations hold each lid open. */
    private final Map<BlockKey, Integer> openLids = new HashMap<>();
    private BukkitTask automaticKeyAll;
    private BukkitTask particles;
    private int frame;

    public CrateFeature(SMPCorePlugin plugin) {
        super(plugin);
    }

    @Override
    public void enable() {
        loadCrates();
        loadBlocks();
        register("crate", "crateadmin", "keyall");
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        particles = plugin.getServer().getScheduler().runTaskTimer(plugin, this::idleParticles, 20L, 3L);
        ConfigurationSection config = plugin.configs().main();
        if (config.getBoolean("keyall.automatic.enabled")) {
            Crate crate = crate(config.getString("keyall.automatic.crate", "vote"));
            if (crate == null) {
                plugin.getLogger().warning("config.yml: keyall.automatic.crate does not exist.");
            } else {
                long period = Math.max(1, config.getLong("keyall.automatic.interval-minutes", 120)) * 1200L;
                long amount = Math.max(1, config.getLong("keyall.automatic.amount", 1));
                automaticKeyAll = plugin.getServer().getScheduler()
                        .runTaskTimer(plugin, () -> keyAll(crate, amount), period, period);
            }
        }
    }

    @Override
    public void disable() {
        if (particles != null) {
            particles.cancel();
        }
        if (automaticKeyAll != null) {
            automaticKeyAll.cancel();
        }
        List.copyOf(rolls.values()).forEach(Roll::finish);
    }

    public Crate crate(String id) {
        return id == null ? null : crates.get(id.toLowerCase(Locale.ROOT));
    }

    public boolean isCrate(Block block) {
        return Tag.SHULKER_BOXES.isTagged(block.getType()) && blocks.containsKey(BlockKey.of(block));
    }

    private void loadCrates() {
        crates.clear();
        ConfigurationSection section = plugin.configs().get(ConfigFile.CRATES).getConfigurationSection("crates");
        if (section == null) {
            return;
        }
        for (String key : section.getKeys(false)) {
            List<Crate.Reward> rewards = new ArrayList<>();
            for (Map<?, ?> entry : section.getMapList(key + ".rewards")) {
                Crate.Reward reward = parseReward(entry);
                if (reward == null) {
                    plugin.getLogger().warning("crates.yml: skipped an invalid reward in " + key + ": " + entry);
                } else {
                    rewards.add(reward);
                }
            }
            if (rewards.isEmpty()) {
                plugin.getLogger().warning("crates.yml: " + key + " has no rewards and was skipped.");
                continue;
            }
            String id = key.toLowerCase(Locale.ROOT);
            crates.put(id, new Crate(id, section.getString(key + ".display-name", key),
                    itemMaterial(section.getString(key + ".icon"), Material.TRIPWIRE_HOOK), List.copyOf(rewards)));
        }
    }

    private static Crate.Reward parseReward(Map<?, ?> entry) {
        Crate.RewardType type;
        try {
            type = Crate.RewardType.valueOf(String.valueOf(entry.get("type")).toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            return null;
        }
        int weight = entry.get("weight") instanceof Number number ? number.intValue() : 0;
        double rawAmount = entry.get("amount") instanceof Number number ? number.doubleValue() : 1;
        long amount = type == Crate.RewardType.MONEY ? Formats.toCents(rawAmount) : (long) rawAmount;
        Material material = entry.get("material") == null ? null
                : Material.matchMaterial(String.valueOf(entry.get("material")));
        String target = type == Crate.RewardType.KEY ? String.valueOf(entry.get("crate")).toLowerCase(Locale.ROOT)
                : type == Crate.RewardType.COMMAND ? String.valueOf(entry.get("command")) : null;
        ShardItemType item = type == Crate.RewardType.SHARD_ITEM
                ? ShardItemType.byId(String.valueOf(entry.get("item"))) : null;
        boolean valid = weight > 0 && amount > 0
                && (type != Crate.RewardType.ITEM || material != null && material.isItem())
                && (type != Crate.RewardType.SHARD_ITEM || item != null);
        if (!valid) {
            return null;
        }
        Material icon = itemMaterial(entry.get("icon") == null ? null : String.valueOf(entry.get("icon")),
                material == null ? Material.PAPER : material);
        String name = entry.get("name") == null ? type.name() : String.valueOf(entry.get("name"));
        return new Crate.Reward(type, weight, icon, name, material, amount, target, item);
    }

    private static Material itemMaterial(String name, Material fallback) {
        Material material = name == null ? null : Material.matchMaterial(name);
        return material != null && material.isItem() ? material : fallback;
    }

    private void loadBlocks() {
        blocks.clear();
        blocks.putAll(plugin.database().transaction(connection -> {
            Map<BlockKey, String> loaded = new HashMap<>();
            try (PreparedStatement statement = DatabaseManager.prepare(connection,
                    "SELECT world, x, y, z, crate FROM crate_blocks");
                 ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    loaded.put(new BlockKey(result.getString(1), result.getInt(2), result.getInt(3),
                            result.getInt(4)), result.getString(5));
                }
            }
            return loaded;
        }).join());
    }

    // Effects

    /** The crates.yml color of a crate, or one picked from its id. */
    private Color color(String id) {
        String text = plugin.configs().get(ConfigFile.CRATES).getString("crates." + id + ".color", "");
        if (text.matches("#[0-9a-fA-F]{6}")) {
            return Color.fromRGB(Integer.parseInt(text.substring(1), 16));
        }
        return switch (id) {
            case "vote" -> Color.fromRGB(0x55FF55);
            case "shard" -> Color.fromRGB(0xC855FF);
            case "mythic" -> Color.fromRGB(0xFFAA00);
            default -> Color.fromRGB(0x55FFFF);
        };
    }

    /** A turning double ring around each crate that someone is close enough to see. */
    private void idleParticles() {
        if (!plugin.configs().main().getBoolean("crates.idle-particles", true)) {
            return;
        }
        frame++;
        blocks.forEach((key, id) -> {
            World world = plugin.getServer().getWorld(key.world());
            if (world == null || !world.isChunkLoaded(key.x() >> 4, key.z() >> 4)) {
                return;
            }
            Location center = new Location(world, key.x() + 0.5, key.y(), key.z() + 0.5);
            if (world.getNearbyPlayers(center, 24).isEmpty()) {
                return;
            }
            Particle.DustOptions dust = new Particle.DustOptions(color(id), 1.0f);
            double height = 0.2 + (frame % 20) * 0.06;
            for (int arm = 0; arm < 2; arm++) {
                double angle = frame * 0.35 + arm * Math.PI;
                world.spawnParticle(Particle.DUST, center.clone().add(Math.cos(angle) * 0.85, height,
                        Math.sin(angle) * 0.85), 1, 0, 0, 0, 0, dust);
            }
            if (frame % 6 == 0) {
                world.spawnParticle(Particle.END_ROD, center.clone().add(0, 1.2, 0), 2, 0.3, 0.2, 0.3, 0.01);
            }
        });
    }

    /** The burst when a prize is revealed, at the crate or, for /crate, at the player. */
    private void celebrate(Player player, Crate crate, Block block) {
        Location at = block != null ? block.getLocation().add(0.5, 1.2, 0.5)
                : player.getLocation().add(0, 1.2, 0);
        World world = at.getWorld();
        world.spawnParticle(Particle.DUST, at, 60, 0.6, 0.5, 0.6, 0, new Particle.DustOptions(color(crate.id()), 1.5f));
        world.spawnParticle(Particle.FIREWORK, at, 40, 0.1, 0.1, 0.1, 0.15);
        world.spawnParticle(Particle.TOTEM_OF_UNDYING, at, 30, 0.3, 0.3, 0.3, 0.25);
        world.playSound(Sound.sound(Key.key("minecraft:entity.firework_rocket.blast"), Sound.Source.BLOCK, 1f, 1f),
                at.getX(), at.getY(), at.getZ());
    }

    // Menus

    private void openList(Player player) {
        plugin.tasks().then(plugin.database().transaction(
                        connection -> CrateKeys.all(connection, player.getUniqueId())),
                keys -> plugin.menus().open(player, new ListMenu(player, keys)),
                failure -> Messages.error(player, failure));
    }

    public void openPreview(Player player, Crate crate) {
        plugin.menus().open(player, new PreviewMenu(crate));
    }

    private final class ListMenu extends Menu {

        ListMenu(Player player, Map<String, Long> keys) {
            super(3, Text.mm("<dark_gray>Crates"));
            int slot = 10;
            for (Crate crate : crates.values()) {
                button(slot++, Items.icon(crate.icon(), crate.displayName(),
                        "<gray>Your keys: <white>" + Formats.number(keys.getOrDefault(crate.id(), 0L)),
                        "<yellow>Click <gray>for rewards and opening"),
                        click -> plugin.menus().open(player,
                                new ChoiceMenu(player, crate, keys.getOrDefault(crate.id(), 0L))));
            }
        }
    }

    private final class ChoiceMenu extends Menu {

        ChoiceMenu(Player player, Crate crate, long keys) {
            super(3, Text.mm(crate.displayName()));
            button(11, Items.icon(Material.BOOK, "<yellow>See rewards"), click -> openPreview(player, crate));
            button(13, Items.icon(crate.icon(), crate.displayName(),
                    "<gray>Your keys: <white>" + Formats.number(keys)), null);
            button(15, Items.icon(Material.TRIPWIRE_HOOK, "<green>Open with 1 key"),
                    click -> open(player, crate, null));
            button(22, Items.icon(Material.ARROW, "<gray>Back"), click -> openList(player));
        }
    }

    private final class PreviewMenu extends Menu {

        PreviewMenu(Crate crate) {
            super((crate.rewards().size() + 8) / 9, Text.mm(crate.displayName()));
            long total = crate.totalWeight();
            int slot = 0;
            for (Crate.Reward reward : crate.rewards()) {
                button(slot++, Items.icon(reward.icon(), reward.name(), "<gray>Chance: <white>"
                        + String.format(Locale.US, "%.1f%%", reward.weight() * 100.0 / total)), null);
            }
        }
    }

    // Opening

    /** Spends a key, grants the reward, then plays the animation. {@code block} is null for /crate. */
    private void open(Player player, Crate crate, Block block) {
        UUID id = player.getUniqueId();
        if (rolls.containsKey(id) || !opening.add(id)) {
            return;
        }
        Crate.Reward reward = crate.roll();
        // Items are built here on the main thread; the transaction only stores their bytes.
        List<byte[]> items = switch (reward.type()) {
            case ITEM -> Items.stacks(reward.material(), reward.amount()).stream()
                    .map(ItemStack::serializeAsBytes).toList();
            case SHARD_ITEM -> List.of(plugin.shardItems().create(reward.item()).serializeAsBytes());
            default -> List.of();
        };
        plugin.tasks().then(plugin.economy().execute(ledger -> {
            CrateKeys.take(ledger.connection(), id, crate.id(), 1);
            switch (reward.type()) {
                case MONEY -> ledger.deposit(id, reward.amount());
                case SHARDS -> ledger.giveShards(id, reward.amount());
                case KEY -> CrateKeys.add(ledger.connection(), id, reward.target(), reward.amount());
                case ITEM, SHARD_ITEM -> DeliveryService.queue(ledger.connection(), id, items);
                case COMMAND -> {
                    // Commands run on the main thread once the animation ends.
                }
            }
            return null;
        }), ignored -> {
            opening.remove(id);
            plugin.placeholders().reload(id);
            Roll roll = new Roll(player, crate, reward, block);
            rolls.put(id, roll);
            roll.start();
        }, failure -> {
            opening.remove(id);
            Messages.error(player, failure);
        });
    }

    /** The rolling strip. It only shows a result that has already been decided. */
    private final class Roll extends Menu {

        private static final int STEPS = 36;

        private final Player player;
        private final Crate crate;
        private final Crate.Reward reward;
        private final Block block;
        private final List<Crate.Reward> strip = new ArrayList<>();
        private BukkitTask task;
        private int step;
        private int wait;
        private boolean finished;

        Roll(Player player, Crate crate, Crate.Reward reward, Block block) {
            super(3, Text.mm(crate.displayName()));
            this.player = player;
            this.crate = crate;
            this.reward = reward;
            this.block = block;
            for (int i = 0; i < STEPS + 9; i++) {
                // The entry under the marker after the last step is the real reward.
                strip.add(i == STEPS + 4 ? reward : crate.roll());
            }
            button(4, Items.icon(Material.HOPPER, "<gold>▼"), null);
            button(22, Items.icon(Material.HOPPER, "<gold>▲"), null);
            render();
        }

        void start() {
            // A purchase finishing during shutdown skips straight to the result.
            if (!plugin.isEnabled() || !player.isOnline()) {
                finish();
                return;
            }
            if (block != null) {
                setLid(block, true);
            }
            plugin.menus().open(player, this);
            task = plugin.getServer().getScheduler().runTaskTimer(plugin, this::advance, 2L, 1L);
        }

        private void advance() {
            if (wait-- > 0) {
                return;
            }
            if (step >= STEPS) {
                finish();
                return;
            }
            step++;
            wait = step < STEPS - 14 ? 0 : (step - (STEPS - 14)) / 2;
            render();
            player.playSound(Sound.sound(Key.key("minecraft:ui.button.click"), Sound.Source.MASTER, 0.4f, 1.6f));
        }

        private void render() {
            for (int i = 0; i < 9; i++) {
                Crate.Reward shown = strip.get(step + i);
                button(9 + i, Items.icon(shown.icon(), shown.name()), null);
            }
        }

        /** Delivers what is left to deliver. Runs exactly once. */
        void finish() {
            if (finished) {
                return;
            }
            finished = true;
            if (task != null) {
                task.cancel();
            }
            rolls.remove(player.getUniqueId());
            if (block != null) {
                setLid(block, false);
            }
            if (reward.type() == Crate.RewardType.COMMAND) {
                plugin.getServer().dispatchCommand(plugin.getServer().getConsoleSender(),
                        reward.target().replace("%player%", player.getName()));
            }
            if (player.isOnline()) {
                plugin.delivery().collect(player, false);
                Component name = Items.line(reward.name());
                Messages.send(player, "<gray>You won <reward> <gray>from the <crate><gray>!",
                        Placeholder.component("reward", name),
                        Placeholder.component("crate", Items.line(crate.displayName())));
                celebrate(player, crate, block);
                player.playSound(Sound.sound(Key.key("minecraft:entity.player.levelup"),
                        Sound.Source.MASTER, 1f, 1f));
                plugin.social().announcePurchase(player, Text.mm("<gray><name> won <reward> <gray>from a crate.",
                        Placeholder.unparsed("name", player.getName()), Placeholder.component("reward", name)));
            }
        }
    }

    private void setLid(Block block, boolean open) {
        BlockKey key = BlockKey.of(block);
        int holders = openLids.merge(key, open ? 1 : -1, Integer::sum);
        if (holders <= 0) {
            openLids.remove(key);
        }
        if (block.getState(false) instanceof ShulkerBox box) {
            if (open) {
                box.open();
                block.getWorld().spawnParticle(Particle.END_ROD, block.getLocation().add(0.5, 1.1, 0.5),
                        30, 0.3, 0.4, 0.3, 0.05);
            } else if (holders <= 0) {
                box.close();
            }
        }
    }

    // Block protection

    @EventHandler(priority = EventPriority.LOW)
    public void onInteract(PlayerInteractEvent event) {
        Block block = event.getClickedBlock();
        if (block == null || !isCrate(block)
                || event.getAction() != Action.LEFT_CLICK_BLOCK && event.getAction() != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        event.setCancelled(true);
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        Player player = event.getPlayer();
        Crate crate = crate(blocks.get(BlockKey.of(block)));
        if (crate == null) {
            Messages.send(player, "<red>This crate is not configured any more.");
        } else if (event.getAction() == Action.LEFT_CLICK_BLOCK) {
            openPreview(player, crate);
        } else {
            open(player, crate, block);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        if (isCrate(event.getBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        event.blockList().removeIf(this::isCrate);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        event.blockList().removeIf(this::isCrate);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        if (event.getBlocks().stream().anyMatch(this::isCrate)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        if (event.getBlocks().stream().anyMatch(this::isCrate)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onEntityChange(EntityChangeBlockEvent event) {
        if (isCrate(event.getBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onHopper(InventoryMoveItemEvent event) {
        if (isCrateInventory(event.getSource()) || isCrateInventory(event.getDestination())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onOpenInventory(InventoryOpenEvent event) {
        if (isCrateInventory(event.getInventory())) {
            event.setCancelled(true);
        }
    }

    private boolean isCrateInventory(Inventory inventory) {
        InventoryHolder holder = inventory.getHolder(false);
        return holder instanceof ShulkerBox box && isCrate(box.getBlock());
    }

    // Commands

    @Override
    protected boolean run(CommandSender sender, String command, String[] args) {
        return switch (command) {
            case "crate" -> crateCommand(sender, args);
            case "keyall" -> keyAllCommand(sender, args);
            default -> admin(sender, args);
        };
    }

    private boolean crateCommand(CommandSender sender, String[] args) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return true;
        }
        if (args.length == 0) {
            openList(player);
            return true;
        }
        Crate crate = crate(args[0]);
        if (crate == null) {
            Messages.send(player, "<red>Unknown crate.");
        } else {
            open(player, crate, null);
        }
        return true;
    }

    private boolean keyAllCommand(CommandSender sender, String[] args) {
        Crate crate = args.length >= 1 ? crate(args[0]) : null;
        long amount = args.length == 2 ? positive(args[1]) : 1;
        if (crate == null || args.length > 2 || amount <= 0) {
            return false;
        }
        keyAll(crate, amount);
        return true;
    }

    private void keyAll(Crate crate, long amount) {
        List<UUID> online = plugin.getServer().getOnlinePlayers().stream().map(Player::getUniqueId).toList();
        if (online.isEmpty()) {
            return;
        }
        plugin.tasks().then(plugin.database().transaction(connection -> {
            for (UUID player : online) {
                CrateKeys.add(connection, player, crate.id(), amount);
            }
            return null;
        }), ignored -> {
            plugin.getServer().broadcast(Text.mm("<gold><bold>KEYALL</bold> <gray>Everyone online got <white>"
                            + amount + "x </white><crate> <gray>key!",
                    Placeholder.component("crate", Items.line(crate.displayName()))));
            Sound sound;
            try {
                sound = Sound.sound(Key.key(plugin.configs().main().getString("keyall.sound",
                        "minecraft:ui.toast.challenge_complete")), Sound.Source.MASTER, 1f, 1f);
            } catch (net.kyori.adventure.key.InvalidKeyException exception) {
                plugin.getLogger().warning("config.yml: keyall.sound is not a valid sound key.");
                return;
            }
            for (Player player : plugin.getServer().getOnlinePlayers()) {
                player.playSound(sound);
                plugin.placeholders().reload(player.getUniqueId());
            }
        });
    }

    private static long positive(String text) {
        try {
            long value = Long.parseLong(text);
            return value > 0 && value <= 1_000_000 ? value : -1;
        } catch (NumberFormatException exception) {
            return -1;
        }
    }

    private boolean admin(CommandSender sender, String[] args) {
        if (args.length == 0) {
            return false;
        }
        String action = args[0].toLowerCase(Locale.ROOT);
        switch (action) {
            case "givekey", "takekey" -> {
                Crate crate = args.length == 4 ? crate(args[2]) : null;
                long amount = args.length == 4 ? positive(args[3]) : -1;
                if (crate == null || amount <= 0) {
                    return false;
                }
                withPlayer(sender, args[1], target -> plugin.tasks().then(plugin.database().transaction(connection -> {
                    if (action.equals("givekey")) {
                        CrateKeys.add(connection, target.uuid(), crate.id(), amount);
                    } else {
                        CrateKeys.take(connection, target.uuid(), crate.id(), amount);
                    }
                    return CrateKeys.all(connection, target.uuid()).getOrDefault(crate.id(), 0L);
                }), total -> {
                    plugin.placeholders().reload(target.uuid());
                    Messages.send(sender, "<green><name> now has " + total + " " + crate.id() + " keys.",
                            Messages.value("name", target.name()));
                }, failure -> Messages.error(sender, failure)));
                return true;
            }
            case "keys" -> {
                if (args.length == 2) {
                    withPlayer(sender, args[1], target -> showKeys(sender, target.uuid(), target.name()));
                } else if (sender instanceof Player player) {
                    showKeys(sender, player.getUniqueId(), player.getName());
                } else {
                    return false;
                }
                return true;
            }
            case "setblock", "removeblock" -> {
                Player player = requirePlayer(sender);
                if (player != null) {
                    if (action.equals("removeblock")) {
                        removeBlock(player);
                    } else if (args.length == 2 && crate(args[1]) != null) {
                        setBlock(player, crate(args[1]));
                    } else {
                        return false;
                    }
                }
                return true;
            }
            default -> {
                return false;
            }
        }
    }

    private void showKeys(CommandSender sender, UUID player, String name) {
        plugin.tasks().then(plugin.database().transaction(connection -> CrateKeys.all(connection, player)), keys -> {
            Messages.send(sender, "<gold>Keys of <name>:", Messages.value("name", name));
            crates.keySet().forEach(id -> Messages.send(sender,
                    "<gray>" + id + ": <white>" + keys.getOrDefault(id, 0L)));
        });
    }

    private void setBlock(Player player, Crate crate) {
        Block block = player.getTargetBlockExact(5);
        if (block == null || !(block.getState(false) instanceof ShulkerBox box)) {
            Messages.send(player, "<red>Look at a placed shulker box.");
            return;
        }
        if (!box.getInventory().isEmpty()) {
            Messages.send(player, "<red>Empty the shulker box first.");
            return;
        }
        List.copyOf(box.getInventory().getViewers()).forEach(viewer -> viewer.closeInventory());
        BlockKey key = BlockKey.of(block);
        blocks.put(key, crate.id());
        plugin.database().update("""
                INSERT INTO crate_blocks (world, x, y, z, crate) VALUES (?, ?, ?, ?, ?)
                ON CONFLICT(world, x, y, z) DO UPDATE SET crate = excluded.crate""",
                key.world(), key.x(), key.y(), key.z(), crate.id());
        Messages.send(player, "<green>That shulker box is now the " + crate.id() + " crate.");
    }

    private void removeBlock(Player player) {
        Block block = player.getTargetBlockExact(5);
        BlockKey key = block == null ? null : BlockKey.of(block);
        if (key == null || blocks.remove(key) == null) {
            Messages.send(player, "<red>Look at a crate block.");
            return;
        }
        plugin.database().update("DELETE FROM crate_blocks WHERE world = ? AND x = ? AND y = ? AND z = ?",
                key.world(), key.x(), key.y(), key.z());
        Messages.send(player, "<green>Crate removed; the shulker box is ordinary again.");
    }

    @Override
    protected List<String> suggest(CommandSender sender, String command, String[] args) {
        List<String> ids = List.copyOf(crates.keySet());
        if (command.equals("crate") || command.equals("keyall")) {
            return args.length == 1 ? ids : List.of();
        }
        return switch (args.length) {
            case 1 -> List.of("givekey", "takekey", "keys", "setblock", "removeblock");
            case 2 -> args[0].equalsIgnoreCase("setblock") ? ids : onlineNames(sender);
            case 3 -> ids;
            default -> List.of();
        };
    }
}
