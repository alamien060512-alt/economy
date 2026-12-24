package dev.smpcore.season;

import dev.smpcore.Module;
import dev.smpcore.SMPCorePlugin;
import dev.smpcore.command.BaseCommand;
import dev.smpcore.config.ConfigManager.ConfigFile;
import dev.smpcore.crate.CrateKeys;
import dev.smpcore.menu.Menu;
import dev.smpcore.util.Formats;
import dev.smpcore.util.Items;
import dev.smpcore.util.Locations;
import dev.smpcore.util.Messages;
import dev.smpcore.util.Text;
import net.kyori.adventure.bossbar.BossBar;
import org.bukkit.Color;
import org.bukkit.FireworkEffect;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Firework;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.FireworkMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitTask;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/** Seasonal themes: lobby effects, price changes, a seasonal shop, daily gifts and fireworks. */
public final class SeasonFeature extends BaseCommand implements Module, Listener {

    private static final NamespacedKey GIFT = new NamespacedKey("smpcore", "season_gift");
    private static final NamespacedKey SHOW = new NamespacedKey("smpcore", "show_firework");
    private static final String OFF = "off";
    private static final long CELEBRATE_COOLDOWN_MILLIS = 30_000;

    private final Map<UUID, Long> celebrated = new HashMap<>();
    private ConfigurationSection season;
    private String id = OFF;
    private BossBar bar;
    private BukkitTask effects;
    private int ticks;

    public SeasonFeature(SMPCorePlugin plugin) {
        super(plugin);
    }

    @Override
    public void enable() {
        register("season", "gift", "celebrate");
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        apply(plugin.configs().get(ConfigFile.SEASONS).getString("active", OFF));
        effects = plugin.getServer().getScheduler().runTaskTimer(plugin, this::effects, 40L, 10L);
    }

    @Override
    public void disable() {
        if (effects != null) {
            effects.cancel();
        }
        hideBar();
    }

    // State used by other features

    public boolean active() {
        return season != null;
    }

    /** The sidebar title while a season is on, otherwise the given one. */
    public String scoreboardTitle(String normal) {
        return season == null ? normal : season.getString("scoreboard-title", normal);
    }

    /** Percent off /shop prices. */
    public double shopDiscount() {
        return season == null ? 0 : Math.clamp(season.getDouble("shop-discount"), 0, 50);
    }

    /** The extra /shop items of the season, or an empty list. */
    public List<?> shopItems() {
        return season == null ? List.of() : season.getList("shop", List.of());
    }

    public String displayName() {
        return season == null ? "" : season.getString("name", id);
    }

    public Material icon() {
        Material material = season == null ? null : Material.matchMaterial(season.getString("icon", ""));
        return material != null && material.isItem() ? material : Material.FIREWORK_ROCKET;
    }

    private ConfigurationSection seasons() {
        return plugin.configs().get(ConfigFile.SEASONS).getConfigurationSection("seasons");
    }

    private List<String> ids() {
        ConfigurationSection all = seasons();
        return all == null ? List.of() : List.copyOf(all.getKeys(false));
    }

