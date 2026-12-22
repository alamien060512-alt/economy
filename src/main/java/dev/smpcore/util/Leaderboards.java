package dev.smpcore.util;

import dev.smpcore.SMPCorePlugin;
import dev.smpcore.database.DatabaseManager;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.function.LongFunction;

/** The paginated chat leaderboards behind /baltop and /playtimetop. */
public final class Leaderboards {

    public enum Board {
        MONEY("Richest Players", "baltop", "balances", "money_cents", Formats::money),
        PLAYTIME("Top Playtime", "playtimetop", "stats", "playtime_seconds", Formats::duration);

        private final String title;
        private final String command;
        private final String table;
        private final String column;
        private final LongFunction<String> format;

        Board(String title, String command, String table, String column, LongFunction<String> format) {
            this.title = title;
            this.command = command;
            this.table = table;
            this.column = column;
            this.format = format;
        }
    }

    private record Row(String name, long value) {
    }

    private record Page(int number, int pages, List<Row> rows, long ownRank, long ownValue) {
    }

    private Leaderboards() {
    }

    public static void show(SMPCorePlugin plugin, CommandSender sender, Board board, String[] args) {
        int requested = 1;
        if (args.length > 0) {
            try {
                requested = Math.max(1, Integer.parseInt(args[0]));
            } catch (NumberFormatException exception) {
                Messages.send(sender, "<red>The page must be a number.");
                return;
            }
        }
        int wanted = requested;
        int size = Math.clamp(plugin.configs().main().getInt("leaderboards.entries-per-page", 10), 1, 20);
        String viewer = sender instanceof Player player ? player.getUniqueId().toString() : null;

        // Table and column names are constants from the enum. A transaction orders this after queued writes.
        plugin.tasks().then(plugin.database().transaction(connection -> {
            long total = 0;
            try (PreparedStatement statement = DatabaseManager.prepare(connection, "SELECT COUNT(*) FROM "
                    + board.table + " t JOIN players p ON p.uuid = t.uuid");
                 ResultSet result = statement.executeQuery()) {
                if (result.next()) {
                    total = result.getLong(1);
                }
            }
            int pages = (int) Math.max(1, (total + size - 1) / size);
            int number = Math.min(wanted, pages);
            List<Row> rows = new ArrayList<>();
            try (PreparedStatement statement = DatabaseManager.prepare(connection, "SELECT p.name, t." + board.column
                    + " FROM " + board.table + " t JOIN players p ON p.uuid = t.uuid ORDER BY t." + board.column
                    + " DESC, p.name_lower LIMIT ? OFFSET ?", size, (long) (number - 1) * size);
                 ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    rows.add(new Row(result.getString(1), result.getLong(2)));
                }
            }
            long rank = 0;
            long value = 0;
            if (viewer != null) {
                try (PreparedStatement statement = DatabaseManager.prepare(connection, "SELECT t." + board.column
                        + ", (SELECT COUNT(*) + 1 FROM " + board.table + " o WHERE o." + board.column + " > t."
                        + board.column + ") FROM " + board.table + " t WHERE t.uuid = ?", viewer);
                     ResultSet result = statement.executeQuery()) {
                    if (result.next()) {
                        value = result.getLong(1);
                        rank = result.getLong(2);
                    }
                }
            }
            return new Page(number, pages, rows, rank, value);
        }), page -> render(sender, board, page, size), failure -> Messages.error(sender, failure));
    }

    private static void render(CommandSender sender, Board board, Page page, int size) {
        Messages.send(sender, "<gold><bold>" + board.title + "</bold> <gray>(page " + page.number()
                + "/" + page.pages() + ")");
        int rank = (page.number() - 1) * size;
        for (Row row : page.rows()) {
            Messages.send(sender, "<yellow>#" + ++rank + " <white><name> <dark_gray>- <green><value>",
                    Messages.value("name", row.name()), Messages.value("value", board.format.apply(row.value())));
        }
        String previous = page.number() > 1
                ? "<click:run_command:'/" + board.command + " " + (page.number() - 1) + "'><yellow>[Previous]</click>"
                : "<dark_gray>[Previous]";
        String next = page.number() < page.pages()
                ? "<click:run_command:'/" + board.command + " " + (page.number() + 1) + "'><yellow>[Next]</click>"
                : "<dark_gray>[Next]";
        Messages.send(sender, previous + "  " + next);
        if (page.ownRank() > 0) {
            Messages.send(sender, "<gray>Your rank: <yellow>#" + page.ownRank() + " <dark_gray>- <green><value>",
                    Messages.value("value", board.format.apply(page.ownValue())));
        }
    }
}
