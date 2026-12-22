package dev.smpcore;

import dev.smpcore.config.ConfigManager;
import dev.smpcore.database.DatabaseManager;
import dev.smpcore.placeholder.PlaceholderBridge;
import dev.smpcore.placeholder.PlaceholderService;
import dev.smpcore.player.PlayerDirectory;
import dev.smpcore.util.Formats;
import dev.smpcore.util.Text;
import org.bukkit.plugin.java.JavaPlugin;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;

public final class SMPCorePlugin extends JavaPlugin {

    private final List<Module> enabledModules = new ArrayList<>();

    private ConfigManager configs;
    private DatabaseManager database;
    private PlayerDirectory players;
    private PlaceholderService placeholders;
    private PlaceholderBridge placeholderBridge;
    private Text text;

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

        placeholders = new PlaceholderService(this, database);
        players = new PlayerDirectory(this, database, placeholders);
        placeholderBridge = new PlaceholderBridge(this, placeholders);
        text = new Text(placeholders, placeholderBridge);

        players.start();
        placeholders.start(configs.main().getInt("placeholders.leaderboard-refresh-seconds", 30));
        placeholderBridge.register();

        for (Module module : createModules()) {
            module.enable();
            enabledModules.add(module);
        }
    }

    @Override
    public void onDisable() {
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
            database.close();
        }
    }

    /** Feature modules in dependency order. The core services above are not modules. */
    private List<Module> createModules() {
        return List.of();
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
}
