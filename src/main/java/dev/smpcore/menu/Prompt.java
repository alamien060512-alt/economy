package dev.smpcore.menu;

import dev.smpcore.SMPCorePlugin;
import dev.smpcore.util.Items;
import dev.smpcore.util.Messages;
import dev.smpcore.util.Text;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.action.DialogActionCallback;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import net.kyori.adventure.text.event.ClickCallback;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** A built-in Minecraft dialog with text boxes, used wherever a menu needs typed input. */
public final class Prompt {

    private record Field(String key, String label, String initial) {
    }

    private final SMPCorePlugin plugin;
    private final String title;
    private final List<Field> fields = new ArrayList<>();
    private final List<DialogBody> body = new ArrayList<>();

    private Prompt(SMPCorePlugin plugin, String title) {
        this.plugin = plugin;
        this.title = title;
    }

    public static Prompt titled(SMPCorePlugin plugin, String title) {
        return new Prompt(plugin, title);
    }

    public Prompt text(String message) {
        body.add(DialogBody.plainMessage(Text.mm(message)));
        return this;
    }

    public Prompt item(ItemStack item) {
        body.add(DialogBody.item(item.clone()).build());
        return this;
    }

    public Prompt field(String key, String label, String initial) {
        fields.add(new Field(key, label, initial));
        return this;
    }

    /**
     * Closes any open inventory and shows the dialog.
     *
     * @param submit receives the typed values by field key, on the main thread
     * @param cancel run if the player presses Cancel
     */
    public void show(Player player, String confirmLabel, Consumer<Map<String, String>> submit, Runnable cancel) {
        List<DialogInput> inputs = fields.stream()
                .<DialogInput>map(field -> DialogInput.text(field.key(), Items.line(field.label()))
                        .initial(field.initial()).maxLength(32).build())
                .toList();
        DialogActionCallback confirmed = (response, audience) -> {
            Map<String, String> values = new LinkedHashMap<>();
            for (Field field : fields) {
                String value = response.getText(field.key());
                values.put(field.key(), value == null ? "" : value.trim());
            }
            later(player, () -> submit.accept(values));
        };
        DialogActionCallback cancelled = (response, audience) -> later(player, cancel);
        ClickCallback.Options once = ClickCallback.Options.builder().uses(1).lifetime(Duration.ofMinutes(5)).build();
        Dialog dialog = Dialog.create(factory -> factory.empty()
                .base(DialogBase.builder(Text.mm(title)).body(body).inputs(inputs).build())
                .type(DialogType.confirmation(
                        ActionButton.builder(Text.mm(confirmLabel))
                                .action(DialogAction.customClick(confirmed, once)).build(),
                        ActionButton.builder(Text.mm("<red>Cancel"))
                                .action(DialogAction.customClick(cancelled, once)).build())));
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            player.closeInventory();
            player.showDialog(dialog);
        });
    }

    /** A dialog can stay open while things change, so the rules are checked again on the answer. */
    private void later(Player player, Runnable action) {
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (!player.isOnline() || player.isDead()) {
                return;
            }
            if (plugin.combat().isTagged(player.getUniqueId()) || plugin.sus().isFrozen(player.getUniqueId())) {
                Messages.send(player, "<red>You cannot do that right now.");
                return;
            }
            action.run();
        });
    }
}