    private void apply(String wanted) {
        hideBar();
        ConfigurationSection all = seasons();
        season = all == null || wanted == null ? null : all.getConfigurationSection(wanted.toLowerCase(Locale.ROOT));
        id = season == null ? OFF : wanted.toLowerCase(Locale.ROOT);
        plugin.prices().setSellBonus(season == null ? 0 : season.getDouble("sell-bonus"));
        if (season != null) {
            BossBar.Color color;
            try {
                color = BossBar.Color.valueOf(season.getString("bar-color", "WHITE").toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException exception) {
                color = BossBar.Color.WHITE;
            }
            bar = BossBar.bossBar(Text.mm(season.getString("greeting", id)), 1f, color, BossBar.Overlay.PROGRESS);
            plugin.getServer().getOnlinePlayers().forEach(player -> player.showBossBar(bar));
        }
    }

    private void hideBar() {
        if (bar != null) {
            plugin.getServer().getOnlinePlayers().forEach(player -> player.hideBossBar(bar));
            bar = null;
        }
    }

    private void choose(CommandSender sender, String wanted) {
        String next = wanted.toLowerCase(Locale.ROOT);
        if (!next.equals(OFF) && !ids().contains(next)) {
            Messages.send(sender, "<red>Unknown season. Choose from: " + String.join(", ", ids()) + " or off.");
            return;
        }
        apply(next);
        plugin.configs().get(ConfigFile.SEASONS).set("active", next);
        plugin.configs().save(ConfigFile.SEASONS);
        if (season == null) {
            Messages.send(sender, "<yellow>The seasonal theme is off.");
        } else {
            plugin.getServer().broadcast(Text.mm(season.getString("greeting", next)));
            Messages.send(sender, "<green>Season set to " + next + ".");
        }
    }

    // Effects

    private Location spawn() {
        Location configured = Locations.read(plugin.configs().main(), "spawn");
        return configured != null ? configured : plugin.getServer().getWorlds().getFirst().getSpawnLocation();
    }

    private boolean atLobby(Player player, Location spawn) {
        double radius = plugin.configs().get(ConfigFile.SEASONS).getDouble("lobby-radius", 48);
        return player.getWorld().equals(spawn.getWorld())
                && player.getLocation().distanceSquared(spawn) <= radius * radius;
    }

    private List<Color> colors() {
        List<Color> colors = new ArrayList<>();
        if (season != null) {
            for (String text : season.getStringList("colors")) {
                if (text.matches("#[0-9a-fA-F]{6}")) {
                    colors.add(Color.fromRGB(Integer.parseInt(text.substring(1), 16)));
                }
            }
        }
        if (colors.isEmpty()) {
            colors.add(Color.WHITE);
        }
        return colors;
    }

    private void effects() {
        if (season == null) {
            return;
        }
        ticks += 10;
        Location spawn = spawn();
        List<Player> watching = plugin.getServer().getOnlinePlayers().stream()
                .filter(player -> atLobby(player, spawn)).<Player>map(player -> player).toList();
        if (watching.isEmpty()) {
            return;
        }
        Particle particle = particle();
        for (Player player : watching) {
            Location above = player.getLocation().add(0, 2.5, 0);
            if (particle == Particle.DUST) {
                for (Color color : colors()) {
                    player.spawnParticle(particle, above, 8, 4, 1.5, 4, 0, new Particle.DustOptions(color, 1.2f));
                }
            } else if (particle != null) {
                player.spawnParticle(particle, above, 18, 4, 1.5, 4, 0.01);
            }
        }
        int every = season.getInt("fireworks-seconds");
        if (every > 0 && ticks % (every * 20) < 10) {
            ThreadLocalRandom random = ThreadLocalRandom.current();
            launch(spawn.clone().add(random.nextDouble(-10, 10), 8, random.nextDouble(-10, 10)));
        }
    }

    /** The season's particle, or null if it needs data this feature cannot give. */
    private Particle particle() {
        try {
            Particle particle = Particle.valueOf(season.getString("particle", "END_ROD").toUpperCase(Locale.ROOT));
            return particle == Particle.DUST || particle.getDataType() == Void.class ? particle : null;
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    private void launch(Location at) {
        if (!at.getWorld().isChunkLoaded(at.getBlockX() >> 4, at.getBlockZ() >> 4)) {
            return;
        }
        ThreadLocalRandom random = ThreadLocalRandom.current();
        List<Color> colors = colors();
        at.getWorld().spawn(at, Firework.class, firework -> {
            FireworkMeta meta = firework.getFireworkMeta();
            meta.addEffect(FireworkEffect.builder()
                    .with(random.nextBoolean() ? FireworkEffect.Type.BALL_LARGE : FireworkEffect.Type.STAR)
                    .withColor(colors.get(random.nextInt(colors.size())))
                    .withFade(colors.get(random.nextInt(colors.size())))
                    .trail(true).build());
            meta.setPower(1);
            firework.setFireworkMeta(meta);
            firework.getPersistentDataContainer().set(SHOW, PersistentDataType.BYTE, (byte) 1);
        });
    }

    /** Show fireworks are only for looking at. */
    @EventHandler(ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent event) {
        if (event.getDamager() instanceof Firework firework && firework.getPersistentDataContainer().has(SHOW)) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        if (bar != null) {
            event.getPlayer().showBossBar(bar);
            Messages.send(event.getPlayer(), season.getString("greeting", id));
        }
    }

    // Commands

    @Override
    protected boolean run(CommandSender sender, String command, String[] args) {
        if (command.equals("season")) {
            if (args.length == 1) {
                if (sender.hasPermission("core.season.admin")) {
                    choose(sender, args[0]);
                } else {
                    Messages.send(sender, "<red>Only staff can change the season.");
                }
            } else if (sender instanceof Player player) {
                plugin.menus().open(player, new SeasonMenu(player));
            } else {
                Messages.send(sender, "<gray>Season: " + id + ". Use /season <" + String.join("|", ids()) + "|off>");
            }
            return true;
        }
        Player player = requirePlayer(sender);
        if (player == null) {
            return true;
        }
        if (season == null) {
            Messages.send(player, "<red>There is no seasonal event right now.");
        } else if (command.equals("gift")) {
            gift(player);
        } else {
            celebrate(player);
        }
        return true;
    }

    private void celebrate(Player player) {
        if (!atLobby(player, spawn())) {
            Messages.send(player, "<red>Use this near spawn.");
            return;
        }
        long now = System.currentTimeMillis();
        long wait = celebrated.getOrDefault(player.getUniqueId(), 0L) - now;
        if (wait > 0) {
            Messages.send(player, "<red>Wait " + Formats.duration((wait + 999) / 1000) + ".");
            return;
        }
        celebrated.put(player.getUniqueId(), now + CELEBRATE_COOLDOWN_MILLIS);
        launch(player.getLocation().add(0, 3, 0));
    }

    private void gift(Player player) {
        ConfigurationSection gift = season.getConfigurationSection("gift");
        if (gift == null) {
            Messages.send(player, "<red>This season has no gift.");
            return;
        }
        String today = id + ":" + LocalDate.now();
        String last = player.getPersistentDataContainer().get(GIFT, PersistentDataType.STRING);
        if (today.equals(last)) {
            Messages.send(player, "<red>You already claimed today's gift. Come back tomorrow.");
            return;
        }
        List<ItemStack> items = new ArrayList<>();
        for (Map<?, ?> entry : gift.getMapList("items")) {
            Material material = Material.matchMaterial(String.valueOf(entry.get("material")));
            if (material != null && material.isItem()) {
                int amount = entry.get("amount") instanceof Number number ? number.intValue() : 1;
                items.addAll(Items.stacks(material, Math.clamp(amount, 1, 640)));
            }
        }
        long money = Math.max(0, Formats.toCents(gift.getDouble("money")));
        Map<String, Long> keys = new HashMap<>();
        ConfigurationSection listed = gift.getConfigurationSection("keys");
        if (listed != null) {
            for (String crate : listed.getKeys(false)) {
                if (plugin.crates().crate(crate) != null && listed.getLong(crate) > 0) {
                    keys.put(crate.toLowerCase(Locale.ROOT), listed.getLong(crate));
                }
            }
        }
        UUID uuid = player.getUniqueId();
        // Marked first, so a second command cannot claim while this one is being written.
        player.getPersistentDataContainer().set(GIFT, PersistentDataType.STRING, today);
        plugin.tasks().then(plugin.economy().execute(ledger -> {
            if (money > 0) {
                ledger.deposit(uuid, money);
            }
            for (Map.Entry<String, Long> key : keys.entrySet()) {
                CrateKeys.add(ledger.connection(), uuid, key.getKey(), key.getValue());
            }
            return null;
        }), ignored -> {
            plugin.delivery().give(uuid, items);
            plugin.placeholders().reload(uuid);
            Messages.send(player, "<gold>You opened your gift: <green>" + Formats.money(money) + "</green> and "
                    + "some treats" + (keys.isEmpty() ? "." : ", plus crate keys."));
        }, failure -> {
            player.getPersistentDataContainer().remove(GIFT);
            Messages.error(player, failure);
        });
    }

    private final class SeasonMenu extends Menu {

        SeasonMenu(Player player) {
            super(3, Text.mm("<dark_gray>Seasons"));
            boolean staff = player.hasPermission("core.season.admin");
            int slot = 10;
            for (String key : ids()) {
                ConfigurationSection entry = seasons().getConfigurationSection(key);
                if (entry == null || slot > 16) {
                    continue;
                }
                Material material = Material.matchMaterial(entry.getString("icon", ""));
                List<String> lore = new ArrayList<>();
                lore.add(key.equals(id) ? "<green>Active now" : "<gray>Not active");
                lore.add("<gray>Shop discount: <white>" + entry.getInt("shop-discount") + "%");
                lore.add("<gray>Sell bonus: <white>" + entry.getInt("sell-bonus") + "%");
                if (staff) {
                    lore.add("<yellow>Click to turn on");
                }
                button(slot++, Items.icon(material != null && material.isItem() ? material : Material.PAPER,
                        entry.getString("name", key), lore.toArray(String[]::new)), staff ? click -> {
                            player.closeInventory();
                            choose(player, key);
                        } : null);
            }
            if (staff) {
                button(22, Items.icon(Material.BARRIER, "<red>Turn seasons off"), click -> {
                    player.closeInventory();
                    choose(player, OFF);
                });
            }
        }
    }

    @Override
    protected List<String> suggest(CommandSender sender, String command, String[] args) {
        if (command.equals("season") && args.length == 1 && sender.hasPermission("core.season.admin")) {
            List<String> options = new ArrayList<>(ids());
            options.add(OFF);
            return options;
        }
        return List.of();
    }
}
