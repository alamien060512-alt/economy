package dev.smpcore.team;

import dev.smpcore.teleport.StoredLocation;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** A team as cached in memory. Main thread only; the database remains authoritative for the bank. */
public final class Team {

    public enum Rank {
        LEADER,
        OFFICER,
        MEMBER;

        public boolean atLeast(Rank other) {
            return ordinal() <= other.ordinal();
        }
    }

    private final long id;
    private final String name;
    private final String tag;
    private final Map<UUID, Rank> members = new LinkedHashMap<>();
    long bankCents;
    long kills;
    boolean friendlyFire;
    StoredLocation home;

    Team(long id, String name, String tag) {
        this.id = id;
        this.name = name;
        this.tag = tag;
    }

    public long id() {
        return id;
    }

    public String name() {
        return name;
    }

    public String tag() {
        return tag;
    }

    public long bankCents() {
        return bankCents;
    }

    public long kills() {
        return kills;
    }

    public boolean friendlyFire() {
        return friendlyFire;
    }

    public StoredLocation home() {
        return home;
    }

    public Map<UUID, Rank> members() {
        return members;
    }
}
