package dev.smpcore.moderation;

import dev.smpcore.SMPCorePlugin;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.function.Supplier;
import java.util.logging.Level;

/**
 * Feeds GrimAC, Vulcan and Matrix detections into the suspicion log. All three are reached through
 * reflection so none is needed to build or run the plugin.
 */
final class AntiCheatHooks implements Listener {

    private final SMPCorePlugin plugin;
    private final int weight;

    AntiCheatHooks(SMPCorePlugin plugin) {
        this.plugin = plugin;
        this.weight = Math.max(1, plugin.configs().main().getInt("anticheat.external-flag-weight", 3));
    }

    void register() {
        hook("GrimAC", this::hookGrim);
        hook("Vulcan", plugin -> hookEvent(plugin, "me.frep.vulcan.api.event.VulcanFlagEvent", this::vulcan));
        hook("Matrix", plugin -> hookEvent(plugin, "me.rerere.matrix.api.events.PlayerViolationEvent", this::matrix));
    }

    private interface Hook {
        void attach(Plugin antiCheat) throws ReflectiveOperationException;
    }

    private void hook(String name, Hook hook) {
        Plugin antiCheat = plugin.getServer().getPluginManager().getPlugin(name);
        if (antiCheat == null || !antiCheat.isEnabled()) {
            return;
        }
        try {
            hook.attach(antiCheat);
            plugin.getLogger().info("Listening for " + name + " flags.");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
            plugin.getLogger().log(Level.WARNING, "Could not hook " + name + "; its flags will not reach /sus.",
                    exception);
        }
    }

    private interface Reader {
        void read(Event event) throws ReflectiveOperationException;
    }

    @SuppressWarnings("unchecked")
    private void hookEvent(Plugin antiCheat, String className, Reader reader) throws ReflectiveOperationException {
        Class<? extends Event> type = (Class<? extends Event>)
                Class.forName(className, true, antiCheat.getClass().getClassLoader()).asSubclass(Event.class);
        // Fails early if the class is not a registrable event.
        HandlerList.class.cast(type.getMethod("getHandlerList").invoke(null));
        plugin.getServer().getPluginManager().registerEvent(type, this, EventPriority.MONITOR, (listener, event) -> {
            if (type.isInstance(event)) {
                try {
                    reader.read(event);
                } catch (ReflectiveOperationException exception) {
                    plugin.getLogger().log(Level.FINE, "Unreadable anti-cheat event", exception);
                }
            }
        }, plugin, true);
    }

    private static Object call(Object target, String method) throws ReflectiveOperationException {
        return target.getClass().getMethod(method).invoke(target);
    }

    private void vulcan(Event event) throws ReflectiveOperationException {
        Object check = call(event, "getCheck");
        report((Player) call(event, "getPlayer"), "Vulcan", call(check, "getName") + " " + call(check, "getType"),
                "vl " + call(check, "getVl"), event.isAsynchronous());
    }

    private void matrix(Event event) throws ReflectiveOperationException {
        report((Player) call(event, "getPlayer"), "Matrix", String.valueOf(call(event, "getHackType")),
                String.valueOf(call(event, "getMessage")), event.isAsynchronous());
    }

    private void hookGrim(Plugin grim) throws ReflectiveOperationException {
        ClassLoader loader = grim.getClass().getClassLoader();
        Class<?> provider = Class.forName("ac.grim.grimac.api.GrimAPIProvider", true, loader);
        Class<?> apiType = Class.forName("ac.grim.grimac.api.GrimAbstractAPI", true, loader);
        Class<?> busType = Class.forName("ac.grim.grimac.api.event.EventBus", true, loader);
        Class<?> flagType = Class.forName("ac.grim.grimac.api.event.events.FlagEvent", true, loader);
        Class<?> handlerType =
                Class.forName("ac.grim.grimac.api.event.events.FlagEvent$SupplierHandler", true, loader);
        Class<?> channelType = Class.forName("ac.grim.grimac.api.event.events.FlagEvent$Channel", true, loader);
        Method userName = Class.forName("ac.grim.grimac.api.GrimUser", true, loader).getMethod("getName");
        Method checkName = Class.forName("ac.grim.grimac.api.AbstractCheck", true, loader).getMethod("getCheckName");

        Object handler = Proxy.newProxyInstance(loader, new Class<?>[]{handlerType}, (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return switch (method.getName()) {
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    default -> "SMPCore Grim flag handler";
                };
            }
            String player = (String) userName.invoke(args[0]);
            String check = (String) checkName.invoke(args[1]);
            Object verbose = ((Supplier<?>) args[2]).get();
            // Grim fires off the main thread.
            if (plugin.isEnabled()) {
                Bukkit.getScheduler().runTask(plugin, () -> {
                    Player online = Bukkit.getPlayerExact(player);
                    if (online != null) {
                        plugin.sus().flag(online, "Grim", check, String.valueOf(verbose), weight);
                    }
                });
            }
            // Leave the flag's cancelled state as it was.
            return args[3];
        });

        Object api = provider.getMethod("get").invoke(null);
        Object bus = apiType.getMethod("getEventBus").invoke(api);
        Object channel = busType.getMethod("get", Class.class).invoke(bus, flagType);
        channelType.getMethod("onFlagSupplier", Object.class, handlerType).invoke(channel, plugin, handler);
    }

    private void report(Player player, String source, String check, String details, boolean async) {
        if (!async) {
            plugin.sus().flag(player, source, check, details, weight);
        } else if (plugin.isEnabled()) {
            Bukkit.getScheduler().runTask(plugin, () -> plugin.sus().flag(player, source, check, details, weight));
        }
    }
}
