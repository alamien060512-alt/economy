package dev.smpcore;

import dev.smpcore.afk.AfkFeature;
import dev.smpcore.bounty.BountyFeature;
import dev.smpcore.combat.CombatFeature;
import dev.smpcore.config.ConfigManager;
import dev.smpcore.crate.CrateFeature;
import dev.smpcore.database.DatabaseManager;
import dev.smpcore.economy.DeliveryService;
import dev.smpcore.economy.EconomyCommands;
import dev.smpcore.economy.EconomyService;
import dev.smpcore.economy.PriceService;
import dev.smpcore.hud.HudFeature;
import dev.smpcore.info.KitFeature;
import dev.smpcore.info.RulesFeature;
import dev.smpcore.season.SeasonFeature;
import dev.smpcore.hud.RankFeature;
import dev.smpcore.item.lore.LoreModule;
import dev.smpcore.item.shard.ShardItemFeature;
import dev.smpcore.item.shard.ShardItems;
import dev.smpcore.market.AuctionFeature;
import dev.smpcore.market.OrderFeature;
import dev.smpcore.market.SaleService;
import dev.smpcore.market.SellFeature;
import dev.smpcore.market.ShopFeature;
import dev.smpcore.market.ShowcaseFeature;
import dev.smpcore.menu.MenuManager;
import dev.smpcore.moderation.ModerationFeature;
import dev.smpcore.moderation.SusService;
import dev.smpcore.placeholder.PlaceholderBridge;
import dev.smpcore.placeholder.PlaceholderService;
import dev.smpcore.player.PlayerDirectory;
import dev.smpcore.portal.PortalFeature;
import dev.smpcore.setting.SettingsService;
import dev.smpcore.settings.SettingsFeature;
import dev.smpcore.shardshop.ShardShopFeature;
import dev.smpcore.social.SocialFeature;
import dev.smpcore.social.SocialService;
import dev.smpcore.social.StatFeature;
import dev.smpcore.spawner.SpawnerFeature;
import dev.smpcore.stats.PlaytimeService;
import dev.smpcore.team.TeamFeature;
import dev.smpcore.teleport.HomeFeature;
import dev.smpcore.teleport.RtpFeature;
import dev.smpcore.teleport.TeleportService;
import dev.smpcore.teleport.TpaFeature;
import dev.smpcore.teleport.WarpFeature;
import dev.smpcore.util.ActionLock;
import dev.smpcore.util.Formats;
import dev.smpcore.util.Tasks;
import dev.smpcore.util.Text;
import dev.smpcore.utility.UtilityFeature;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;

public final class SMPCorePlugin extends JavaPlugin implements Listener {

    private final List<Module> enabledModules = new ArrayList<>();

    private ConfigManager configs;
    private DatabaseManager database;
    private PlayerDirectory players;
    private PlaceholderService placeholders;
    private PlaceholderBridge placeholderBridge;
    private Text text;
    private Tasks tasks;
    private final ActionLock actionLock = new ActionLock();
    private SettingsService settings;
    private SocialService social;
    private EconomyService economy;
    private PriceService prices;
    private DeliveryService delivery;
    private SaleService sales;
    private MenuManager menus;
    private EconomyCommands economyCommands;
    private BountyFeature bounties;
    private SpawnerFeature spawners;
    private AfkFeature afk;
    private CrateFeature crates;
    private ShardItems shardItems;
    private TeleportService teleports;
    private SusService sus;
    private CombatFeature combat;
    private TeamFeature teams;
    private HudFeature hud;
    private RankFeature ranks;
    private SeasonFeature seasons;

