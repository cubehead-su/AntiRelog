package ru.leymooo.antirelog.combat;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import ru.leymooo.antirelog.Antirelog;
import ru.leymooo.antirelog.util.Utils;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.logging.Level;

final class TabCombatNametags {

    private static final String OFFLINE = "%antirelog_offline%";
    private static final String HEALTH = "%antirelog_health%";
    private static final String OFFLINE_TOKEN = "{antirelog:offline}";
    private static final String HEALTH_TOKEN = "{antirelog:health}";
    private static final String OBJECTIVE = "TAB-BelowName";
    private final Antirelog plugin;
    private final ClassLoader loader;
    private final Class<?> apiClass;
    private final Class<?> apiPlayer;
    private final Class<?> sharedPlayer;
    private final Class<?> component;
    private final Class<?> nameVisibility;
    private final Class<?> collisionRule;
    private final Method getPlayer;
    private final Method getScoreboard;
    private final Method getId;
    private final Method isLoaded;
    private final Method makeComponent;
    private final Method registerTeam;
    private final Method updateTeam;
    private final Method unregisterTeam;
    private final Method setScore;
    private final Method removeScore;
    private final Method teamPlayers;
    private final Method getRaw;
    private final Method updateProperty;
    private final Method formatProperty;
    private final Constructor<?> propertyConstructor;
    private final MethodHandle teamData;
    private final MethodHandle belowData;
    private final Field teams;
    private final Field objectives;
    private final Map<UUID, Tag> tags = new HashMap<>();
    private final Map<UUID, Object> knownPlayers = new HashMap<>();
    private final Map<UUID, String> health = new ConcurrentHashMap<>();
    private final Map<UUID, String> offline = new ConcurrentHashMap<>();
    private Object placeholderManager;
    private Object api;
    private volatile boolean closed;
    private boolean warned;
    private int refreshes;

    static TabCombatNametags create(Antirelog plugin) {
        Plugin tab = Bukkit.getPluginManager().getPlugin("TAB");
        if (tab == null || !tab.isEnabled()) {
            return null;
        }
        if (!"5.5.0".equals(tab.getDescription().getVersion())) {
            plugin.getLogger().warning("Combat nametag integration requires TAB 5.5.0; using standalone labels");
            return null;
        }
        try {
            return new TabCombatNametags(plugin, tab.getClass().getClassLoader());
        } catch (ReflectiveOperationException | RuntimeException failure) {
            plugin.getLogger().log(Level.WARNING, "Cannot initialize TAB combat nametags; using standalone labels", failure);
            return null;
        }
    }

