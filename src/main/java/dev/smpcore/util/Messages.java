package dev.smpcore.util;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.command.CommandSender;

/** Chat output. Dynamic text goes in through unparsed placeholders so it cannot inject tags. */
public final class Messages {

    private Messages() {
    }

    public static void send(CommandSender target, String message, TagResolver... resolvers) {
        target.sendMessage(Text.mm(message, resolvers));
    }

    public static void error(CommandSender target, Throwable failure) {
        send(target, Tasks.describe(failure));
    }

    public static TagResolver value(String tag, String value) {
        return Placeholder.unparsed(tag, value);
    }

    public static TagResolver component(String tag, Component value) {
        return Placeholder.component(tag, value);
    }

    public static TagResolver money(String tag, long cents) {
        return Placeholder.unparsed(tag, Formats.money(cents));
    }
}