    @Override
    public void onEnable() {
        configs = new ConfigManager(this);
        configs.load();
        Formats.setCurrencySymbol(configs.main().getString("economy.currency-symbol", "$"));

        try {
            database = new DatabaseManager(
                    getDataFolder().toPath().resolve(configs.main().getString("database.file", "data.db")),
                    configs.main().getInt("database.pool-size", 4),
                    getLogger());
            database.initialize();
        } catch (SQLException | RuntimeException exception) {
            getLogger().log(Level.SEVERE, "Could not open the SQLite database; disabling.", exception);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        tasks = new Tasks(this);
        placeholders = new PlaceholderService(this, database);
        players = new PlayerDirectory(this, database, placeholders);
        placeholderBridge = new PlaceholderBridge(this, placeholders);
        text = new Text(placeholders, placeholderBridge);

        settings = new SettingsService(database);
        social = new SocialService(getServer(), database, settings);
        economy = new EconomyService(database, placeholders,
                Formats.toCents(configs.main().getDouble("economy.max-balance", 1_000_000_000_000.0)));
        prices = new PriceService(configs.get(ConfigManager.ConfigFile.PRICES).getConfigurationSection("prices"),
                configs.get(ConfigManager.ConfigFile.VALUES), configs.get(ConfigManager.ConfigFile.SHARD_SHOP),
                getServer().recipeIterator());
        delivery = new DeliveryService(this);
        sales = new SaleService(this);
        menus = new MenuManager(this);
        sus = new SusService(this);
        teleports = new TeleportService(this);

        players.start();
        players.onReady(player -> {
            settings.load(player.getUniqueId());
            social.load(player.getUniqueId());
            economy.load(player.getUniqueId());
        });
        getServer().getPluginManager().registerEvents(this, this);
        menus.start();
        delivery.start();
        placeholders.start(configs.main().getInt("placeholders.leaderboard-refresh-seconds", 30));
        placeholderBridge.register();

        for (Module module : createModules()) {
            module.enable();
            enabledModules.add(module);
        }
        players.registerOnlinePlayers();
    }

    @Override
    public void onDisable() {
        if (menus != null) {
            menus.closeAll();
        }
        for (int i = enabledModules.size() - 1; i >= 0; i--) {
            Module module = enabledModules.get(i);
            try {
                module.disable();
            } catch (RuntimeException exception) {
                getLogger().log(Level.SEVERE, "Error while disabling " + module.getClass().getSimpleName(), exception);
            }
        }
        enabledModules.clear();

        if (placeholderBridge != null) {
            placeholderBridge.unregister();
        }
        if (placeholders != null) {
            placeholders.stop();
        }
        if (database != null) {
            // Finish queued writes and hand out whatever they owe players before closing.
            for (int round = 0; tasks != null && round < 3; round++) {
                database.flush();
                tasks.drain();
            }
            database.close();
        }
    }

    /** Feature modules in dependency order. The core services above are not modules. */
    private List<Module> createModules() {
        economyCommands = new EconomyCommands(this);
        PlaytimeService playtime = new PlaytimeService(this);
        bounties = new BountyFeature(this);
        spawners = new SpawnerFeature(this);
        afk = new AfkFeature(this);
        crates = new CrateFeature(this);
        shardItems = new ShardItems(this);
        combat = new CombatFeature(this);
        teams = new TeamFeature(this);
        hud = new HudFeature(this);
        ranks = new RankFeature(this);
        seasons = new SeasonFeature(this);
        return List.of(
                // Teams and the combat tag come first: other modules ask about them.
                teams,
                combat,
                economyCommands::enable,
                playtime,
                new LoreModule(this),
                new ShopFeature(this),
                new SellFeature(this),
                new AuctionFeature(this),
                new OrderFeature(this),
                new ShowcaseFeature(this),
                bounties,
                spawners,
                afk,
                new ShardItemFeature(this),
                crates,
                new ShardShopFeature(this),
                new HomeFeature(this),
                new RtpFeature(this),
                new WarpFeature(this),
                new TpaFeature(this),
                new UtilityFeature(this),
                new ModerationFeature(this),
                new SocialFeature(this),
                new StatFeature(this),
                new SettingsFeature(this),
                new PortalFeature(this),
                new RulesFeature(this),
                new KitFeature(this),
                seasons,
                ranks,
                hud);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        settings.unload(event.getPlayer().getUniqueId());
        social.unload(event.getPlayer().getUniqueId());
        economy.unload(event.getPlayer().getUniqueId());
    }

    public ConfigManager configs() {
        return configs;
    }

    public DatabaseManager database() {
        return database;
    }

    public PlayerDirectory players() {
        return players;
    }

    public PlaceholderService placeholders() {
        return placeholders;
    }

    public Text text() {
        return text;
    }

    public Tasks tasks() {
        return tasks;
    }

    public ActionLock actionLock() {
        return actionLock;
    }

    public SettingsService settings() {
        return settings;
    }

    public SocialService social() {
        return social;
    }

    public EconomyService economy() {
        return economy;
    }

    public PriceService prices() {
        return prices;
    }

    public DeliveryService delivery() {
        return delivery;
    }

    public SaleService sales() {
        return sales;
    }

    public MenuManager menus() {
        return menus;
    }

    public EconomyCommands economyCommands() {
        return economyCommands;
    }

    public BountyFeature bounties() {
        return bounties;
    }

    public SpawnerFeature spawners() {
        return spawners;
    }

    public AfkFeature afk() {
        return afk;
    }

    public CrateFeature crates() {
        return crates;
    }

    public TeleportService teleports() {
        return teleports;
    }

    public SusService sus() {
        return sus;
    }

    public CombatFeature combat() {
        return combat;
    }

    public TeamFeature teams() {
        return teams;
    }

    public HudFeature hud() {
        return hud;
    }

    public ShardItems shardItems() {
        return shardItems;
    }

    public SeasonFeature seasons() {
        return seasons;
    }

    public RankFeature ranks() {
        return ranks;
    }
}
