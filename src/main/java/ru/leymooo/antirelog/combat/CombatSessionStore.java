package ru.leymooo.antirelog.combat;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

final class CombatSessionStore {

    private final Path file;

    CombatSessionStore(File directory) {
        file = new File(directory, "combat-sessions.yml").toPath();
    }

    Map<UUID, CombatNpcSession> load() throws IOException, InvalidConfigurationException {
        Map<UUID, CombatNpcSession> result = new LinkedHashMap<>();
        if (!Files.exists(file)) {
            return result;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.load(file.toFile());
        if (yaml.getInt("format-version") != 1) {
            throw new IOException("Unsupported combat session format");
        }
        ConfigurationSection sessions = yaml.getConfigurationSection("sessions");
        if (sessions == null) {
            throw new IOException("Missing combat sessions section");
        }
        for (String key : sessions.getKeys(false)) {
            CombatNpcSession session = CombatNpcSession.load(sessions.getConfigurationSection(key));
            if (session.state != CombatNpcSession.State.CONSUMED) {
                result.put(session.ownerId, session);
            }
        }
        return result;
    }

    void save(Collection<CombatNpcSession> sessions) throws IOException {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("format-version", 1);
        ConfigurationSection root = yaml.createSection("sessions");
        for (CombatNpcSession session : sessions) {
            session.save(root.createSection(session.ownerId.toString()));
        }
        Files.createDirectories(file.getParent());
        Path pending = file.resolveSibling("combat-sessions.pending.yml");
        byte[] bytes = yaml.saveToString().getBytes(StandardCharsets.UTF_8);
        try (FileChannel channel = FileChannel.open(pending, StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
            ByteBuffer buffer = ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) {
                channel.write(buffer);
            }
            channel.force(true);
        }
        // Старый журнал остаётся целым, если процесс завершится во время записи нового.
        try {
            Files.move(pending, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException failure) {
            throw new IOException("Combat session storage requires atomic file replacement", failure);
        }
    }
}
