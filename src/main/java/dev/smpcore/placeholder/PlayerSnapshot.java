package dev.smpcore.placeholder;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Immutable view of one player's persisted data. A rank of 0 means unranked. */
public record PlayerSnapshot(
        long moneyCents,
        long shards,
        long playtimeSeconds,
        long kills,
        long deaths,
        long bountyCents,
        Set<UUID> friends,
        String teamName,
        String teamTag,
        long teamBankCents,
        Map<String, Long> crateKeys,
        long balanceRank,
        long playtimeRank) {

    public static final PlayerSnapshot EMPTY =
            new PlayerSnapshot(0, 0, 0, 0, 0, 0, Set.of(), "", "", 0, Map.of(), 0, 0);
}
