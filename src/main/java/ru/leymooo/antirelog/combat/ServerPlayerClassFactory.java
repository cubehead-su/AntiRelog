package ru.leymooo.antirelog.combat;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;

final class ServerPlayerClassFactory extends ClassLoader {

    private static final String NAME = "ru/leymooo/antirelog/combat/ServerCombatPlayer";
    private static final String PARENT = "net/minecraft/server/level/ServerPlayer";
    private static final String CONSTRUCTOR_ARGUMENTS = "(Lnet/minecraft/server/MinecraftServer;"
            + "Lnet/minecraft/server/level/ServerLevel;Lcom/mojang/authlib/GameProfile;"
            + "Lnet/minecraft/server/level/ClientInformation;";

    ServerPlayerClassFactory(ClassLoader parent) {
        super(parent);
    }

    Class<?> create() throws IOException {
        // Переопределения сохраняют серверную физику и отделяют смерть куклы от смерти игрока.
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeInt(0xCAFEBABE);
        out.writeShort(0);
        out.writeShort(52);
        out.writeShort(25);
        utf(out, NAME);
        reference(out, 7, 1);
        utf(out, PARENT);
        reference(out, 7, 3);
        utf(out, "<init>");
        utf(out, CONSTRUCTOR_ARGUMENTS + ")V");
        member(out, 12, 5, 6);
        member(out, 10, 4, 7);
        utf(out, "Code");
        utf(out, "isControlledByClient");
        utf(out, "()Z");
        utf(out, CONSTRUCTOR_ARGUMENTS + "Ljava/util/function/Consumer;)V");
        utf(out, "onDeath");
        utf(out, "Ljava/util/function/Consumer;");
        member(out, 12, 13, 14);
        member(out, 9, 2, 15);
        utf(out, "java/util/function/Consumer");
        reference(out, 7, 17);
        utf(out, "accept");
        utf(out, "(Ljava/lang/Object;)V");
        member(out, 12, 19, 20);
        member(out, 11, 18, 21);
        utf(out, "die");
        utf(out, "(Lnet/minecraft/world/damagesource/DamageSource;)V");
        out.writeShort(0x0021);
        out.writeShort(2);
        out.writeShort(4);
        out.writeShort(0);
        out.writeShort(1);
        out.writeShort(0x0012);
        out.writeShort(13);
        out.writeShort(14);
        out.writeShort(0);
        out.writeShort(3);
        method(out, 5, 12, 5, 6, new byte[]{42, 43, 44, 45, 25, 4, (byte) 183, 0, 8,
                42, 25, 5, (byte) 181, 0, 16, (byte) 177});
        method(out, 10, 11, 1, 1, new byte[]{3, (byte) 172});
        method(out, 23, 24, 2, 2, new byte[]{42, (byte) 180, 0, 16, 43, (byte) 185, 0, 22, 2, 0, (byte) 177});
        out.writeShort(0);
        byte[] code = bytes.toByteArray();
        return defineClass(NAME.replace('/', '.'), code, 0, code.length);
    }

    private static void utf(DataOutputStream out, String value) throws IOException {
        out.writeByte(1);
        out.writeUTF(value);
    }

    private static void reference(DataOutputStream out, int type, int index) throws IOException {
        out.writeByte(type);
        out.writeShort(index);
    }

    private static void member(DataOutputStream out, int type, int owner, int index) throws IOException {
        out.writeByte(type);
        out.writeShort(owner);
        out.writeShort(index);
    }

    private static void method(DataOutputStream out, int name, int descriptor, int stack, int locals,
                               byte[] code) throws IOException {
        out.writeShort(1);
        out.writeShort(name);
        out.writeShort(descriptor);
        out.writeShort(1);
        out.writeShort(9);
        out.writeInt(12 + code.length);
        out.writeShort(stack);
        out.writeShort(locals);
        out.writeInt(code.length);
        out.write(code);
        out.writeShort(0);
        out.writeShort(0);
    }
}