    private TabCombatNametags(Antirelog plugin, ClassLoader loader) throws ReflectiveOperationException {
        this.plugin = plugin;
        this.loader = loader;
        apiClass = type("me.neznamy.tab.api.TabAPI");
        apiPlayer = type("me.neznamy.tab.api.TabPlayer");
        sharedPlayer = type("me.neznamy.tab.shared.platform.TabPlayer");
        component = type("me.neznamy.tab.shared.chat.component.TabComponent");
        nameVisibility = type("me.neznamy.tab.shared.platform.Scoreboard$NameVisibility");
        collisionRule = type("me.neznamy.tab.shared.platform.Scoreboard$CollisionRule");
        Class<?> color = type("me.neznamy.tab.shared.chat.EnumChatFormat");
        Class<?> scoreboard = type("me.neznamy.tab.shared.platform.Scoreboard");
        Class<?> safeScoreboard = type("me.neznamy.tab.shared.platform.decorators.SafeScoreboard");
        Class<?> property = type("me.neznamy.tab.shared.Property");
        getPlayer = apiClass.getMethod("getPlayer", UUID.class);
        getScoreboard = sharedPlayer.getMethod("getScoreboard");
        getId = apiPlayer.getMethod("getUniqueId");
        isLoaded = apiPlayer.getMethod("isLoaded");
        makeComponent = component.getMethod("fromColoredText", String.class);
        registerTeam = scoreboard.getMethod("registerTeam", String.class, component, component,
                nameVisibility, collisionRule, java.util.Collection.class, int.class, color);
        updateTeam = scoreboard.getMethod("updateTeam", String.class, component, component,
                nameVisibility, collisionRule, int.class, color);
        unregisterTeam = scoreboard.getMethod("unregisterTeam", String.class);
        setScore = scoreboard.getMethod("setScore", String.class, String.class, int.class, component, component);
        removeScore = scoreboard.getMethod("removeScore", String.class, String.class);
        teamPlayers = type("me.neznamy.tab.shared.platform.decorators.SafeScoreboard$Team").getMethod("getPlayers");
        getRaw = property.getMethod("getCurrentRawValue");
        updateProperty = property.getMethod("update");
        formatProperty = property.getMethod("getFormat", sharedPlayer);
        propertyConstructor = property.getConstructor(type("me.neznamy.tab.shared.features.types.RefreshableFeature"),
                sharedPlayer, String.class);
        // Адресный доступ не требует наличия необязательного LuckPerms API из других полей TabPlayer.
        teamData = MethodHandles.publicLookup().findGetter(sharedPlayer, "teamData",
                type("me.neznamy.tab.shared.features.nametags.NameTagPlayerData"));
        belowData = MethodHandles.publicLookup().findGetter(sharedPlayer, "belowNameData",
                type("me.neznamy.tab.shared.features.belowname.BelowNamePlayerData"));
        teams = safeScoreboard.getDeclaredField("teams");
        objectives = safeScoreboard.getDeclaredField("objectives");
        teams.setAccessible(true);
        objectives.setAccessible(true);
        refreshRegistration();
        rememberPlayers();
    }

    private Class<?> type(String name) throws ClassNotFoundException {
        return Class.forName(name, false, loader);
    }

    private void refreshRegistration() throws ReflectiveOperationException {
        api = apiClass.getMethod("getInstance").invoke(null);
        Object manager = apiClass.getMethod("getPlaceholderManager").invoke(api);
        if (manager == placeholderManager) {
            return;
        }
        Method register = type("me.neznamy.tab.api.placeholder.PlaceholderManager")
                .getMethod("registerPlayerPlaceholder", String.class, int.class, Function.class);
        register.invoke(manager, OFFLINE, 100, (Function<Object, String>) player -> placeholderValue(player, offline, ""));
        register.invoke(manager, HEALTH, 100, (Function<Object, String>) player -> placeholderValue(player, health, "0"));
        placeholderManager = manager;
    }

    private String placeholderValue(Object player, Map<UUID, String> values, String fallback) {
        if (closed) {
            return fallback;
        }
        try {
            return values.getOrDefault((UUID) getId.invoke(player), fallback);
        } catch (ReflectiveOperationException failure) {
            return fallback;
        }
    }

    private void rememberPlayers() throws ReflectiveOperationException {
        Set<UUID> onlineIds = new HashSet<>();
        for (Player player : Bukkit.getOnlinePlayers()) {
            onlineIds.add(player.getUniqueId());
            health.put(player.getUniqueId(), healthText(player));
            Object tabPlayer = getPlayer.invoke(api, player.getUniqueId());
            if (tabPlayer != null && (boolean) isLoaded.invoke(tabPlayer)) {
                knownPlayers.put(player.getUniqueId(), tabPlayer);
            }
        }
        knownPlayers.keySet().retainAll(onlineIds);
        for (Tag tag : tags.values()) {
            onlineIds.add(tag.ownerId);
            onlineIds.add(tag.body.getUniqueId());
        }
        health.keySet().retainAll(onlineIds);
    }

