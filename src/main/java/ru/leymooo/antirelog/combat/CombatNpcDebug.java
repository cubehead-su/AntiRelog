package ru.leymooo.antirelog.combat;

import org.bukkit.Bukkit;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.EventException;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerEvent;
import org.bukkit.plugin.EventExecutor;
import ru.leymooo.antirelog.Antirelog;
import ru.leymooo.antirelog.util.ProtocolLibUtils;

import java.lang.reflect.Method;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

public final class CombatNpcDebug implements Listener {

    private final Antirelog plugin;
    private final Set<Integer> bodyIds = ConcurrentHashMap.newKeySet();
    private volatile boolean enabled;
    private Runnable stopPacketListener;
    private volatile CombatDamageTrace damageTrace;

    public CombatNpcDebug(Antirelog plugin) {
        this.plugin = plugin;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean value) {
        if (enabled == value) {
            return;
        }
        enabled = value;
        if (!value) {
            stopDamageTrace();
            HandlerList.unregisterAll(this);
            if (stopPacketListener != null) {
                stopPacketListener.run();
                stopPacketListener = null;
            }
            plugin.getLogger().info("[CombatDebug] disabled");
            return;
        }

        Bukkit.getPluginManager().registerEvents(this, plugin);
        boolean preAttack = registerPreAttack();
        boolean unknownEntity = registerUnknownEntity();
        boolean supported = Bukkit.getBukkitVersion().startsWith("1.21.4-");
        if (supported) {
            try {
                damageTrace = new CombatDamageTrace(this);
                refreshDamageTrace();
            } catch (ReflectiveOperationException | RuntimeException failure) {
                plugin.getLogger().log(Level.WARNING, "[CombatDebug] Could not trace damage handlers", failure);
            }
        }
        if (plugin.isProtocolLibEnabled() && supported) {
            try {
                stopPacketListener = ProtocolLibUtils.watchCombatAttacks(plugin, this);
            } catch (RuntimeException | LinkageError failure) {
                plugin.getLogger().log(Level.WARNING, "[CombatDebug] Could not observe attack packets", failure);
            }
        }
        log("enabled server=" + Bukkit.getVersion() + " java=" + System.getProperty("java.version")
                + " activeBodyIds=" + bodyIds + " packets=" + (stopPacketListener != null)
                + " preAttack=" + preAttack + " unknownEntity=" + unknownEntity + " damageHandlers=" + (damageTrace != null));
    }

    void trackBody(Player body) {
        bodyIds.add(body.getEntityId());
    }

    void untrackBody(Player body) {
        bodyIds.remove(body.getEntityId());
    }

    public boolean isWatching(int entityId) {
        return enabled && bodyIds.contains(entityId);
    }

