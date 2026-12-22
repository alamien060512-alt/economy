package dev.smpcore.command;

import dev.smpcore.SMPCorePlugin;
import dev.smpcore.player.PlayerDirectory.KnownPlayer;
import dev.smpcore.util.Messages;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/** Shared command plumbing. Permissions are enforced by the server from plugin.yml. */
public abstract class BaseCommand implements TabExecutor {

    protected final SMPCorePlugin plugin;

    protected BaseCommand(SMPCorePlugin plugin) {
        this.plugin = plugin;
    }

    public final void register(String... names) {
        for (String name : names) {
            PluginCommand command = plugin.getCommand(name);
            if (command == null) {
                throw new IllegalStateException("Command missing from plugin.yml: " + name);
            }
            command.setExecutor(this);
            command.setTabCompleter(this);
        }
    }

    @Override
    public final boolean onCommand(@NotNull CommandSender sender, @NotNull Command command,
                                   @NotNull String label, String @NotNull [] args) {
        return run(sender, command.getName(), args);
    }

    @Override
    public final List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command command,
                                            @NotNull String label, String @NotNull [] args) {
        String typed = args.length == 0 ? "" : args[args.length - 1].toLowerCase(Locale.ROOT);
        return suggest(sender, command.getName(), args).stream()
                .filter(option -> option.toLowerCase(Locale.ROOT).startsWith(typed))
                .sorted()
                .limit(100)
                .toList();
    }

    /** Returns false to print the usage line from plugin.yml. */
    protected abstract boolean run(CommandSender sender, String command, String[] args);

    protected List<String> suggest(CommandSender sender, String command, String[] args) {
        return List.of();
    }

    protected final List<String> onlineNames(CommandSender sender) {
        return plugin.getServer().getOnlinePlayers().stream()
                .filter(player -> !(sender instanceof Player viewer) || viewer.canSee(player))
                .map(Player::getName)
                .toList();
    }

    protected final Player requirePlayer(CommandSender sender) {
        if (sender instanceof Player player) {
            return player;
        }
        Messages.send(sender, "<red>Only players can use this.");
        return null;
    }

    /** Looks up an online or previously seen player and reports unknown names to the sender. */
    protected final void withPlayer(CommandSender sender, String name, Consumer<KnownPlayer> action) {
        Player online = plugin.getServer().getPlayerExact(name);
        if (online != null) {
            action.accept(new KnownPlayer(online.getUniqueId(), online.getName()));
            return;
        }
        plugin.tasks().then(plugin.players().findByName(name), found -> found.ifPresentOrElse(action,
                        () -> Messages.send(sender, "<red>No player called <name> has joined before.",
                                Messages.value("name", name))),
                failure -> Messages.error(sender, failure));
    }
}
