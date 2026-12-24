package dev.smpcore.social;

import dev.smpcore.Module;
import dev.smpcore.SMPCorePlugin;
import dev.smpcore.command.BaseCommand;
import dev.smpcore.database.DatabaseManager;
import dev.smpcore.player.PlayerDirectory.KnownPlayer;
import dev.smpcore.setting.Setting;
import dev.smpcore.team.Team;
import dev.smpcore.util.Messages;
import dev.smpcore.util.Text;
import io.papermc.paper.chat.ChatRenderer;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Sound;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** Following, private messages, ignoring, public chat rules and friend join/leave notices. */
public final class SocialFeature extends BaseCommand implements Module, Listener {

    private final Map<UUID, UUID> lastMessaged = new HashMap<>();

    public SocialFeature(SMPCorePlugin plugin) {
        super(plugin);
    }

    @Override
    public void enable() {
        register("follow", "unfollow", "friends", "msg", "r", "ignore", "ignorelist");
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        // Social data is queued to load before this listener runs, so wait for the queue to pass it.
        plugin.players().onReady(player -> plugin.tasks().then(
                plugin.database().transaction(connection -> null), ignored -> notifyFriends(player, "joined")));
    }

    private void notifyFriends(Player subject, String verb) {
        UUID id = subject.getUniqueId();
        for (UUID friend : plugin.social().friends(id)) {
            Player online = plugin.getServer().getPlayer(friend);
            if (online != null && plugin.settings().enabled(friend, Setting.FRIEND_JOIN_ALERTS)) {
                Messages.send(online, "<light_purple>Friend <dark_gray>» <gray><name> " + verb + ".",
                        Messages.value("name", subject.getName()));
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onQuit(PlayerQuitEvent event) {
        notifyFriends(event.getPlayer(), "left");
        lastMessaged.remove(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onChat(AsyncChatEvent event) {
        Player sender = event.getPlayer();
        UUID id = sender.getUniqueId();
        if (plugin.teams().inChatMode(id)) {
            event.setCancelled(true);
            plugin.getServer().getScheduler().runTask(plugin, () -> plugin.teams().chat(sender, event.message()));
            return;
        }
        if (!plugin.settings().enabled(id, Setting.PUBLIC_CHAT)) {
            event.setCancelled(true);
            Messages.send(sender, "<red>Turn public chat on in /settings to talk.");
            return;
        }
        String plain = PlainTextComponentSerializer.plainText().serialize(event.message());
        List<Player> mentioned = new ArrayList<>();
        event.viewers().removeIf(viewer -> {
            if (!(viewer instanceof Player player) || player.equals(sender)) {
                return false;
            }
            UUID viewerId = player.getUniqueId();
            if (!plugin.settings().enabled(viewerId, Setting.PUBLIC_CHAT)
                    || plugin.social().isIgnoring(viewerId, id)) {
                return true;
            }
            if (plugin.settings().enabled(viewerId, Setting.MENTION_SOUND) && Pattern.compile(
                            "\\b" + Pattern.quote(player.getName()) + "\\b", Pattern.CASE_INSENSITIVE)
                    .matcher(plain).find()) {
                mentioned.add(player);
            }
            return false;
        });
        if (!mentioned.isEmpty()) {
            plugin.getServer().getScheduler().runTask(plugin, () -> mentioned.forEach(player ->
                    player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1f, 1.5f)));
        }
        Team team = plugin.teams().teamOf(id);
        Component rank = plugin.ranks().shownInChat() ? plugin.ranks().prefix(sender) : Component.empty();
        if (team != null || !rank.equals(Component.empty())) {
            ChatRenderer previous = event.renderer();
            Component tag = team == null ? Component.empty()
                    : Text.mm("<dark_gray>[<aqua><tag></aqua>] ", Messages.value("tag", team.tag()));
            event.renderer((source, displayName, message, viewer) -> tag.append(previous.render(source,
                    Component.text().append(rank).append(displayName).build(), message, viewer)));
        }
    }

    private void follow(Player player, KnownPlayer target, boolean follow) {
        UUID id = player.getUniqueId();
        if (target.uuid().equals(id)) {
            Messages.send(player, "<red>You cannot follow yourself.");
            return;
        }
        boolean following = plugin.social().following(id).contains(target.uuid());
        if (following == follow) {
            Messages.send(player, follow ? "<red>You already follow that player."
                    : "<red>You do not follow that player.");
            return;
        }
        plugin.social().setFollowing(id, target.uuid(), follow);
        plugin.placeholders().reload(id);
        plugin.placeholders().reload(target.uuid());
        Messages.send(player, follow ? "<green>Following <name>." : "<yellow>Unfollowed <name>.",
                Messages.value("name", target.name()));
        Player online = plugin.getServer().getPlayer(target.uuid());
        if (follow && online != null && !plugin.social().isIgnoring(target.uuid(), id)) {
            if (plugin.social().isFriend(id, target.uuid())) {
                Messages.send(online, "<light_purple>You and <name> are now friends.",
                        Messages.value("name", player.getName()));
                Messages.send(player, "<light_purple>You and <name> are now friends.",
                        Messages.value("name", target.name()));
            } else {
                Messages.send(online, "<gray><name> followed you. "
                                + "<click:run_command:'/follow " + player.getName() + "'><green>[Follow back]</green></click>",
                        Messages.value("name", player.getName()));
            }
        }
    }

    private void friends(Player player) {
        Set<UUID> friends = plugin.social().friends(player.getUniqueId());
        if (friends.isEmpty()) {
            Messages.send(player, "<gray>No friends yet. Follow someone; when they follow back you are friends.");
            return;
        }
        plugin.tasks().then(plugin.database().transaction(connection -> names(connection, friends)), names -> {
            Messages.send(player, "<light_purple><bold>Friends (" + names.size() + ")");
            names.forEach((id, name) -> Messages.send(player,
                    (plugin.getServer().getPlayer(id) != null ? "<green>● " : "<dark_gray>● ") + "<white><name>",
                    Messages.value("name", name)));
        }, failure -> Messages.error(player, failure));
    }

    private static Map<UUID, String> names(java.sql.Connection connection, Set<UUID> ids)
            throws java.sql.SQLException {
        Map<UUID, String> names = new HashMap<>();
        for (UUID id : ids) {
            try (PreparedStatement statement = DatabaseManager.prepare(connection,
                    "SELECT name FROM players WHERE uuid = ?", id.toString());
                 ResultSet result = statement.executeQuery()) {
                names.put(id, result.next() ? result.getString(1) : "Unknown");
            }
        }
        return names;
    }

    private void message(Player sender, Player target, String text) {
        UUID from = sender.getUniqueId();
        UUID to = target.getUniqueId();
        if (from.equals(to)) {
            Messages.send(sender, "<red>You cannot message yourself.");
            return;
        }
        boolean staff = sender.hasPermission("core.sus.staff") || plugin.sus().isFrozen(from);
        if (!staff && (plugin.social().isIgnoring(to, from) || !plugin.settings()
                .tier(to, Setting.DIRECT_MESSAGES).allows(plugin.social().isFriend(from, to)))) {
            Messages.send(sender, "<red>That player is not accepting your messages.");
            return;
        }
        Messages.send(sender, "<gray>[me -> <name>] <white><message>",
                Messages.value("name", target.getName()), Messages.value("message", text));
        Messages.send(target, "<gray>[<name> -> me] <white><message>",
                Messages.value("name", sender.getName()), Messages.value("message", text));
        lastMessaged.put(from, to);
        lastMessaged.put(to, from);
    }

    private void toggleIgnore(Player player, KnownPlayer target) {
        UUID id = player.getUniqueId();
        if (target.uuid().equals(id)) {
            Messages.send(player, "<red>You cannot ignore yourself.");
            return;
        }
        boolean ignore = !plugin.social().isIgnoring(id, target.uuid());
        plugin.social().setIgnoring(id, target.uuid(), ignore);
        Messages.send(player, ignore ? "<yellow>Ignoring <name>." : "<green>No longer ignoring <name>.",
                Messages.value("name", target.name()));
    }

    private void ignoreList(Player player) {
        Set<UUID> ignored = plugin.social().ignored(player.getUniqueId());
        if (ignored.isEmpty()) {
            Messages.send(player, "<gray>You are not ignoring anyone.");
            return;
        }
        plugin.tasks().then(plugin.database().transaction(connection -> names(connection, ignored)),
                names -> Messages.send(player, "<gray>Ignored: <white><names>",
                        Messages.value("names", String.join(", ", names.values()))),
                failure -> Messages.error(player, failure));
    }

    @Override
    protected boolean run(CommandSender sender, String command, String[] args) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return true;
        }
        switch (command) {
            case "follow", "unfollow" -> {
                if (args.length != 1) {
                    return false;
                }
                withPlayer(player, args[0], target -> follow(player, target, command.equals("follow")));
            }
            case "friends" -> friends(player);
            case "msg", "r" -> {
                boolean reply = command.equals("r");
                if (args.length < (reply ? 1 : 2)) {
                    return false;
                }
                Player target = reply
                        ? lastMessaged.containsKey(player.getUniqueId())
                        ? plugin.getServer().getPlayer(lastMessaged.get(player.getUniqueId())) : null
                        : plugin.getServer().getPlayerExact(args[0]);
                if (target == null || !player.canSee(target) && !reply) {
                    Messages.send(player, reply ? "<red>Nobody to reply to." : "<red>That player is not online.");
                    return true;
                }
                message(player, target, String.join(" ", Arrays.copyOfRange(args, reply ? 0 : 1, args.length)));
            }
            case "ignore" -> {
                if (args.length != 1) {
                    return false;
                }
                withPlayer(player, args[0], target -> toggleIgnore(player, target));
            }
            default -> ignoreList(player);
        }
        return true;
    }

    @Override
    protected List<String> suggest(CommandSender sender, String command, String[] args) {
        return args.length == 1 && !command.equals("r") ? onlineNames(sender) : List.of();
    }
}
