package dev.smpcore.util;

import dev.smpcore.placeholder.PlaceholderBridge;
import dev.smpcore.placeholder.PlaceholderService;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.entity.Player;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** MiniMessage rendering with placeholder support. */
public final class Text {

    private static final MiniMessage MINI = MiniMessage.miniMessage();
    private static final Pattern CORE_PLACEHOLDER = Pattern.compile("%core_([a-zA-Z0-9_]+)%");
    private static final Pattern LEGACY = Pattern.compile("§x((?:§[0-9a-fA-F]){6})|§([0-9a-fk-orA-FK-OR])");
    private static final Map<Character, String> LEGACY_TAGS = Map.ofEntries(
            Map.entry('0', "black"), Map.entry('1', "dark_blue"), Map.entry('2', "dark_green"),
            Map.entry('3', "dark_aqua"), Map.entry('4', "dark_red"), Map.entry('5', "dark_purple"),
            Map.entry('6', "gold"), Map.entry('7', "gray"), Map.entry('8', "dark_gray"),
            Map.entry('9', "blue"), Map.entry('a', "green"), Map.entry('b', "aqua"),
            Map.entry('c', "red"), Map.entry('d', "light_purple"), Map.entry('e', "yellow"),
            Map.entry('f', "white"), Map.entry('k', "obfuscated"), Map.entry('l', "bold"),
            Map.entry('m', "strikethrough"), Map.entry('n', "underlined"), Map.entry('o', "italic"),
            Map.entry('r', "reset"));

    private final PlaceholderService placeholders;
    private final PlaceholderBridge bridge;

    public Text(PlaceholderService placeholders, PlaceholderBridge bridge) {
        this.placeholders = placeholders;
        this.bridge = bridge;
    }

    public static Component mm(String message, TagResolver... resolvers) {
        return MINI.deserialize(message, resolvers);
    }

    /**
     * Renders an administrator-written template for a player: {@code %core_...%}, then PlaceholderAPI,
     * then MiniMessage. Never pass player-typed text here, as it could inject tags or placeholders.
     */
    public Component render(Player player, String template, TagResolver... resolvers) {
        String result = CORE_PLACEHOLDER.matcher(template).replaceAll(match -> {
            String value = placeholders.resolve(player.getUniqueId(), match.group(1));
            return Matcher.quoteReplacement(value != null ? value : match.group());
        });
        result = bridge.apply(player, result);
        return MINI.deserialize(legacyToMiniMessage(result), resolvers);
    }

    /** External expansions often return section-sign colour codes, which MiniMessage rejects. */
    static String legacyToMiniMessage(String input) {
        if (input.indexOf('§') < 0) {
            return input;
        }
        String converted = LEGACY.matcher(input).replaceAll(match -> {
            if (match.group(1) != null) {
                return "<reset><#" + match.group(1).replace("§", "") + ">";
            }
            char code = Character.toLowerCase(match.group(2).charAt(0));
            String tag = LEGACY_TAGS.get(code);
            boolean colour = Character.digit(code, 16) >= 0;
            return colour ? "<reset><" + tag + ">" : "<" + tag + ">";
        });
        return converted.replace("§", "");
    }

    /** Typed text made safe to put inside a MiniMessage string. */
    public static String escape(String input) {
        return net.kyori.adventure.text.minimessage.MiniMessage.miniMessage().escapeTags(input);
    }
}
