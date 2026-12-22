package dev.smpcore.item.shard;

import dev.smpcore.Module;
import dev.smpcore.SMPCorePlugin;
import dev.smpcore.player.PlayerDirectory.KnownPlayer;
import dev.smpcore.util.Messages;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.function.Consumer;

/** Timed shard gear and {@code /shardadmin giveitem}. */
public final class ShardItemFeature implements Module {

    private final SMPCorePlugin plugin;

    public ShardItemFeature(SMPCorePlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public void enable() {
        new ShardExpiry(plugin).start();
        new ShardAbilities(plugin).start();
        plugin.getServer().getPluginManager().registerEvents(new SellAxeListener(plugin), plugin);
        plugin.economyCommands().addShardAdminSubcommand("giveitem", this::giveItem);
    }

    private void giveItem(CommandSender sender, String[] args) {
        ShardItemType type = args.length == 3 ? ShardItemType.byId(args[2]) : null;
        if (type == null) {
            Messages.send(sender, "<red>Usage: /shardadmin giveitem <player> <pickaxe|shovel|axe|sellaxe|elytra>",
                    Messages.value("player", "<player>"));
            return;
        }
        withTarget(sender, args[1], target -> {
            plugin.delivery().give(target.uuid(), List.of(plugin.shardItems().create(type)));
            Messages.send(sender, "<green>Gave <name> a " + type.id() + ".", Messages.value("name", target.name()));
        });
    }

    private void withTarget(CommandSender sender, String name, Consumer<KnownPlayer> action) {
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
