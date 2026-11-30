package ru.leymooo.antirelog.combat;

import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ExperienceOrb;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.Firework;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.EntityResurrectEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerKickEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.player.PlayerPickupArrowEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.metadata.FixedMetadataValue;
import org.bukkit.scheduler.BukkitTask;
import ru.leymooo.antirelog.Antirelog;
import ru.leymooo.antirelog.manager.CooldownManager.CooldownType;
import ru.leymooo.antirelog.util.Utils;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;

public final class CombatNpcManager implements Listener {

    private static final String BODY_KEY = "antirelog-combat-body";
    private final Antirelog plugin;
    private final CombatNpcDebug debug;
    private final PaperCombatBody adapter;
    private final CombatSessionStore store;
    private final TabCombatNametags tabNametags;
    private final Map<UUID, CombatNpcSession> sessions = new LinkedHashMap<>();
    private final Map<UUID, CombatNpcSession> bodies = new HashMap<>();
    private final Map<UUID, PlayerKickEvent> kicks = new HashMap<>();
    private final Map<Chunk, Integer> tickets = new HashMap<>();
    private final Set<UUID> restoring = new HashSet<>();
    private BukkitTask task;
    private boolean failed;
    private int ticks;

    public CombatNpcManager(Antirelog plugin) throws Exception {
        this.plugin = plugin;
        debug = plugin.getCombatNpcDebug();
        adapter = new PaperCombatBody();
        store = new CombatSessionStore(plugin.getDataFolder());
        sessions.putAll(store.load());
        for (CombatNpcSession session : sessions.values()) {
            if (session.state == CombatNpcSession.State.ALIVE) {
                session.state = CombatNpcSession.State.DESPAWNED;
            }
        }
        store.save(sessions.values());
        tabNametags = TabCombatNametags.create(plugin);
        startTask();
    }

