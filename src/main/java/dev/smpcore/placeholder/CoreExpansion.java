package dev.smpcore.placeholder;

import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/** Exposes {@link PlaceholderService} to PlaceholderAPI. Only loaded when PlaceholderAPI is present. */
final class CoreExpansion extends PlaceholderExpansion {

    private final Plugin plugin;
    private final PlaceholderService service;

    CoreExpansion(Plugin plugin, PlaceholderService service) {
        this.plugin = plugin;
        this.service = service;
    }

    @Override
    public @NotNull String getIdentifier() {
        return "core";
    }

    @Override
    public @NotNull String getAuthor() {
        return "SMPCore";
    }

    @Override
    public @NotNull String getVersion() {
        return plugin.getPluginMeta().getVersion();
    }

    @Override
    public boolean persist() {
        return true;
    }

    @Override
    public @Nullable String onRequest(OfflinePlayer player, @NotNull String params) {
        return service.resolve(player == null ? null : player.getUniqueId(), params);
    }
}
