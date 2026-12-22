package dev.smpcore.teleport;

import dev.smpcore.Module;
import dev.smpcore.SMPCorePlugin;
import dev.smpcore.command.BaseCommand;
import dev.smpcore.setting.Setting;
import dev.smpcore.util.Messages;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** /tpa, /tpahere, /tpaccept, /tpdeny and /tpauto. */
public final class TpaFeature extends BaseCommand implements Module, Listener {

    private record Request(UUID requester, boolean here, long expiresAt) {
    }

    /** Requests waiting on each target, oldest first. */
    private final Map<UUID, LinkedHashMap<UUID, Request>> incoming = new HashMap<>();

    public TpaFeature(SMPCorePlugin plugin) {
        super(plugin);
    }

    @Override
    public void enable() {
        register("tpa", "tpahere", "tpaccept", "tpdeny", "tpauto");
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    private LinkedHashMap<UUID, Request> pending(UUID target) {
        LinkedHashMap<UUID, Request> requests = incoming.computeIfAbsent(target, key -> new LinkedHashMap<>());
        long now = System.currentTimeMillis();
        requests.values().removeIf(request -> request.expiresAt() < now);
        return requests;
    }

    private void request(Player sender, String targetName, boolean here) {
        Player target = plugin.getServer().getPlayerExact(targetName);
        if (target == null || !sender.canSee(target)) {
            Messages.send(sender, "<red>That player is not online.");
            return;
        }
        UUID from = sender.getUniqueId();
        UUID to = target.getUniqueId();
        if (from.equals(to)) {
            Messages.send(sender, "<red>You cannot teleport to yourself.");
            return;
        }
        if (plugin.social().isIgnoring(to, from) || !plugin.settings().tier(to, Setting.TPA_REQUESTS)
                .allows(plugin.social().isFriend(from, to))) {
            Messages.send(sender, "<red>That player is not accepting your teleport requests.");
            return;
        }
        if (!plugin.teleports().allowed(sender)) {
            return;
        }
        long seconds = Math.max(5, plugin.configs().main().getLong("teleport.tpa-expiry-seconds", 60));
        Request request = new Request(from, here, System.currentTimeMillis() + seconds * 1000);
        boolean automatic = plugin.settings().enabled(to,
                here ? Setting.TPAHERE_AUTO_ACCEPT : Setting.TPA_AUTO_ACCEPT)
                || plugin.social().autoAccepts(to, from);
        if (automatic) {
            Messages.send(sender, "<green><name> accepted automatically.", Messages.value("name", target.getName()));
            Messages.send(target, "<gray>Auto-accepted a teleport request from <yellow><name></yellow>.",
                    Messages.value("name", sender.getName()));
            fulfil(target, request);
            return;
        }
        LinkedHashMap<UUID, Request> requests = pending(to);
        requests.remove(from);
        requests.put(from, request);
        Messages.send(sender, "<gray>Request sent to <yellow><name></yellow>. It expires in " + seconds + "s.",
                Messages.value("name", target.getName()));
        String text = here ? "wants you to teleport to them" : "wants to teleport to you";
        // Player names are restricted to word characters, so they are safe inside a command tag.
        Messages.send(target, "<yellow><name></yellow> <gray>" + text + ". "
                        + "<click:run_command:'/tpaccept " + sender.getName() + "'><green><bold>[Accept]</bold></green></click> "
                        + "<click:run_command:'/tpdeny " + sender.getName() + "'><red><bold>[Deny]</bold></red></click>",
                Messages.value("name", sender.getName()));
    }

    private void fulfil(Player target, Request request) {
        Player requester = plugin.getServer().getPlayer(request.requester());
        if (requester == null) {
            Messages.send(target, "<red>That player is no longer online.");
            return;
        }
        Player traveller = request.here() ? target : requester;
        UUID destination = request.here() ? requester.getUniqueId() : target.getUniqueId();
        plugin.teleports().teleport(traveller, "tpa", () -> {
            Player anchor = plugin.getServer().getPlayer(destination);
            return anchor == null || anchor.isDead() ? null : anchor.getLocation();
        });
    }

    private void answer(Player target, String name, boolean accept) {
        LinkedHashMap<UUID, Request> requests = pending(target.getUniqueId());
        Request request = null;
        if (name == null) {
            for (Request candidate : requests.values()) {
                request = candidate;
            }
        } else {
            Player requester = plugin.getServer().getPlayerExact(name);
            request = requester == null ? null : requests.get(requester.getUniqueId());
        }
        if (request == null) {
            Messages.send(target, "<red>You have no such teleport request.");
            return;
        }
        requests.remove(request.requester());
        Player requester = plugin.getServer().getPlayer(request.requester());
        if (requester != null) {
            Messages.send(requester, accept ? "<green><name> accepted your request."
                    : "<red><name> denied your request.", Messages.value("name", target.getName()));
        }
        if (accept) {
            Messages.send(target, "<green>Request accepted.");
            fulfil(target, request);
        } else {
            Messages.send(target, "<yellow>Request denied.");
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        incoming.remove(event.getPlayer().getUniqueId());
        incoming.values().forEach(requests -> requests.remove(event.getPlayer().getUniqueId()));
    }

    @Override
    protected boolean run(CommandSender sender, String command, String[] args) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return true;
        }
        switch (command) {
            case "tpa", "tpahere" -> {
                if (args.length != 1) {
                    return false;
                }
                request(player, args[0], command.equals("tpahere"));
            }
            case "tpaccept", "tpdeny" -> answer(player, args.length == 0 ? null : args[0],
                    command.equals("tpaccept"));
            default -> {
                UUID id = player.getUniqueId();
                boolean enable = !(plugin.settings().enabled(id, Setting.TPA_AUTO_ACCEPT)
                        && plugin.settings().enabled(id, Setting.TPAHERE_AUTO_ACCEPT));
                plugin.settings().set(id, Setting.TPA_AUTO_ACCEPT, Boolean.toString(enable));
                plugin.settings().set(id, Setting.TPAHERE_AUTO_ACCEPT, Boolean.toString(enable));
                Messages.send(player, "<gray>Teleport auto-accept: " + (enable ? "<green>ON" : "<red>OFF"));
            }
        }
        return true;
    }

    @Override
    protected List<String> suggest(CommandSender sender, String command, String[] args) {
        return args.length == 1 && !command.equals("tpauto") ? onlineNames(sender) : List.of();
    }
}
