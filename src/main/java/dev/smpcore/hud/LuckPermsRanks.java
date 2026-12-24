package dev.smpcore.hud;

import net.luckperms.api.LuckPerms;
import net.luckperms.api.LuckPermsProvider;
import net.luckperms.api.platform.PlayerAdapter;
import org.bukkit.entity.Player;

/** Every call into LuckPerms. Only loaded when LuckPerms is installed. */
final class LuckPermsRanks {

    private final PlayerAdapter<Player> players;

    LuckPermsRanks() {
        LuckPerms api = LuckPermsProvider.get();
        this.players = api.getPlayerAdapter(Player.class);
    }

    /** The prefix LuckPerms picks for the player, or null. */
    String prefix(Player player) {
        return players.getMetaData(player).getPrefix();
    }

    /** The highest weight among the player's groups. */
    int weight(Player player) {
        return players.getUser(player).getInheritedGroups(players.getQueryOptions(player)).stream()
                .mapToInt(group -> group.getWeight().orElse(0))
                .max().orElse(0);
    }
}
