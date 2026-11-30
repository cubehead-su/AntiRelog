package ru.leymooo.antirelog.combat;

import org.bukkit.Bukkit;
import org.bukkit.EntityEffect;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.util.Vector;

import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.util.Collections;
import java.util.UUID;
import java.util.function.Consumer;

public final class PaperCombatBody {

    private final Class<?> serverPlayer = type("net.minecraft.server.level.ServerPlayer");
    private final Class<?> gameProfile = type("com.mojang.authlib.GameProfile");
    private final Class<?> clientInformation = type("net.minecraft.server.level.ClientInformation");
    private final Class<?> connectionClass = type("net.minecraft.network.Connection");
    private final Class<?> packetClass = type("net.minecraft.network.protocol.Packet");
    private final Class<?> channelClass = type("io.netty.channel.embedded.EmbeddedChannel");
    private final Class<?> infoPacket = type("net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket");
    private final Class<?> motionPacket = type("net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket");
    private final Class<?> damageSource = type("net.minecraft.world.damagesource.DamageSource");
    private final Class<?> removalReason = type("net.minecraft.world.entity.Entity$RemovalReason");
    private final Constructor<?> bodyConstructor;
    private final Method sendPacket;

    public PaperCombatBody() throws ReflectiveOperationException, java.io.IOException {
        if (!Bukkit.getBukkitVersion().startsWith("1.21.4-")) {
            throw new IllegalStateException("Combat bodies require Paper/Purpur 1.21.4");
        }
        bodyConstructor = new ServerPlayerClassFactory(getClass().getClassLoader()).create().getConstructor(
                type("net.minecraft.server.MinecraftServer"), type("net.minecraft.server.level.ServerLevel"),
                gameProfile, clientInformation, Consumer.class);
        sendPacket = type("net.minecraft.server.network.ServerCommonPacketListenerImpl")
                .getMethod("send", packetClass);
        serverPlayer.getMethod("doTick");
        serverPlayer.getMethod("detectEquipmentUpdatesPublic");
        serverPlayer.getMethod("setClientLoaded", boolean.class);
        infoPacket.getMethod("createSinglePlayerInitializing", serverPlayer, boolean.class);
    }

    public Body create(Player owner, Consumer<Object> onDeath) throws ReflectiveOperationException {
        Object original = handle(owner);
        Object originalProfile = serverPlayer.getMethod("getGameProfile").invoke(original);
        Object profile = gameProfile.getConstructor(UUID.class, String.class)
                .newInstance(UUID.randomUUID(), owner.getName());
        Object properties = gameProfile.getMethod("getProperties").invoke(profile);
        Object originalProperties = gameProfile.getMethod("getProperties").invoke(originalProfile);
        type("com.google.common.collect.Multimap").getMethod("putAll", type("com.google.common.collect.Multimap"))
                .invoke(properties, originalProperties);
        Object level = owner.getWorld().getClass().getMethod("getHandle").invoke(owner.getWorld());
        Object server = Bukkit.getServer().getClass().getMethod("getServer").invoke(Bukkit.getServer());
        Object client = serverPlayer.getMethod("clientInformation").invoke(original);
        Object npc = bodyConstructor.newInstance(server, level, profile, client, onDeath);
        Object channel = channelClass.getConstructor(Array.newInstance(type("io.netty.channel.ChannelHandler"), 0).getClass())
                .newInstance(Array.newInstance(type("io.netty.channel.ChannelHandler"), 0));
        Object connection = connectionClass.getConstructor(type("net.minecraft.network.protocol.PacketFlow"))
                .newInstance(enumValue("net.minecraft.network.protocol.PacketFlow", "SERVERBOUND"));
        connectionClass.getField("channel").set(connection, channel);
        connectionClass.getField("address").set(connection, new InetSocketAddress("127.0.0.1", 0));
        connectionClass.getField("preparing").setBoolean(connection, false);
        Class<?> cookieClass = type("net.minecraft.server.network.CommonListenerCookie");
        Object cookie = cookieClass.getConstructor(gameProfile, int.class, clientInformation, boolean.class)
                .newInstance(profile, 0, client, false);
        try {
            type("net.minecraft.server.network.ServerGamePacketListenerImpl").getConstructor(
                    type("net.minecraft.server.MinecraftServer"), connectionClass, serverPlayer, cookieClass)
                    .newInstance(server, connection, npc, cookie);
            Location location = owner.getLocation();
            serverPlayer.getMethod("absMoveTo", double.class, double.class, double.class, float.class, float.class)
                    .invoke(npc, location.getX(), location.getY(), location.getZ(), location.getYaw(), location.getPitch());
            serverPlayer.getMethod("setYHeadRot", float.class).invoke(npc, location.getYaw());
            serverPlayer.getMethod("setYBodyRot", float.class).invoke(npc, location.getYaw());
            serverPlayer.getMethod("setClientLoaded", boolean.class).invoke(npc, true);
            serverPlayer.getField("isRealPlayer").setBoolean(npc, false);
            serverPlayer.getField("takeXpDelay").setInt(npc, Integer.MAX_VALUE);
            Player player = (Player) serverPlayer.getMethod("getBukkitEntity").invoke(npc);
            player.setPersistent(false);
            player.setCanPickupItems(false);
            player.setSleepingIgnored(true);
            Body body = new Body(npc, level, channel, player);
            drain(body, false);
            return body;
        } catch (ReflectiveOperationException | RuntimeException failure) {
            channelClass.getMethod("finishAndReleaseAll").invoke(channel);
            throw failure;
        }
    }

