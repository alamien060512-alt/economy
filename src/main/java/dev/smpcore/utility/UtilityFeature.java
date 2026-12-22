package dev.smpcore.utility;

import dev.smpcore.Module;
import dev.smpcore.SMPCorePlugin;
import dev.smpcore.command.BaseCommand;
import dev.smpcore.util.Messages;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import java.util.List;

/** /nightvision and /ping. */
public final class UtilityFeature extends BaseCommand implements Module {

    public UtilityFeature(SMPCorePlugin plugin) {
        super(plugin);
    }

    @Override
    public void enable() {
        register("nightvision", "ping");
    }

    @Override
    protected boolean run(CommandSender sender, String command, String[] args) {
        if (command.equals("nightvision")) {
            Player player = requirePlayer(sender);
            if (player == null) {
                return true;
            }
            PotionEffect current = player.getPotionEffect(PotionEffectType.NIGHT_VISION);
            if (current != null && current.isInfinite()) {
                player.removePotionEffect(PotionEffectType.NIGHT_VISION);
                Messages.send(player, "<gray>Night vision <red>off");
            } else {
                player.addPotionEffect(new PotionEffect(PotionEffectType.NIGHT_VISION,
                        PotionEffect.INFINITE_DURATION, 0, false, false, false));
                Messages.send(player, "<gray>Night vision <green>on");
            }
            return true;
        }
        Player target = args.length == 0 ? requirePlayer(sender) : plugin.getServer().getPlayerExact(args[0]);
        if (target == null || sender instanceof Player viewer && !viewer.canSee(target)) {
            if (args.length > 0) {
                Messages.send(sender, "<red>That player is not online.");
            }
            return true;
        }
        int ping = target.getPing();
        String colour = ping < 80 ? "<green>" : ping < 160 ? "<yellow>" : ping < 300 ? "<gold>" : "<red>";
        Messages.send(sender, "<gray><name>'s ping: " + colour + ping + "ms", Messages.value("name", target.getName()));
        return true;
    }

    @Override
    protected List<String> suggest(CommandSender sender, String command, String[] args) {
        return command.equals("ping") && args.length == 1 ? onlineNames(sender) : List.of();
    }
}