    public void log(String message) {
        if (enabled) {
            plugin.getLogger().info("[CombatDebug] " + message);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDamageStart(EntityDamageEvent event) {
        logDamage(event, EventPriority.LOWEST);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDamageEnd(EntityDamageEvent event) {
        logDamage(event, EventPriority.MONITOR);
    }

    private void logDamage(EntityDamageEvent event, EventPriority priority) {
        if (!(event.getEntity() instanceof Player) || !isWatching(event.getEntity().getEntityId())) {
            return;
        }
        Player body = (Player) event.getEntity();
        String attacker = event instanceof EntityDamageByEntityEvent
                ? ((EntityDamageByEntityEvent) event).getDamager().getName() : "none";
        log("damage stage=" + priority + " attacker=" + attacker + " cause=" + event.getCause()
                + " cancelled=" + event.isCancelled() + " originalDamage=" + event.getOriginalDamage(EntityDamageEvent.DamageModifier.BASE)
                + " damage=" + event.getDamage()
                + " finalDamage=" + event.getFinalDamage() + " " + describe(body));
    }

    String describe(Player body) {
        return "owner=" + body.getName() + " entityId=" + body.getEntityId()
                + " world=" + body.getWorld().getName() + " worldPvp=" + body.getWorld().getPVP()
                + " health=" + body.getHealth() + " invulnerable=" + body.isInvulnerable()
                + " valid=" + body.isValid() + " dead=" + body.isDead() + " noDamageTicks=" + body.getNoDamageTicks();
    }

    private boolean registerPreAttack() {
        try {
            Class<? extends PlayerEvent> type = Class.forName("io.papermc.paper.event.player.PrePlayerAttackEntityEvent")
                    .asSubclass(PlayerEvent.class);
            Method getAttacked = type.getMethod("getAttacked");
            Method willAttack = type.getMethod("willAttack");
            registerPreAttack(type, getAttacked, willAttack, EventPriority.LOWEST);
            registerPreAttack(type, getAttacked, willAttack, EventPriority.MONITOR);
            return true;
        } catch (ReflectiveOperationException | LinkageError unavailable) {
            return false;
        }
    }

    private void registerPreAttack(Class<? extends PlayerEvent> type, Method getAttacked, Method willAttack,
                                   EventPriority priority) {
        register(type, priority, event -> {
            Entity target = (Entity) getAttacked.invoke(event);
            if (target instanceof Player && isWatching(target.getEntityId())) {
                if (priority == EventPriority.LOWEST) {
                    refreshDamageTrace();
                }
                CombatNpcManager bodies = plugin.getCombatNpcManager();
                String nativeState = bodies == null ? "" : bodies.describeNativeDamageState((Player) target);
                log("pre-attack stage=" + priority + " attacker=" + event.getPlayer().getName()
                        + " willAttack=" + willAttack.invoke(event) + " cancelled=" + ((Cancellable) event).isCancelled()
                        + " " + describe((Player) target) + nativeState);
            }
        });
    }

    private void refreshDamageTrace() {
        CombatDamageTrace trace = damageTrace;
        if (trace != null) {
            try {
                trace.refresh();
            } catch (IllegalAccessException | RuntimeException failure) {
                plugin.getLogger().log(Level.WARNING, "[CombatDebug] Could not trace damage handlers", failure);
                stopDamageTrace();
            }
        }
    }

    private void stopDamageTrace() {
        CombatDamageTrace trace = damageTrace;
        damageTrace = null;
        if (trace != null) {
            try {
                trace.close();
            } catch (IllegalAccessException | RuntimeException failure) {
                plugin.getLogger().log(Level.WARNING, "[CombatDebug] Could not restore damage handler cache", failure);
            }
        }
    }

    private boolean registerUnknownEntity() {
        try {
            Class<? extends PlayerEvent> type = Class.forName("com.destroystokyo.paper.event.player.PlayerUseUnknownEntityEvent")
                    .asSubclass(PlayerEvent.class);
            Method getEntityId = type.getMethod("getEntityId");
            Method isAttack = type.getMethod("isAttack");
            register(type, EventPriority.MONITOR, event -> {
                int entityId = (Integer) getEntityId.invoke(event);
                if (isWatching(entityId) && (Boolean) isAttack.invoke(event)) {
                    log("unknown-target attacker=" + event.getPlayer().getName() + " entityId=" + entityId
                            + " world=" + event.getPlayer().getWorld().getName());
                }
            });
            return true;
        } catch (ReflectiveOperationException | LinkageError unavailable) {
            return false;
        }
    }

    private void register(Class<? extends PlayerEvent> type, EventPriority priority, PlayerEventTrace trace) {
        EventExecutor executor = (listener, event) -> {
            if (enabled && type.isInstance(event)) {
                try {
                    trace.log((PlayerEvent) event);
                } catch (ReflectiveOperationException failure) {
                    throw new EventException(failure);
                }
            }
        };
        Bukkit.getPluginManager().registerEvent(type, this, priority, executor, plugin, false);
    }

    @FunctionalInterface
    private interface PlayerEventTrace {
        void log(PlayerEvent event) throws ReflectiveOperationException;
    }
}