    boolean capture(CombatNpcSession session) {
        try {
            refreshRegistration();
            Object owner = getPlayer.invoke(api, session.ownerId);
            if (owner == null || !(boolean) isLoaded.invoke(owner)) {
                owner = knownPlayers.get(session.ownerId);
            }
            Object data = owner == null ? null : read(teamData, owner);
            Object below = owner == null ? null : read(belowData, owner);
            Object prefix = data == null ? null : field(data, "prefix");
            Object suffix = data == null ? null : field(data, "suffix");
            Object numberFormat = below == null ? null : field(below, "numberFormat");
            boolean enabled = data == null || !(boolean) data.getClass().getMethod("isDisabled").invoke(data);
            boolean collision = data == null || (boolean) data.getClass().getMethod("getCollisionRule").invoke(data);
            Tag tag = new Tag(session, data, new Template(owner, prefix, OFFLINE),
                    new Template(owner, suffix, ""), new Template(owner, numberFormat, HEALTH), enabled, collision);
            tags.put(session.sessionId, tag);
            updateValues(tag);
            return true;
        } catch (ReflectiveOperationException | RuntimeException failure) {
            warn(failure);
            return false;
        }
    }

    void refresh() {
        if (closed) {
            return;
        }
        try {
            refreshRegistration();
            rememberPlayers();
            refreshes++;
            for (Tag tag : tags.values()) {
                updateValues(tag);
                // TAB удаляет команду вышедшего игрока асинхронно; собственную регистрируем после его выхода из TAB.
                if (getPlayer.invoke(api, tag.ownerId) != null) {
                    continue;
                }
                Set<UUID> viewers = new HashSet<>();
                for (Player viewer : Bukkit.getOnlinePlayers()) {
                    Object tabViewer = getPlayer.invoke(api, viewer.getUniqueId());
                    if (tabViewer == null || !(boolean) isLoaded.invoke(tabViewer)
                            || viewer.getWorld() != tag.body.getWorld() || !viewer.canSee(tag.body)) {
                        continue;
                    }
                    viewers.add(viewer.getUniqueId());
                    updateView(tag, tabViewer, viewer.getUniqueId());
                }
                for (UUID id : new HashSet<>(tag.views.keySet())) {
                    if (!viewers.contains(id)) {
                        removeView(tag, tag.views.remove(id), true);
                    }
                }
            }
        } catch (ReflectiveOperationException | RuntimeException failure) {
            warn(failure);
        }
    }

    private void updateValues(Tag tag) {
        String value = healthText(tag.body);
        String marker = Utils.color(plugin.getSettings().getMessages().getCombatNpcOfflineMarker());
        health.put(tag.ownerId, value);
        health.put(tag.body.getUniqueId(), value);
        offline.put(tag.ownerId, marker);
        offline.put(tag.body.getUniqueId(), marker);
    }

