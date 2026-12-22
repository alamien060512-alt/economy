package dev.smpcore.economy;

import dev.smpcore.SMPCorePlugin;
import dev.smpcore.command.BaseCommand;
import dev.smpcore.database.DatabaseManager;
import dev.smpcore.database.TradeException;
import dev.smpcore.player.PlayerDirectory.KnownPlayer;
import dev.smpcore.setting.Setting;
import dev.smpcore.setting.SettingsService;
import dev.smpcore.social.SocialService;
import dev.smpcore.util.Formats;
import dev.smpcore.util.Leaderboards;
import dev.smpcore.util.Messages;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalLong;
import java.util.function.BiConsumer;

/** /bal, /baltop, /pay, /eco, /shards and /shardadmin. */
public final class EconomyCommands extends BaseCommand {

    private final Map<String, BiConsumer<CommandSender, String[]>> shardAdminExtras = new HashMap<>();

    public EconomyCommands(SMPCorePlugin plugin) {
        super(plugin);
    }

    public void enable() {
        register("bal", "baltop", "pay", "eco", "shards", "shardadmin");
    }

    /** Lets another feature add a /shardadmin subcommand; it receives all arguments. */
    public void addShardAdminSubcommand(String name, BiConsumer<CommandSender, String[]> handler) {
        shardAdminExtras.put(name.toLowerCase(Locale.ROOT), handler);
    }

    @Override
    protected boolean run(CommandSender sender, String command, String[] args) {
        return switch (command) {
            case "bal" -> balance(sender, args);
            case "baltop" -> {
                Leaderboards.show(plugin, sender, Leaderboards.Board.MONEY, args);
                yield true;
            }
            case "pay" -> pay(sender, args);
            case "eco" -> eco(sender, args);
            case "shards" -> shards(sender);
            case "shardadmin" -> shardAdmin(sender, args);
            default -> false;
        };
    }

    private boolean balance(CommandSender sender, String[] args) {
        if (args.length == 0) {
            Player player = requirePlayer(sender);
            if (player != null) {
                plugin.tasks().then(plugin.economy().balance(player.getUniqueId()), balance ->
                        Messages.send(player, "<gray>Balance: <green><amount>",
                                Messages.money("amount", balance.moneyCents())));
            }
            return true;
        }
        withPlayer(sender, args[0], target -> plugin.tasks().then(plugin.economy().balance(target.uuid()), balance ->
                Messages.send(sender, "<gray><name>'s balance: <green><amount>",
                        Messages.value("name", target.name()), Messages.money("amount", balance.moneyCents()))));
        return true;
    }

