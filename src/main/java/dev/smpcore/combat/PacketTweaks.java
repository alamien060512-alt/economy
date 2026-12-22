package dev.smpcore.combat;

import com.destroystokyo.paper.event.entity.EntityRemoveFromWorldEvent;
import com.destroystokyo.paper.event.entity.EntityAddToWorldEvent;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.particle.Particle;
import com.github.retrooper.packetevents.protocol.particle.type.ParticleType;
import com.github.retrooper.packetevents.protocol.particle.type.ParticleTypes;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientAttack;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientInteractEntity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerExplosion;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerParticle;
import dev.smpcore.SMPCorePlugin;
import dev.smpcore.setting.Setting;
import org.bukkit.entity.EnderCrystal;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The two per-player settings that only packets can provide: fast crystal (remove the crystal on the
 * attacker's screen without waiting for the server) and minimal explosion particles.
 * Only loaded when PacketEvents is installed.
 */
public final class PacketTweaks extends PacketListenerAbstract implements Listener {

    private final SMPCorePlugin plugin;
    private final Map<Integer, EnderCrystal> crystals = new ConcurrentHashMap<>();

    public PacketTweaks(SMPCorePlugin plugin) {
        super(PacketListenerPriority.NORMAL);
        this.plugin = plugin;
    }

    public void register() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        for (org.bukkit.World world : plugin.getServer().getWorlds()) {
            world.getEntitiesByClass(EnderCrystal.class)
                    .forEach(crystal -> crystals.put(crystal.getEntityId(), crystal));
        }
        PacketEvents.getAPI().getEventManager().registerListener(this);
    }

    public void unregister() {
        PacketEvents.getAPI().getEventManager().unregisterListener(this);
        crystals.clear();
    }

    @EventHandler
    public void onAdd(EntityAddToWorldEvent event) {
        if (event.getEntity() instanceof EnderCrystal crystal) {
            crystals.put(crystal.getEntityId(), crystal);
        }
    }

    @EventHandler
    public void onRemove(EntityRemoveFromWorldEvent event) {
        crystals.remove(event.getEntity().getEntityId());
    }

    @Override
    public void onPacketReceive(PacketReceiveEvent event) {
        int entityId;
        if (event.getPacketType() == PacketType.Play.Client.ATTACK) {
            entityId = new WrapperPlayClientAttack(event).getEntityId();
        } else if (event.getPacketType() == PacketType.Play.Client.INTERACT_ENTITY) {
            WrapperPlayClientInteractEntity packet = new WrapperPlayClientInteractEntity(event);
            if (packet.getAction() != WrapperPlayClientInteractEntity.InteractAction.ATTACK) {
                return;
            }
            entityId = packet.getEntityId();
        } else {
            return;
        }
        EnderCrystal crystal = crystals.get(entityId);
        UUID id = event.getUser() == null ? null : event.getUser().getUUID();
        if (crystal == null || id == null || !plugin.settings().enabled(id, Setting.FAST_CRYSTAL)) {
            return;
        }
        event.getUser().sendPacket(new WrapperPlayServerDestroyEntities(entityId));
        // If the server rejected the hit, show the crystal again.
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> resync(id, crystal), 4L);
    }

    private void resync(UUID id, Entity crystal) {
        Player player = plugin.getServer().getPlayer(id);
        if (player != null && crystal.isValid() && player.getWorld().equals(crystal.getWorld())) {
            player.hideEntity(plugin, crystal);
            player.showEntity(plugin, crystal);
        }
    }

    @Override
    public void onPacketSend(PacketSendEvent event) {
        boolean particle = event.getPacketType() == PacketType.Play.Server.PARTICLE;
        if (!particle && event.getPacketType() != PacketType.Play.Server.EXPLOSION) {
            return;
        }
        UUID id = event.getUser() == null ? null : event.getUser().getUUID();
        if (id == null || !plugin.settings().enabled(id, Setting.MINIMAL_PARTICLES)) {
            return;
        }
        if (particle) {
            ParticleType<?> type = new WrapperPlayServerParticle(event).getParticle().getType();
            if (type == ParticleTypes.EXPLOSION || type == ParticleTypes.EXPLOSION_EMITTER
                    || type == ParticleTypes.SMOKE) {
                event.setCancelled(true);
            }
        } else {
            WrapperPlayServerExplosion explosion = new WrapperPlayServerExplosion(event);
            explosion.setParticle(new Particle<>(ParticleTypes.POOF));
            event.markForReEncode(true);
        }
    }
}