    private void updateView(Tag tag, Object viewer, UUID viewerId) throws ReflectiveOperationException {
        Object scoreboard = getScoreboard.invoke(viewer);
        View view = tag.views.get(viewerId);
        if (view == null || view.scoreboard != scoreboard) {
            if (view != null) {
                removeView(tag, view, true);
            }
            view = new View(scoreboard);
            tag.views.put(viewerId, view);
        }
        String prefix = tag.prefix.render(viewer, tag);
        String suffix = tag.suffix.render(viewer, tag);
        Object viewerData = read(teamData, viewer);
        boolean hidden = (boolean) field(viewerData, "invisibleNameTagView");
        if (tag.data != null) {
            hidden |= (boolean) tag.data.getClass().getMethod("hasHiddenNametag").invoke(tag.data);
            hidden |= (boolean) tag.data.getClass().getMethod("hasHiddenNametag", sharedPlayer).invoke(tag.data, viewer);
        }
        synchronized (scoreboard) {
            boolean registered = contains(teams, scoreboard, tag.team);
            if (tag.enabled && (registered || !hasOtherTeam(scoreboard, tag))) {
                if (!registered || !prefix.equals(view.prefix) || !suffix.equals(view.suffix) || hidden != view.hidden) {
                    Object prefixComponent = makeComponent.invoke(null, prefix);
                    Object suffixComponent = makeComponent.invoke(null, suffix);
                    Object style = component.getMethod("getLastStyle").invoke(prefixComponent);
                    Object color = style.getClass().getMethod("toEnumChatFormat").invoke(style);
                    Object visibility = enumValue(nameVisibility, hidden ? "NEVER" : "ALWAYS");
                    Object collision = enumValue(collisionRule, tag.collision ? "ALWAYS" : "NEVER");
                    if (registered) {
                        updateTeam.invoke(scoreboard, tag.team, prefixComponent, suffixComponent, visibility, collision, 2, color);
                    } else {
                        registerTeam.invoke(scoreboard, tag.team, prefixComponent, suffixComponent, visibility,
                                collision, Collections.singletonList(tag.name), 2, color);
                    }
                }
                view.prefix = prefix;
                view.suffix = suffix;
                view.hidden = hidden;
            }
            Object below = read(belowData, viewer);
            if (!((AtomicBoolean) field(below, "disabled")).get() && contains(objectives, scoreboard, OBJECTIVE)) {
                int hp = (int) Math.ceil(Math.max(0, tag.body.getHealth()));
                String format = tag.numberFormat.render(viewer, tag);
                if (hp != view.hp || !format.equals(view.format) || refreshes % 10 == 0) {
                    setScore.invoke(scoreboard, OBJECTIVE, tag.name, hp, null, makeComponent.invoke(null, format));
                    view.hp = hp;
                    view.format = format;
                }
            }
        }
    }

    void remove(CombatNpcSession session) {
        Tag tag = tags.remove(session.sessionId);
        if (tag == null) {
            return;
        }
        offline.remove(tag.ownerId);
        offline.remove(tag.body.getUniqueId());
        health.remove(tag.body.getUniqueId());
        Player owner = Bukkit.getPlayer(tag.ownerId);
        if (owner == null) {
            health.remove(tag.ownerId);
        } else {
            health.put(tag.ownerId, healthText(owner));
        }
        boolean clearScore = false;
        try {
            clearScore = getPlayer.invoke(api, tag.ownerId) == null;
        } catch (ReflectiveOperationException | RuntimeException failure) {
            warn(failure);
        }
        for (View view : tag.views.values()) {
            try {
                removeView(tag, view, clearScore);
            } catch (ReflectiveOperationException | RuntimeException failure) {
                warn(failure);
            }
        }
    }

    void prepareReturn(UUID ownerId) {
        offline.remove(ownerId);
        for (Tag tag : tags.values()) {
            if (!tag.ownerId.equals(ownerId)) {
                continue;
            }
            // Убираем временную команду до LOW-обработчика входа TAB, иначе его anti-override блокирует обычный тег.
            for (View view : tag.views.values()) {
                try {
                    removeView(tag, view, false);
                } catch (ReflectiveOperationException | RuntimeException failure) {
                    warn(failure);
                }
            }
            tag.views.clear();
        }
    }

    private boolean hasOtherTeam(Object scoreboard, Tag tag) throws ReflectiveOperationException {
        Map<?, ?> registered = (Map<?, ?>) teams.get(scoreboard);
        for (Map.Entry<?, ?> entry : registered.entrySet()) {
            if (!tag.team.equals(entry.getKey())
                    && ((java.util.Collection<?>) teamPlayers.invoke(entry.getValue())).contains(tag.name)) {
                return true;
            }
        }
        return false;
    }

    private void removeView(Tag tag, View view, boolean clearScore) throws ReflectiveOperationException {
        synchronized (view.scoreboard) {
            if (contains(teams, view.scoreboard, tag.team)) {
                unregisterTeam.invoke(view.scoreboard, tag.team);
            }
            if (clearScore && contains(objectives, view.scoreboard, OBJECTIVE)) {
                removeScore.invoke(view.scoreboard, OBJECTIVE, tag.name);
            }
        }
    }

