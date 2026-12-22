package dev.smpcore.item.lore;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListener;
import com.github.retrooper.packetevents.event.PacketListenerCommon;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientCreativeInventoryAction;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetCursorItem;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPlayerInventory;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetSlot;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerWindowItems;
import dev.smpcore.setting.Setting;
import dev.smpcore.setting.SettingsService;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import org.bukkit.GameMode;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;

/**
 * Rewrites outgoing item packets so clients see prices and timers while the server's items stay
 * untouched. Only loaded when the PacketEvents plugin is present.
 */
final class PacketLoreInjector implements PacketListener {

    private final LoreDecorator decorator;
    private final SettingsService settings;
    private PacketListenerCommon registration;

    PacketLoreInjector(LoreDecorator decorator, SettingsService settings) {
        this.decorator = decorator;
        this.settings = settings;
    }

    void register() {
        registration = PacketEvents.getAPI().getEventManager().registerListener(this, PacketListenerPriority.HIGH);
    }

    void unregister() {
        if (registration != null) {
            PacketEvents.getAPI().getEventManager().unregisterListener(registration);
            registration = null;
        }
    }

    @Override
    public void onPacketSend(PacketSendEvent event) {
        PacketTypeCommon type = event.getPacketType();
        if (type != PacketType.Play.Server.SET_SLOT && type != PacketType.Play.Server.WINDOW_ITEMS
                && type != PacketType.Play.Server.SET_CURSOR_ITEM
                && type != PacketType.Play.Server.SET_PLAYER_INVENTORY) {
            return;
        }
        Player player = event.getPlayer();
        // Creative clients send their copy of an item back as the real one, so they get no extra lore.
        if (player == null || player.getGameMode() == GameMode.CREATIVE) {
            return;
        }
        boolean worth = settings.enabled(player.getUniqueId(), Setting.ITEM_WORTH_LORE);

        if (type == PacketType.Play.Server.SET_SLOT) {
            WrapperPlayServerSetSlot wrapper = new WrapperPlayServerSetSlot(event);
            ItemStack changed = decorate(wrapper.getItem(), worth);
            if (changed != null) {
                wrapper.setItem(changed);
                event.markForReEncode(true);
            }
        } else if (type == PacketType.Play.Server.SET_CURSOR_ITEM) {
            WrapperPlayServerSetCursorItem wrapper = new WrapperPlayServerSetCursorItem(event);
            ItemStack changed = decorate(wrapper.getStack(), worth);
            if (changed != null) {
                wrapper.setStack(changed);
                event.markForReEncode(true);
            }
        } else if (type == PacketType.Play.Server.SET_PLAYER_INVENTORY) {
            WrapperPlayServerSetPlayerInventory wrapper = new WrapperPlayServerSetPlayerInventory(event);
            ItemStack changed = decorate(wrapper.getStack(), worth);
            if (changed != null) {
                wrapper.setStack(changed);
                event.markForReEncode(true);
            }
        } else {
            decorateWindow(event, new WrapperPlayServerWindowItems(event), worth);
        }
    }

    private void decorateWindow(PacketSendEvent event, WrapperPlayServerWindowItems wrapper, boolean worth) {
        List<ItemStack> items = new ArrayList<>(wrapper.getItems());
        boolean modified = false;
        for (int i = 0; i < items.size(); i++) {
            ItemStack changed = decorate(items.get(i), worth);
            if (changed != null) {
                items.set(i, changed);
                modified = true;
            }
        }
        ItemStack carried = wrapper.getCarriedItem().map(item -> decorate(item, worth)).orElse(null);
        if (modified) {
            wrapper.setItems(items);
        }
        if (carried != null) {
            wrapper.setCarriedItem(carried);
        }
        if (modified || carried != null) {
            event.markForReEncode(true);
        }
    }

    @Override
    public void onPacketReceive(PacketReceiveEvent event) {
        if (event.getPacketType() != PacketType.Play.Client.CREATIVE_INVENTORY_ACTION) {
            return;
        }
        WrapperPlayClientCreativeInventoryAction wrapper = new WrapperPlayClientCreativeInventoryAction(event);
        ItemStack item = wrapper.getItemStack();
        if (item == null || item.isEmpty()) {
            return;
        }
        org.bukkit.inventory.ItemStack stripped = decorator.strip(SpigotConversionUtil.toBukkitItemStack(item));
        if (stripped != null) {
            wrapper.setItemStack(SpigotConversionUtil.fromBukkitItemStack(stripped));
            event.markForReEncode(true);
        }
    }

    private ItemStack decorate(ItemStack item, boolean worth) {
        if (item == null || item.isEmpty()) {
            return null;
        }
        org.bukkit.inventory.ItemStack decorated =
                decorator.decorate(SpigotConversionUtil.toBukkitItemStack(item), worth);
        return decorated == null ? null : SpigotConversionUtil.fromBukkitItemStack(decorated);
    }
}
