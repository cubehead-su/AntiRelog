package ru.leymooo.antirelog.combat;

import org.bukkit.event.Event;
import org.bukkit.event.EventException;
import org.bukkit.event.HandlerList;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.plugin.RegisteredListener;

import java.lang.reflect.Field;

final class CombatDamageTrace {

    private final CombatNpcDebug debug;
    private final HandlerList handlers = EntityDamageEvent.getHandlerList();
    private final Field bakedHandlers;
    private RegisteredListener[] original;
    private RegisteredListener[] traced;
    private boolean closed;

    CombatDamageTrace(CombatNpcDebug debug) throws ReflectiveOperationException {
        this.debug = debug;
        bakedHandlers = HandlerList.class.getDeclaredField("handlers");
        if (bakedHandlers.getType() != RegisteredListener[].class) {
            throw new NoSuchFieldException("Unexpected damage handler cache type");
        }
        bakedHandlers.setAccessible(true);
    }

    void refresh() throws IllegalAccessException {
        synchronized (handlers) {
            if (closed) {
                return;
            }
            RegisteredListener[] current = handlers.getRegisteredListeners();
            if (current == traced) {
                return;
            }

            // Bukkit rebuilds this cache after listener changes. Preserve its order and registrations.
            RegisteredListener[] next = current.clone();
            for (int index = 0; index < current.length; index++) {
                RegisteredListener handler = current[index];
                next[index] = new RegisteredListener(handler.getListener(), (listener, event) -> call(handler, event),
                        handler.getPriority(), handler.getPlugin(), handler.isIgnoringCancelled());
            }
            bakedHandlers.set(handlers, next);
            original = current;
            traced = next;
        }
    }

    void close() throws IllegalAccessException {
        synchronized (handlers) {
            closed = true;
            if (traced != null && bakedHandlers.get(handlers) == traced) {
                bakedHandlers.set(handlers, original);
            }
        }
    }

    private void call(RegisteredListener handler, Event event) throws EventException {
        EntityDamageEvent damage = (EntityDamageEvent) event;
        int entityId = damage.getEntity().getEntityId();
        if (!debug.isWatching(entityId)) {
            handler.callEvent(event);
            return;
        }

        boolean cancelled = damage.isCancelled();
        double amount = damage.getDamage();
        double finalDamage = damage.getFinalDamage();
        try {
            handler.callEvent(event);
        } finally {
            if (cancelled != damage.isCancelled() || Double.compare(amount, damage.getDamage()) != 0
                    || Double.compare(finalDamage, damage.getFinalDamage()) != 0) {
                debug.log("damage-handler plugin=" + handler.getPlugin().getName()
                        + " listener=" + handler.getListener().getClass().getName()
                        + " priority=" + handler.getPriority() + " entityId=" + entityId
                        + " cause=" + damage.getCause() + " cancelled=" + cancelled + "->" + damage.isCancelled()
                        + " damage=" + amount + "->" + damage.getDamage()
                        + " finalDamage=" + finalDamage + "->" + damage.getFinalDamage());
            }
        }
    }
}
