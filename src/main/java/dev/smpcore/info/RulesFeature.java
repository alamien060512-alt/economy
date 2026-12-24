package dev.smpcore.info;

import dev.smpcore.Module;
import dev.smpcore.SMPCorePlugin;
import dev.smpcore.command.BaseCommand;
import dev.smpcore.config.ConfigManager.ConfigFile;
import dev.smpcore.menu.Menu;
import dev.smpcore.util.Items;
import dev.smpcore.util.Messages;
import dev.smpcore.util.Text;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.List;
import java.util.Map;

/** /rules: the server rules from rules.yml. */
public final class RulesFeature extends BaseCommand implements Module {

    private record Rule(String name, List<String> lines) {
    }

    public RulesFeature(SMPCorePlugin plugin) {
        super(plugin);
    }

    @Override
    public void enable() {
        register("rules");
    }

    private List<Rule> rules() {
        return plugin.configs().get(ConfigFile.RULES).getMapList("rules").stream().limit(45)
                .map(RulesFeature::rule).toList();
    }

    private static Rule rule(Map<?, ?> entry) {
        List<String> lines = entry.get("lines") instanceof List<?> list
                ? list.stream().map(String::valueOf).toList() : List.of();
        return new Rule(String.valueOf(entry.get("name")), lines);
    }

    @Override
    protected boolean run(CommandSender sender, String command, String[] args) {
        if (sender instanceof Player player) {
            plugin.menus().open(player, new RulesMenu());
        } else {
            rules().forEach(rule -> Messages.send(sender, rule.name() + " " + String.join(" ", rule.lines())));
        }
        return true;
    }

    private final class RulesMenu extends Menu {

        RulesMenu() {
            this(rules());
        }

        private RulesMenu(List<Rule> rules) {
            // Few rules sit in the middle row; more fill from the top.
            super(rules.size() <= 9 ? 3 : (rules.size() + 8) / 9,
                    Text.mm(plugin.configs().get(ConfigFile.RULES).getString("title", "<dark_gray>Server Rules")));
            int first = rules.size() <= 9 ? 9 + (9 - rules.size()) / 2 : 0;
            for (int i = 0; i < rules.size(); i++) {
                Rule rule = rules.get(i);
                button(first + i, Items.icon(ItemStack.of(Material.BOOK), Items.line(rule.name()),
                        rule.lines().stream().map(Items::line).toList()), null);
            }
        }
    }
}