    public void spawn(Body body) throws ReflectiveOperationException {
        for (Player viewer : Bukkit.getOnlinePlayers()) {
            showProfile(body, viewer);
        }
        body.level.getClass().getMethod("addNewPlayer", serverPlayer).invoke(body.level, body.handle);
        if (!body.player.isValid()) {
            throw new IllegalStateException("Server rejected combat body");
        }
    }

    public void showProfile(Body body, Player viewer) throws ReflectiveOperationException {
        Object packet = infoPacket.getMethod("createSinglePlayerInitializing", serverPlayer, boolean.class)
                .invoke(null, body.handle, false);
        send(viewer, packet);
    }

    public void tick(Body body) throws ReflectiveOperationException {
        // Игрового подключения нет, поэтому полный тик и полученный клиентский импульс применяем здесь.
        drain(body, true);
        serverPlayer.getMethod("doTick").invoke(body.handle);
        drain(body, true);
    }

    private void drain(Body body, boolean applyVelocity) throws ReflectiveOperationException {
        channelClass.getMethod("runPendingTasks").invoke(body.channel);
        Object packet;
        Method read = channelClass.getMethod("readOutbound");
        while ((packet = read.invoke(body.channel)) != null) {
            if (applyVelocity && motionPacket.isInstance(packet)
                    && ((Number) motionPacket.getMethod("getId").invoke(packet)).intValue() == body.player.getEntityId()) {
                double x = ((Number) motionPacket.getMethod("getXa").invoke(packet)).doubleValue();
                double y = ((Number) motionPacket.getMethod("getYa").invoke(packet)).doubleValue();
                double z = ((Number) motionPacket.getMethod("getZa").invoke(packet)).doubleValue();
                body.player.setVelocity(new Vector(x, y, z));
            }
            type("io.netty.util.ReferenceCountUtil").getMethod("release", Object.class).invoke(null, packet);
        }
    }

    public void remove(Body body) throws ReflectiveOperationException {
        try {
            Object level = body.player.getWorld().getClass().getMethod("getHandle").invoke(body.player.getWorld());
            level.getClass().getMethod("removePlayerImmediately", serverPlayer, removalReason)
                    .invoke(level, body.handle, enumValue("net.minecraft.world.entity.Entity$RemovalReason", "DISCARDED"));
            Object packet = type("net.minecraft.network.protocol.game.ClientboundPlayerInfoRemovePacket")
                    .getConstructor(java.util.List.class).newInstance(Collections.singletonList(body.player.getUniqueId()));
            for (Player viewer : Bukkit.getOnlinePlayers()) {
                send(viewer, packet);
            }
        } finally {
            channelClass.getMethod("finishAndReleaseAll").invoke(body.channel);
        }
    }