    private void startTask() {
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 1, 1);
    }

    public static boolean isCombatBody(Entity entity) {
        return entity != null && entity.hasMetadata(BODY_KEY);
    }

    public boolean isActiveBody(Player player) {
        CombatNpcSession session = bodies.get(player.getUniqueId());
        return session != null && session.state == CombatNpcSession.State.ALIVE;
    }

    public boolean isRestoring(Player player) {
        return restoring.contains(player.getUniqueId());
    }

    public int getRemaining(Player player) {
        CombatNpcSession session = bodies.get(player.getUniqueId());
        return session == null ? 0 : session.secondsRemaining();
    }

    public void updateRemaining(Player player, int seconds) {
        CombatNpcSession session = bodies.get(player.getUniqueId());
        if (session != null && session.state == CombatNpcSession.State.ALIVE) {
            session.expiresAt = System.currentTimeMillis() + Math.max(0, seconds) * 1000L;
        }
    }

    public boolean isEnabled() {
        return !failed && plugin.getSettings().isCombatNpcEnabled();
    }

    public void rememberKick(PlayerKickEvent event) {
        kicks.put(event.getPlayer().getUniqueId(), event);
        Bukkit.getScheduler().runTask(plugin, () -> kicks.remove(event.getPlayer().getUniqueId(), event));
    }

    public boolean isPunishedKick(Player player) {
        PlayerKickEvent event = kicks.get(player.getUniqueId());
        return event != null && !event.isCancelled();
    }

    public boolean shouldCreate(Player player) {
        if (!isEnabled() || isCombatBody(player) || isRestoring(player) || player.isDead()
                || !plugin.getPvpManager().isInPvP(player)) {
            return false;
        }
        return isPunishedKick(player) ? plugin.getSettings().isKillOnKick() : plugin.getSettings().isKillOnLeave();
    }

    public boolean leave(Player owner) {
        if (!shouldCreate(owner)) {
            return false;
        }
        CombatNpcSession previous = sessions.get(owner.getUniqueId());
        if (previous != null && previous.state != CombatNpcSession.State.CONSUMED) {
            if (debug.isEnabled()) {
                debug.log("spawn skipped owner=" + owner.getName() + " existingSession=" + previous.state);
            }
            plugin.getPvpManager().stopPvPSilent(owner);
            return true;
        }
        CombatNpcSession session;
        try {
            int fixedTime = plugin.getSettings().getCombatNpcLifetime();
            int seconds = fixedTime > 0 ? fixedTime : plugin.getPvpManager().getTimeRemainingInPvP(owner);
            session = new CombatNpcSession(owner.getUniqueId(), owner.getName(),
                    CombatPlayerSnapshot.capture(owner, adapter), Math.max(1, seconds));
            session.cooldowns.putAll(plugin.getCooldownManager().copyCooldowns(owner));
            session.totemAvailableAt = System.currentTimeMillis() + plugin.getCooldownManager().getRemaining(
                    owner, CooldownType.TOTEM, Math.max(0, plugin.getSettings().getTotemCooldown()) * 1000L);
            sessions.put(session.ownerId, session);
            store.save(sessions.values());
        } catch (Exception failure) {
            if (previous == null) {
                sessions.remove(owner.getUniqueId());
            } else {
                sessions.put(owner.getUniqueId(), previous);
            }
            fail("Cannot prepare combat body for " + owner.getName(), failure);
            return false;
        }
        try {
            CombatPlayerSnapshot.clear(owner);
            owner.saveData();
            session.body = adapter.create(owner, source -> completeDeath(session, source));
            Player body = session.body.getPlayer();
            body.setMetadata(BODY_KEY, new FixedMetadataValue(plugin, session.ownerId.toString()));
            body.setGameMode(org.bukkit.GameMode.SURVIVAL);
            session.snapshot.apply(body, adapter);
            body.setSprinting(false);
            body.setSneaking(false);
            body.setGliding(false);
            body.setCanPickupItems(false);
            body.setInvulnerable(false);
            bodies.put(body.getUniqueId(), session);
            debug.trackBody(body);
            moveTicket(session);
            adapter.spawn(session.body);
            if (tabNametags == null || !tabNametags.capture(session)) {
                createLabel(session);
            }
            plugin.getPvpManager().replaceWithCombatBody(owner, body);
            if (debug.isEnabled()) {
                debug.log("spawn " + debug.describe(body) + describeNativeDamageState(body)
                        + " remaining=" + session.secondsRemaining());
            }
        } catch (Exception failure) {
            session.state = CombatNpcSession.State.DESPAWNED;
            removeBody(session, false);
            plugin.getPvpManager().stopPvPSilent(owner);
            try {
                store.save(sessions.values());
            } catch (Exception saveFailure) {
                failure.addSuppressed(saveFailure);
            }
            fail("Cannot spawn combat body for " + owner.getName() + "; snapshot retained for rejoin", failure);
        } finally {
            plugin.getCooldownManager().remove(owner);
        }
        return true;
    }

    private void createLabel(CombatNpcSession session) {
        if (labelText(session).isEmpty()) {
            return;
        }
        Location location = session.body.getPlayer().getLocation().add(0, 2.2, 0);
        session.label = location.getWorld().spawn(location, TextDisplay.class, label -> {
            label.setPersistent(false);
            label.setBillboard(org.bukkit.entity.Display.Billboard.CENTER);
            label.setShadowed(true);
            label.addScoreboardTag(BODY_KEY);
            label.setText(labelText(session));
        });
    }

    private String labelText(CombatNpcSession session) {
        return Utils.color(plugin.getSettings().getMessages().getCombatNpcLabel())
                .replace("%player%", session.ownerName).replace("%time%", Integer.toString(session.secondsRemaining()));
    }

    private void tick() {
        ticks++;
        boolean checkpoint = ticks % 20 == 0;
        boolean changed = false;
        for (CombatNpcSession session : new ArrayList<>(sessions.values())) {
            if (session.state != CombatNpcSession.State.ALIVE || session.body == null) {
                continue;
            }
            if (failed) {
                if (debug.isEnabled() && !session.body.getPlayer().isInvulnerable()) {
                    debug.log("protected after session error " + debug.describe(session.body.getPlayer()));
                }
                session.body.getPlayer().setInvulnerable(true);
                continue;
            }
            try {
                if (!session.body.getPlayer().isValid()) {
                    throw new IllegalStateException("Combat body disappeared before its session completed");
                }
                adapter.tick(session.body);
                if (session.state != CombatNpcSession.State.ALIVE || session.body == null) {
                    continue;
                }
                moveTicket(session);
                if (session.label != null) {
                    session.label.teleport(session.body.getPlayer().getLocation().add(0, 2.2, 0));
                    if (checkpoint) {
                        session.label.setText(labelText(session));
                    }
                }
                if (checkpoint || session.secondsRemaining() == 0) {
                    session.snapshot = CombatPlayerSnapshot.capture(session.body.getPlayer(), adapter);
                    changed = true;
                }
                if (session.secondsRemaining() == 0) {
                    session.state = CombatNpcSession.State.DESPAWNED;
                    store.save(sessions.values());
                    removeBody(session, true);
                }
            } catch (Exception failure) {
                fail("Combat body tick failed for " + session.ownerName, failure);
            }
        }
        if (changed && !failed) {
            try {
                store.save(sessions.values());
            } catch (Exception failure) {
                fail("Cannot checkpoint combat sessions", failure);
            }
        }
        if (tabNametags != null && ticks % 2 == 0) {
            tabNametags.refresh();
        }
    }

    private void moveTicket(CombatNpcSession session) {
        Chunk next = session.body.getPlayer().getLocation().getChunk();
        if (next.equals(session.chunk)) {
            return;
        }
        int users = tickets.getOrDefault(next, 0);
        if (users == 0) {
            next.addPluginChunkTicket(plugin);
        }
        tickets.put(next, users + 1);
        releaseTicket(session);
        session.chunk = next;
    }

    private void releaseTicket(CombatNpcSession session) {
        if (session.chunk == null) {
            return;
        }
        int users = tickets.getOrDefault(session.chunk, 1) - 1;
        if (users <= 0) {
            tickets.remove(session.chunk);
            session.chunk.removePluginChunkTicket(plugin);
        } else {
            tickets.put(session.chunk, users);
        }
        session.chunk = null;
    }

    private void removeBody(CombatNpcSession session, boolean stopOpponents) {
        if (tabNametags != null) {
            tabNametags.remove(session);
        }
        if (session.label != null) {
            session.label.remove();
            session.label = null;
        }
        if (session.body != null) {
            Player body = session.body.getPlayer();
            if (debug.isEnabled()) {
                debug.log("remove owner=" + session.ownerName + " entityId=" + body.getEntityId()
                        + " state=" + session.state + " remaining=" + session.secondsRemaining());
            }
            debug.untrackBody(body);
            body.setInvulnerable(true);
            CombatPlayerSnapshot.clear(body);
            bodies.remove(body.getUniqueId());
            plugin.getPvpManager().removeCombatBody(body, stopOpponents);
            try {
                adapter.remove(session.body);
            } catch (Exception failure) {
                plugin.getLogger().log(Level.SEVERE, "Cannot remove combat body for " + session.ownerName, failure);
            }
            plugin.getCooldownManager().remove(body);
            session.body = null;
        }
        releaseTicket(session);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        CombatNpcSession session = bodies.get(event.getEntity().getUniqueId());
        if (session == null || session.state != CombatNpcSession.State.ALIVE || failed || event.getFinalDamage() <= 0) {
            return;
        }
        session.expiresAt = System.currentTimeMillis() + Math.max(1, plugin.getSettings().getPvpTime()) * 1000L;
        if (event instanceof EntityDamageByEntityEvent) {
            Player attacker = findAttacker(((EntityDamageByEntityEvent) event).getDamager());
            if (attacker != null && attacker.isOnline() && !attacker.isDead() && !isCombatBody(attacker)
                    && attacker.getGameMode() != org.bukkit.GameMode.SPECTATOR) {
                plugin.getPvpManager().tryStartPvP(attacker, session.body.getPlayer());
            }
        }
    }

    private Player findAttacker(Entity entity) {
        if (entity instanceof Player) {
            return (Player) entity;
        }
        if (entity instanceof Projectile && ((Projectile) entity).getShooter() instanceof Player) {
            return (Player) ((Projectile) entity).getShooter();
        }
        if (entity instanceof TNTPrimed) {
            return findAttacker(((TNTPrimed) entity).getSource());
        }
        if (entity instanceof AreaEffectCloud && ((AreaEffectCloud) entity).getSource() instanceof Player) {
            return (Player) ((AreaEffectCloud) entity).getSource();
        }
        if (entity instanceof Firework) {
            for (org.bukkit.metadata.MetadataValue value : entity.getMetadata("ar-f-shooter")) {
                if (value.getOwningPlugin() == plugin && value.value() instanceof UUID) {
                    return Bukkit.getPlayer((UUID) value.value());
                }
            }
        }
        return null;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onResurrect(EntityResurrectEvent event) {
        CombatNpcSession session = bodies.get(event.getEntity().getUniqueId());
        if (session == null) {
            return;
        }
        int cooldown = plugin.getSettings().getTotemCooldown();
        if (failed || cooldown < 0 || cooldown > 0 && session.totemAvailableAt > System.currentTimeMillis()) {
            event.setCancelled(true);
            return;
        }
        if (cooldown > 0) {
            long now = System.currentTimeMillis();
            session.cooldowns.put(CooldownType.TOTEM, now);
            session.totemAvailableAt = now + cooldown * 1000L;
        }
    }

    private void completeDeath(CombatNpcSession session, Object source) {
        if (session.state != CombatNpcSession.State.ALIVE || session.body == null) {
            return;
        }
        Player body = session.body.getPlayer();
        if (debug.isEnabled()) {
            debug.log("death " + debug.describe(body));
        }
        try {
            session.snapshot = CombatPlayerSnapshot.capture(body, adapter);
            session.state = CombatNpcSession.State.KILLED;
            // Сначала фиксируем смерть: при аварии выдача лута повторяться не должна.
            store.save(sessions.values());
            Location location = body.getLocation();
            for (ItemStack item : session.snapshot.getInventory()) {
                if (item != null && !item.getType().isAir()) {
                    location.getWorld().dropItemNaturally(location, item.clone());
                }
            }
            int xp = session.snapshot.getExperienceToDrop();
            if (xp > 0) {
                location.getWorld().spawn(location, ExperienceOrb.class, orb -> orb.setExperience(xp));
            }
            adapter.finishDeath(session.body, source);
            String message = Utils.color(plugin.getSettings().getMessages().getCombatNpcDeath())
                    .replace("%player%", session.ownerName);
            if (!message.isEmpty()) {
                Bukkit.broadcastMessage(message);
            }
        } catch (Exception failure) {
            session.state = CombatNpcSession.State.KILLED;
            fail("Cannot complete combat body death for " + session.ownerName, failure);
        }
        Bukkit.getScheduler().runTask(plugin, () -> removeBody(session, true));
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onPrepareJoin(PlayerJoinEvent event) {
        if (tabNametags != null) {
            tabNametags.prepareReturn(event.getPlayer().getUniqueId());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        Player owner = event.getPlayer();
        CombatNpcSession session = sessions.get(owner.getUniqueId());
        if (session != null && session.state != CombatNpcSession.State.CONSUMED) {
            // Штатное подключение должно завершиться до возрождения и отправки bossbar.
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (Bukkit.getPlayer(session.ownerId) == owner && sessions.get(session.ownerId) == session) {
                    restore(owner, session);
                }
            });
        }
        if (owner.isOnline()) {
            for (CombatNpcSession active : sessions.values()) {
                if (active.state == CombatNpcSession.State.ALIVE && active.body != null) {
                    try {
                        adapter.showProfile(active.body, owner);
                    } catch (Exception failure) {
                        fail("Cannot show combat body to " + owner.getName(), failure);
                    }
                }
            }
        }
    }

    private void restore(Player owner, CombatNpcSession session) {
        if (failed) {
            owner.kickPlayer(Utils.color(plugin.getSettings().getMessages().getCombatNpcRestoreFailed()));
            return;
        }
        restoring.add(owner.getUniqueId());
        CombatNpcSession.State previous = session.state;
        if (debug.isEnabled()) {
            debug.log("return owner=" + session.ownerName + " state=" + previous + " remaining=" + session.secondsRemaining());
        }
        boolean committed = false;
        try {
            if (session.state == CombatNpcSession.State.ALIVE && session.body != null) {
                session.snapshot = CombatPlayerSnapshot.capture(session.body.getPlayer(), adapter);
            }
            store.save(sessions.values());
            Set<Player> opponents = session.body == null ? new HashSet<>()
                    : plugin.getPvpManager().getOpponents(session.body.getPlayer());
            if (previous == CombatNpcSession.State.KILLED) {
                CombatPlayerSnapshot.clear(owner);
                adapter.respawn(owner);
            } else {
                Location location = session.snapshot.getLocation();
                if (!owner.teleport(location, PlayerTeleportEvent.TeleportCause.PLUGIN)) {
                    throw new IllegalStateException("Combat session restoration teleport was cancelled");
                }
                session.snapshot.apply(owner, adapter);
                plugin.getCooldownManager().restoreCooldowns(owner, session.cooldowns);
            }
            owner.saveData();
            session.state = CombatNpcSession.State.CONSUMED;
            store.save(sessions.values());
            committed = true;
            removeBody(session, false);
            if (previous == CombatNpcSession.State.KILLED) {
                String message = Utils.color(plugin.getSettings().getMessages().getCombatNpcKilledOnJoin());
                if (!message.isEmpty()) {
                    owner.sendMessage(message);
                }
            } else if (previous == CombatNpcSession.State.ALIVE && !owner.isDead()) {
                plugin.getPvpManager().resumeFromCombatBody(owner, session.secondsRemaining(), opponents);
            }
        } catch (Exception failure) {
            if (!committed) {
                session.state = previous;
            }
            fail("Cannot restore combat session for " + owner.getName(), failure);
            owner.kickPlayer(Utils.color(plugin.getSettings().getMessages().getCombatNpcRestoreFailed()));
        } finally {
            restoring.remove(owner.getUniqueId());
            if (committed) {
                sessions.remove(owner.getUniqueId(), session);
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPickup(EntityPickupItemEvent event) {
        if (isCombatBody(event.getEntity())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onArrowPickup(PlayerPickupArrowEvent event) {
        if (isCombatBody(event.getPlayer())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onBodyTeleport(PlayerTeleportEvent event) {
        if (isCombatBody(event.getPlayer())) {
            event.setCancelled(true);
        }
    }

    public boolean shutdown() {
        boolean success = true;
        if (task != null) {
            task.cancel();
            task = null;
        }
        for (CombatNpcSession session : sessions.values()) {
            if (session.state == CombatNpcSession.State.ALIVE && session.body != null) {
                try {
                    session.snapshot = CombatPlayerSnapshot.capture(session.body.getPlayer(), adapter);
                    session.state = CombatNpcSession.State.DESPAWNED;
                } catch (Exception failure) {
                    success = false;
                    fail("Cannot snapshot combat body for shutdown", failure);
                }
            }
        }
        try {
            store.save(sessions.values());
        } catch (Exception failure) {
            success = false;
            fail("Cannot save combat sessions on shutdown", failure);
        }
        for (CombatNpcSession session : sessions.values()) {
            removeBody(session, false);
        }
        kicks.clear();
        return success;
    }

    public void reload() {
        if (shutdown()) {
            failed = false;
        }
        startTask();
    }

    public void close() {
        shutdown();
        if (tabNametags != null) {
            tabNametags.close();
        }
    }

    private void fail(String message, Exception failure) {
        failed = true;
        plugin.getLogger().log(Level.SEVERE, message, failure);
    }

    String describeNativeDamageState(Player body) {
        return adapter.describeNativeDamageState(body);
    }
}
