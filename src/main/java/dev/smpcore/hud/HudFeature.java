package dev.smpcore.hud;

import dev.smpcore.Module;
import dev.smpcore.SMPCorePlugin;
import dev.smpcore.config.ConfigManager.ConfigFile;
import dev.smpcore.setting.Setting;
import dev.smpcore.util.Formats;
import dev.smpcore.util.Items;
import io.papermc.paper.scoreboard.numbers.NumberFormat;
import net.kyori.adventure.text.Component;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.scoreboard.Criteria;
import org.bukkit.scoreboard.DisplaySlot;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.Score;
import org.bukkit.scoreboard.Scoreboard;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** The sidebar and the balance shown below player names. Each viewer gets a private scoreboard. */
public final class HudFeature implements Module, Listener {

    private static final int MAX_LINES = 15;
    private static final String SIDEBAR = "smp_sidebar";
    private static final String BELOW = "smp_money";

    private final SMPCorePlugin plugin;
    private final Map<UUID, Scoreboard> boards = new HashMap<>();

    public HudFeature(SMPCorePlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public void enable() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        long period = Math.max(5, plugin.configs().get(ConfigFile.SCOREBOARD).getInt("update-ticks", 20));
        plugin.getServer().getScheduler().runTaskTimer(plugin,
                () -> plugin.getServer().getOnlinePlayers().forEach(this::refresh), period, period);
    }

    @Override
    public void disable() {
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            if (boards.containsKey(player.getUniqueId())) {
                player.setScoreboard(plugin.getServer().getScoreboardManager().getMainScoreboard());
            }
        }
        boards.clear();
    }

    public void refresh(Player player) {
        UUID id = player.getUniqueId();
        FileConfiguration config = plugin.configs().get(ConfigFile.SCOREBOARD);
        boolean sidebar = config.getBoolean("enabled", true) && plugin.settings().enabled(id, Setting.SCOREBOARD);
        boolean money = plugin.settings().enabled(id, Setting.MONEY_NAMETAGS);
        if (!sidebar && !money) {
            if (boards.remove(id) != null) {
                player.setScoreboard(plugin.getServer().getScoreboardManager().getMainScoreboard());
            }
            return;
        }
        Scoreboard board = boards.computeIfAbsent(id,
                key -> plugin.getServer().getScoreboardManager().getNewScoreboard());
        sidebar(player, board, config, sidebar);
        nametags(player, board, money);
        if (!player.getScoreboard().equals(board)) {
            player.setScoreboard(board);
        }
    }

    private void sidebar(Player player, Scoreboard board, FileConfiguration config, boolean show) {
        Objective objective = board.getObjective(SIDEBAR);
        if (!show) {
            if (objective != null) {
                objective.unregister();
            }
            return;
        }
        Component title = plugin.text().render(player, plugin.seasons().scoreboardTitle(config.getString("title", "<gold>SMP")));
        if (objective == null) {
            objective = board.registerNewObjective(SIDEBAR, Criteria.DUMMY, title);
            objective.setDisplaySlot(DisplaySlot.SIDEBAR);
            objective.numberFormat(NumberFormat.blank());
        } else {
            objective.displayName(title);
        }
        List<String> lines = config.getStringList("lines");
        for (int i = 0; i < MAX_LINES; i++) {
            // The entry is only an identifier; the visible text is the custom name.
            String entry = "line" + i;
            if (i < lines.size()) {
                Score score = objective.getScore(entry);
                score.setScore(MAX_LINES - i);
                score.customName(plugin.text().render(player, lines.get(i)));
            } else {
                board.resetScores(entry);
            }
        }
    }

    private void nametags(Player viewer, Scoreboard board, boolean show) {
        Objective objective = board.getObjective(BELOW);
        if (!show) {
            if (objective != null) {
                objective.unregister();
            }
            return;
        }
        if (objective == null) {
            objective = board.registerNewObjective(BELOW, Criteria.DUMMY, Component.empty());
            objective.setDisplaySlot(DisplaySlot.BELOW_NAME);
        }
        for (Player target : plugin.getServer().getOnlinePlayers()) {
            Score score = objective.getScore(target.getName());
            score.setScore(0);
            score.numberFormat(NumberFormat.fixed(Items.line("<green>" + Formats.shortMoney(
                    plugin.economy().cached(target.getUniqueId()).moneyCents()))));
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        boards.remove(event.getPlayer().getUniqueId());
        String name = event.getPlayer().getName();
        boards.values().forEach(board -> board.resetScores(name));
    }
}
