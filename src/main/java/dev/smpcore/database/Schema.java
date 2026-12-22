package dev.smpcore.database;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

/**
 * Table definitions. All money columns are integer cents, all timestamps are epoch milliseconds
 * and all UUIDs are their canonical string form.
 */
final class Schema {

    private static final int VERSION = 1;

    private static final List<String> STATEMENTS = List.of(
            """
            CREATE TABLE IF NOT EXISTS meta (
                key TEXT PRIMARY KEY,
                value TEXT NOT NULL)""",
            """
            CREATE TABLE IF NOT EXISTS players (
                uuid TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                name_lower TEXT NOT NULL,
                ip_hash TEXT,
                first_seen INTEGER NOT NULL,
                last_seen INTEGER NOT NULL)""",
            "CREATE INDEX IF NOT EXISTS idx_players_name ON players(name_lower)",
            """
            CREATE TABLE IF NOT EXISTS balances (
                uuid TEXT PRIMARY KEY,
                money_cents INTEGER NOT NULL DEFAULT 0 CHECK (money_cents >= 0),
                shards INTEGER NOT NULL DEFAULT 0 CHECK (shards >= 0))""",
            "CREATE INDEX IF NOT EXISTS idx_balances_money ON balances(money_cents DESC)",
            """
            CREATE TABLE IF NOT EXISTS stats (
                uuid TEXT PRIMARY KEY,
                kills INTEGER NOT NULL DEFAULT 0,
                deaths INTEGER NOT NULL DEFAULT 0,
                playtime_seconds INTEGER NOT NULL DEFAULT 0,
                money_spent_cents INTEGER NOT NULL DEFAULT 0,
                money_earned_cents INTEGER NOT NULL DEFAULT 0,
                bounties_claimed INTEGER NOT NULL DEFAULT 0,
                blocks_mined INTEGER NOT NULL DEFAULT 0,
                market_sales INTEGER NOT NULL DEFAULT 0,
                market_purchases INTEGER NOT NULL DEFAULT 0)""",
            "CREATE INDEX IF NOT EXISTS idx_stats_playtime ON stats(playtime_seconds DESC)",
            """
            CREATE TABLE IF NOT EXISTS crate_keys (
                uuid TEXT NOT NULL,
                crate TEXT NOT NULL,
                amount INTEGER NOT NULL CHECK (amount >= 0),
                PRIMARY KEY (uuid, crate))""",
            """
            CREATE TABLE IF NOT EXISTS crate_blocks (
                world TEXT NOT NULL,
                x INTEGER NOT NULL,
                y INTEGER NOT NULL,
                z INTEGER NOT NULL,
                crate TEXT NOT NULL,
                PRIMARY KEY (world, x, y, z))""",
            """
            CREATE TABLE IF NOT EXISTS spawners (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                world TEXT NOT NULL,
                x INTEGER NOT NULL,
                y INTEGER NOT NULL,
                z INTEGER NOT NULL,
                type TEXT NOT NULL,
                stack_count INTEGER NOT NULL CHECK (stack_count > 0),
                hologram_uuid TEXT,
                UNIQUE (world, x, y, z))""",
            """
            CREATE TABLE IF NOT EXISTS spawner_drops (
                spawner_id INTEGER NOT NULL REFERENCES spawners(id) ON DELETE CASCADE,
                material TEXT NOT NULL,
                amount INTEGER NOT NULL CHECK (amount >= 0),
                PRIMARY KEY (spawner_id, material))""",
            """
            CREATE TABLE IF NOT EXISTS auction_listings (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                seller_uuid TEXT NOT NULL,
                item BLOB NOT NULL,
                price_cents INTEGER NOT NULL CHECK (price_cents > 0),
                created_at INTEGER NOT NULL,
                expires_at INTEGER NOT NULL,
                shard_expires_at INTEGER,
                status TEXT NOT NULL DEFAULT 'ACTIVE')""",
            "CREATE INDEX IF NOT EXISTS idx_auction_status ON auction_listings(status, expires_at)",
            """
            CREATE TABLE IF NOT EXISTS buy_orders (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                buyer_uuid TEXT NOT NULL,
                material TEXT NOT NULL,
                amount_total INTEGER NOT NULL CHECK (amount_total > 0),
                amount_filled INTEGER NOT NULL DEFAULT 0 CHECK (amount_filled BETWEEN 0 AND amount_total),
                price_each_cents INTEGER NOT NULL CHECK (price_each_cents > 0),
                created_at INTEGER NOT NULL,
                status TEXT NOT NULL DEFAULT 'ACTIVE')""",
            "CREATE INDEX IF NOT EXISTS idx_orders_match ON buy_orders(status, material, price_each_cents DESC)",
            """
            CREATE TABLE IF NOT EXISTS order_claims (
                owner_uuid TEXT NOT NULL,
                material TEXT NOT NULL,
                amount INTEGER NOT NULL CHECK (amount >= 0),
                PRIMARY KEY (owner_uuid, material))""",
            """
            CREATE TABLE IF NOT EXISTS mailbox (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                owner_uuid TEXT NOT NULL,
                item BLOB NOT NULL)""",
            "CREATE INDEX IF NOT EXISTS idx_mailbox_owner ON mailbox(owner_uuid)",
            """
            CREATE TABLE IF NOT EXISTS bounties (
                target_uuid TEXT PRIMARY KEY,
                total_cents INTEGER NOT NULL CHECK (total_cents > 0),
                updated_at INTEGER NOT NULL)""",
            """
            CREATE TABLE IF NOT EXISTS bounty_contributions (
                target_uuid TEXT NOT NULL REFERENCES bounties(target_uuid) ON DELETE CASCADE,
                contributor_uuid TEXT NOT NULL,
                amount_cents INTEGER NOT NULL CHECK (amount_cents > 0),
                contributor_ip_hash TEXT,
                PRIMARY KEY (target_uuid, contributor_uuid))""",
            """
            CREATE TABLE IF NOT EXISTS bounty_claims (
                killer_uuid TEXT NOT NULL,
                target_uuid TEXT NOT NULL,
                amount_cents INTEGER NOT NULL,
                claimed_at INTEGER NOT NULL)""",
            "CREATE INDEX IF NOT EXISTS idx_bounty_claims ON bounty_claims(killer_uuid, target_uuid, claimed_at)",
            """
            CREATE TABLE IF NOT EXISTS homes (
                uuid TEXT NOT NULL,
                slot INTEGER NOT NULL,
                name TEXT NOT NULL,
                world TEXT NOT NULL,
                x REAL NOT NULL,
                y REAL NOT NULL,
                z REAL NOT NULL,
                yaw REAL NOT NULL,
                pitch REAL NOT NULL,
                PRIMARY KEY (uuid, slot))""",
            """
            CREATE TABLE IF NOT EXISTS warps (
                name TEXT PRIMARY KEY COLLATE NOCASE,
                world TEXT NOT NULL,
                x REAL NOT NULL,
                y REAL NOT NULL,
                z REAL NOT NULL,
                yaw REAL NOT NULL,
                pitch REAL NOT NULL,
                icon TEXT)""",
            """
            CREATE TABLE IF NOT EXISTS teams (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL UNIQUE COLLATE NOCASE,
                tag TEXT NOT NULL UNIQUE COLLATE NOCASE,
                bank_cents INTEGER NOT NULL DEFAULT 0 CHECK (bank_cents >= 0),
                friendly_fire INTEGER NOT NULL DEFAULT 0,
                kills INTEGER NOT NULL DEFAULT 0,
                home_world TEXT,
                home_x REAL,
                home_y REAL,
                home_z REAL,
                home_yaw REAL,
                home_pitch REAL,
                created_at INTEGER NOT NULL)""",
            """
            CREATE TABLE IF NOT EXISTS team_members (
                uuid TEXT PRIMARY KEY,
                team_id INTEGER NOT NULL REFERENCES teams(id) ON DELETE CASCADE,
                rank TEXT NOT NULL)""",
            "CREATE INDEX IF NOT EXISTS idx_team_members ON team_members(team_id)",
            """
            CREATE TABLE IF NOT EXISTS follows (
                follower_uuid TEXT NOT NULL,
                target_uuid TEXT NOT NULL,
                PRIMARY KEY (follower_uuid, target_uuid))""",
            "CREATE INDEX IF NOT EXISTS idx_follows_target ON follows(target_uuid)",
            """
            CREATE TABLE IF NOT EXISTS friend_options (
                owner_uuid TEXT NOT NULL,
                friend_uuid TEXT NOT NULL,
                auto_accept_tpa INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (owner_uuid, friend_uuid))""",
            """
            CREATE TABLE IF NOT EXISTS ignores (
                blocker_uuid TEXT NOT NULL,
                ignored_uuid TEXT NOT NULL,
                PRIMARY KEY (blocker_uuid, ignored_uuid))""",
            """
            CREATE TABLE IF NOT EXISTS player_settings (
                uuid TEXT NOT NULL,
                setting_key TEXT NOT NULL,
                value TEXT NOT NULL,
                PRIMARY KEY (uuid, setting_key))""",
            """
            CREATE TABLE IF NOT EXISTS reports (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                reporter_uuid TEXT NOT NULL,
                target_uuid TEXT NOT NULL,
                reason TEXT NOT NULL,
                created_at INTEGER NOT NULL)""",
            "CREATE INDEX IF NOT EXISTS idx_reports_target ON reports(target_uuid)",
            """
            CREATE TABLE IF NOT EXISTS sus_logs (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                target_uuid TEXT NOT NULL,
                source TEXT NOT NULL,
                check_name TEXT NOT NULL,
                details TEXT,
                weight INTEGER NOT NULL,
                created_at INTEGER NOT NULL)""",
            "CREATE INDEX IF NOT EXISTS idx_sus_logs_target ON sus_logs(target_uuid, created_at DESC)",
            """
            CREATE TABLE IF NOT EXISTS sus_scores (
                uuid TEXT PRIMARY KEY,
                score INTEGER NOT NULL DEFAULT 0 CHECK (score BETWEEN 0 AND 100),
                frozen INTEGER NOT NULL DEFAULT 0)"""
    );

    private Schema() {
    }

    static void migrate(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            try (ResultSet result = statement.executeQuery("PRAGMA user_version")) {
                int current = result.next() ? result.getInt(1) : 0;
                if (current > VERSION) {
                    throw new SQLException("Database version " + current + " is newer than this plugin supports.");
                }
            }
            for (String sql : STATEMENTS) {
                statement.execute(sql);
            }
            statement.execute("PRAGMA user_version = " + VERSION);
        }
    }
}