    private boolean pay(CommandSender sender, String[] args) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return true;
        }
        if (args.length != 2) {
            return false;
        }
        OptionalLong amount = Formats.parseCents(args[1]);
        long minimum = Formats.toCents(plugin.configs().main().getDouble("economy.min-pay", 1));
        if (amount.isEmpty() || amount.getAsLong() < minimum) {
            Messages.send(player, "<red>The smallest payment is <amount>.", Messages.money("amount", minimum));
            return true;
        }
        withPlayer(player, args[0], target -> transfer(player, target, amount.getAsLong()));
        return true;
    }

    private void transfer(Player sender, KnownPlayer target, long cents) {
        if (target.uuid().equals(sender.getUniqueId())) {
            Messages.send(sender, "<red>You cannot pay yourself.");
            return;
        }
        String senderName = sender.getName();
        plugin.tasks().then(plugin.economy().execute(ledger -> {
            if (SocialService.storedIgnore(ledger.connection(), target.uuid(), sender.getUniqueId())
                    || !SettingsService.storedTier(ledger.connection(), target.uuid(), Setting.PAY).allows(
                    SocialService.storedFriends(ledger.connection(), sender.getUniqueId(), target.uuid()))) {
                throw new TradeException("<red>That player is not accepting your payments.");
            }
            if (ledger.money(target.uuid()) > plugin.economy().maxCents() - cents) {
                throw new TradeException("<red>That player cannot hold that much money.");
            }
            ledger.withdraw(sender.getUniqueId(), cents);
            ledger.deposit(target.uuid(), cents);
            return null;
        }), ignored -> {
            Messages.send(sender, "<gray>You paid <name> <green><amount>",
                    Messages.value("name", target.name()), Messages.money("amount", cents));
            Player receiver = plugin.getServer().getPlayer(target.uuid());
            if (receiver != null) {
                Messages.send(receiver, "<gray><name> paid you <green><amount>",
                        Messages.value("name", senderName), Messages.money("amount", cents));
            }
        }, failure -> Messages.error(sender, failure));
    }

    private boolean eco(CommandSender sender, String[] args) {
        if (args.length != 3) {
            return false;
        }
        String action = args[0].toLowerCase(Locale.ROOT);
        if (!List.of("give", "take", "set").contains(action)) {
            return false;
        }
        OptionalLong parsed = args[2].equals("0") && action.equals("set")
                ? OptionalLong.of(0) : Formats.parseCents(args[2]);
        if (parsed.isEmpty()) {
            Messages.send(sender, "<red>That is not a valid amount.");
            return true;
        }
        long cents = parsed.getAsLong();
        withPlayer(sender, args[1], target -> plugin.tasks().then(plugin.economy().execute(ledger -> {
            long current = ledger.money(target.uuid());
            long updated = switch (action) {
                case "give" -> current > Long.MAX_VALUE - cents ? Long.MAX_VALUE : current + cents;
                case "take" -> Math.max(0, current - cents);
                default -> cents;
            };
            ledger.setMoney(target.uuid(), updated);
            return ledger.money(target.uuid());
        }), balance -> Messages.send(sender, "<gray><name> now has <green><amount>",
                        Messages.value("name", target.name()), Messages.money("amount", balance)),
                failure -> Messages.error(sender, failure)));
        return true;
    }

    private boolean shards(CommandSender sender) {
        Player player = requirePlayer(sender);
        if (player != null) {
            plugin.tasks().then(plugin.economy().balance(player.getUniqueId()), balance ->
                    Messages.send(player, "<gray>Shards: <light_purple><amount>",
                            Messages.value("amount", Formats.number(balance.shards()))));
        }
        return true;
    }

    private boolean shardAdmin(CommandSender sender, String[] args) {
        if (args.length == 0) {
            return false;
        }
        String action = args[0].toLowerCase(Locale.ROOT);
        BiConsumer<CommandSender, String[]> extra = shardAdminExtras.get(action);
        if (extra != null) {
            extra.accept(sender, args);
            return true;
        }
        if (args.length != 3 || !List.of("give", "take", "set").contains(action)) {
            return false;
        }
        long amount;
        try {
            amount = Long.parseLong(args[2]);
        } catch (NumberFormatException exception) {
            return false;
        }
        if (amount < 0 || amount > 1_000_000_000_000L) {
            Messages.send(sender, "<red>Amount out of range.");
            return true;
        }
        withPlayer(sender, args[1], target -> plugin.tasks().then(plugin.economy().execute(ledger -> {
            long current = ledger.shards(target.uuid());
            ledger.setShards(target.uuid(), switch (action) {
                case "give" -> current + amount;
                case "take" -> Math.max(0, current - amount);
                default -> amount;
            });
            return ledger.shards(target.uuid());
        }), balance -> Messages.send(sender, "<gray><name> now has <light_purple><amount></light_purple> shards",
                        Messages.value("name", target.name()), Messages.value("amount", Formats.number(balance))),
                failure -> Messages.error(sender, failure)));
        return true;
    }

    @Override
    protected List<String> suggest(CommandSender sender, String command, String[] args) {
        if (command.equals("eco") || command.equals("shardadmin")) {
            if (args.length == 1) {
                List<String> options = new java.util.ArrayList<>(List.of("give", "take", "set"));
                if (command.equals("shardadmin")) {
                    options.addAll(shardAdminExtras.keySet());
                }
                return options;
            }
            return args.length == 2 ? onlineNames(sender) : List.of();
        }
        return args.length == 1 && (command.equals("bal") || command.equals("pay")) ? onlineNames(sender) : List.of();
    }
}