    public void finishDeath(Body body, Object source) throws ReflectiveOperationException {
        body.player.playEffect(EntityEffect.DEATH);
        Object killer = serverPlayer.getMethod("getKillCredit").invoke(body.handle);
        if (killer != null) {
            killer.getClass().getMethod("awardKillScore", type("net.minecraft.world.entity.Entity"), damageSource)
                    .invoke(killer, body.handle, source);
        }
    }

    public void respawn(Player player) throws ReflectiveOperationException {
        Object handle = handle(player);
        Object server = Bukkit.getServer().getClass().getMethod("getServer").invoke(Bukkit.getServer());
        Object playerList = server.getClass().getMethod("getPlayerList").invoke(server);
        playerList.getClass().getMethod("respawn", serverPlayer, boolean.class, removalReason,
                        PlayerRespawnEvent.RespawnReason.class)
                .invoke(playerList, handle, false, enumValue(removalReason.getName(), "KILLED"),
                        PlayerRespawnEvent.RespawnReason.DEATH);
        Object connection = serverPlayer.getField("connection").get(handle);
        connection.getClass().getMethod("resetPosition").invoke(connection);
    }

    public String saveAttributes(Player player) throws ReflectiveOperationException {
        Object attributes = serverPlayer.getMethod("getAttributes").invoke(handle(player));
        return attributes.getClass().getMethod("save").invoke(attributes).toString();
    }

    public void loadAttributes(Player player, String data) throws ReflectiveOperationException {
        Object tag = type("net.minecraft.nbt.TagParser").getMethod("parseTag", String.class)
                .invoke(null, "{attributes:" + data + "}");
        Object list = type("net.minecraft.nbt.CompoundTag").getMethod("getList", String.class, int.class)
                .invoke(tag, "attributes", 10);
        Object attributes = serverPlayer.getMethod("getAttributes").invoke(handle(player));
        attributes.getClass().getMethod("load", type("net.minecraft.nbt.ListTag")).invoke(attributes, list);
    }

    public void synchronizeEquipment(Player player) throws ReflectiveOperationException {
        serverPlayer.getMethod("detectEquipmentUpdatesPublic").invoke(handle(player));
    }

    String describeNativeDamageState(Player player) {
        try {
            Object handle = handle(player);
            return " clientLoaded=" + serverPlayer.getMethod("hasClientLoaded").invoke(handle)
                    + " changingDimension=" + serverPlayer.getMethod("isChangingDimension").invoke(handle);
        } catch (ReflectiveOperationException failure) {
            return " nativeDamageState=unavailable";
        }
    }

    private void send(Player viewer, Object packet) throws ReflectiveOperationException {
        Field connection = serverPlayer.getField("connection");
        sendPacket.invoke(connection.get(handle(viewer)), packet);
    }

    private static Object handle(Player player) throws ReflectiveOperationException {
        return player.getClass().getMethod("getHandle").invoke(player);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Object enumValue(String name, String constant) {
        return Enum.valueOf((Class) type(name), constant);
    }

    private static Class<?> type(String name) {
        try {
            return Class.forName(name);
        } catch (ClassNotFoundException failure) {
            throw new IllegalStateException("Missing server class: " + name, failure);
        }
    }

    public static final class Body {
        private final Object handle;
        private final Object level;
        private final Object channel;
        private final Player player;

        private Body(Object handle, Object level, Object channel, Player player) {
            this.handle = handle;
            this.level = level;
            this.channel = channel;
            this.player = player;
        }

        public Player getPlayer() {
            return player;
        }
    }
}