    void close() {
        closed = true;
        for (Tag tag : tags.values()) {
            for (View view : tag.views.values()) {
                try {
                    removeView(tag, view, getPlayer.invoke(api, tag.ownerId) == null);
                } catch (ReflectiveOperationException | RuntimeException failure) {
                    warn(failure);
                }
            }
        }
        tags.clear();
        try {
            if (placeholderManager != null) {
                Method unregister = type("me.neznamy.tab.api.placeholder.PlaceholderManager")
                        .getMethod("unregisterPlaceholder", String.class);
                unregister.invoke(placeholderManager, OFFLINE);
                unregister.invoke(placeholderManager, HEALTH);
            }
        } catch (ReflectiveOperationException | RuntimeException failure) {
            warn(failure);
        }
        knownPlayers.clear();
        health.clear();
        offline.clear();
    }

    private void warn(Exception failure) {
        if (!warned) {
            warned = true;
            plugin.getLogger().log(Level.WARNING, "Cannot synchronize combat nametags with TAB 5.5.0", failure);
        }
    }

    private static Object field(Object object, String name) throws ReflectiveOperationException {
        return object.getClass().getField(name).get(object);
    }

    private static Object read(MethodHandle getter, Object object) throws ReflectiveOperationException {
        try {
            return getter.invoke(object);
        } catch (Throwable failure) {
            if (failure instanceof Error) {
                throw (Error) failure;
            }
            throw new ReflectiveOperationException("Cannot read TAB player data", failure);
        }
    }

    private static boolean contains(Field field, Object object, String key) throws IllegalAccessException {
        return ((Map<?, ?>) field.get(object)).containsKey(key);
    }

    private static String healthText(Player player) {
        return Integer.toString((int) Math.ceil(Math.max(0, player.getHealth())));
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Object enumValue(Class<?> type, String name) {
        return Enum.valueOf((Class) type, name);
    }

    private final class Template {
        private final Object property;
        private final String literal;

        private Template(Object owner, Object original, String fallback) throws ReflectiveOperationException {
            String raw = original == null ? fallback : (String) getRaw.invoke(original);
            literal = raw.replace(OFFLINE, OFFLINE_TOKEN).replace(HEALTH, HEALTH_TOKEN)
                    .replace("%health%", HEALTH_TOKEN).replace("%player_health%", HEALTH_TOKEN);
            // У копии нет слушателя TAB: обновления тела не возобновляют обработку вышедшего игрока.
            property = owner == null ? null : propertyConstructor.newInstance(null, owner, literal);
        }

        private String render(Object viewer, Tag tag) throws ReflectiveOperationException {
            String value = literal;
            if (property != null) {
                updateProperty.invoke(property);
                value = (String) formatProperty.invoke(property, viewer);
            }
            return value.replace(OFFLINE_TOKEN, offline.getOrDefault(tag.ownerId, ""))
                    .replace(HEALTH_TOKEN, health.getOrDefault(tag.ownerId, "0"));
        }
    }

    private static final class Tag {
        private final UUID ownerId;
        private final Player body;
        private final String name;
        private final String team;
        private final Object data;
        private final Template prefix;
        private final Template suffix;
        private final Template numberFormat;
        private final boolean enabled;
        private final boolean collision;
        private final Map<UUID, View> views = new HashMap<>();

        private Tag(CombatNpcSession session, Object data, Template prefix, Template suffix,
                    Template numberFormat, boolean enabled, boolean collision) {
            ownerId = session.ownerId;
            body = session.body.getPlayer();
            name = session.ownerName;
            team = "AR" + session.sessionId.toString().replace("-", "").substring(0, 14);
            this.data = data;
            this.prefix = prefix;
            this.suffix = suffix;
            this.numberFormat = numberFormat;
            this.enabled = enabled;
            this.collision = collision;
        }
    }

    private static final class View {
        private final Object scoreboard;
        private String prefix;
        private String suffix;
        private String format;
        private int hp = -1;
        private boolean hidden;

        private View(Object scoreboard) {
            this.scoreboard = scoreboard;
        }
    }
}
