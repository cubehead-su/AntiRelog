package ru.leymooo.antirelog.combat;

import org.bukkit.Chunk;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.TextDisplay;
import ru.leymooo.antirelog.manager.CooldownManager.CooldownType;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public final class CombatNpcSession {

    public enum State {
        ALIVE, KILLED, DESPAWNED, CONSUMED
    }

    final UUID ownerId;
    final String ownerName;
    final UUID sessionId;
    State state;
    CombatPlayerSnapshot snapshot;
    long expiresAt;
    long totemAvailableAt;
    final Map<CooldownType, Long> cooldowns = new HashMap<>();
    PaperCombatBody.Body body;
    TextDisplay label;
    Chunk chunk;

    CombatNpcSession(UUID ownerId, String ownerName, CombatPlayerSnapshot snapshot, int seconds) {
        this.ownerId = ownerId;
        this.ownerName = ownerName;
        this.sessionId = UUID.randomUUID();
        this.snapshot = snapshot;
        this.state = State.ALIVE;
        this.expiresAt = System.currentTimeMillis() + seconds * 1000L;
    }

    private CombatNpcSession(ConfigurationSection section) {
        this.ownerId = UUID.fromString(section.getName());
        this.ownerName = section.getString("owner-name");
        this.sessionId = UUID.fromString(section.getString("session-id"));
        this.state = State.valueOf(section.getString("state"));
        this.expiresAt = section.getLong("expires-at");
        this.totemAvailableAt = section.getLong("totem-available-at");
        if (state != State.CONSUMED) {
            snapshot = CombatPlayerSnapshot.load(section.getConfigurationSection("snapshot"));
            for (CooldownType type : CooldownType.values()) {
                if (section.contains("cooldowns." + type.name())) {
                    cooldowns.put(type, section.getLong("cooldowns." + type.name()));
                }
            }
        }
    }

    int secondsRemaining() {
        return (int) Math.max(0, Math.ceil((expiresAt - System.currentTimeMillis()) / 1000.0));
    }

    void save(ConfigurationSection section) {
        section.set("owner-name", ownerName);
        section.set("session-id", sessionId.toString());
        section.set("state", state.name());
        section.set("expires-at", expiresAt);
        section.set("totem-available-at", totemAvailableAt);
        if (state != State.CONSUMED) {
            snapshot.save(section.createSection("snapshot"));
            cooldowns.forEach((type, added) -> section.set("cooldowns." + type.name(), added));
        }
    }

    static CombatNpcSession load(ConfigurationSection section) {
        return new CombatNpcSession(section);
    }
}
