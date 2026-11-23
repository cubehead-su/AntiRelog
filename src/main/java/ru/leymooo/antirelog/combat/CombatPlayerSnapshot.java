package ru.leymooo.antirelog.combat;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffect;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

public final class CombatPlayerSnapshot {

    private UUID worldId;
    private String worldName;
    private double x;
    private double y;
    private double z;
    private float yaw;
    private float pitch;
    private double health;
    private double absorption;
    private String attributes;
    private ItemStack[] inventory;
    private ItemStack cursor;
    private int selectedSlot;
    private int level;
    private float experience;
    private int totalExperience;
    private int food;
    private float saturation;
    private float exhaustion;
    private int air;
    private int fireTicks;
    private int frozenTicks;
    private float fallDistance;
    private int noDamageTicks;
    private int maximumNoDamageTicks;
    private double lastDamage;
    private Vector velocity;
    private Collection<PotionEffect> effects;

    public static CombatPlayerSnapshot capture(Player player, PaperCombatBody adapter)
            throws ReflectiveOperationException {
        CombatPlayerSnapshot snapshot = new CombatPlayerSnapshot();
        Location location = player.getLocation();
        snapshot.worldId = location.getWorld().getUID();
        snapshot.worldName = location.getWorld().getName();
        snapshot.x = location.getX();
        snapshot.y = location.getY();
        snapshot.z = location.getZ();
        snapshot.yaw = location.getYaw();
        snapshot.pitch = location.getPitch();
        snapshot.health = player.getHealth();
        snapshot.absorption = player.getAbsorptionAmount();
        snapshot.attributes = adapter.saveAttributes(player);
        snapshot.inventory = Arrays.stream(player.getInventory().getContents())
                .map(item -> item == null ? null : item.clone()).toArray(ItemStack[]::new);
        snapshot.cursor = player.getItemOnCursor() == null ? null : player.getItemOnCursor().clone();
        snapshot.selectedSlot = player.getInventory().getHeldItemSlot();
        snapshot.level = player.getLevel();
        snapshot.experience = player.getExp();
        snapshot.totalExperience = player.getTotalExperience();
        snapshot.food = player.getFoodLevel();
        snapshot.saturation = player.getSaturation();
        snapshot.exhaustion = player.getExhaustion();
        snapshot.air = player.getRemainingAir();
        snapshot.fireTicks = player.getFireTicks();
        snapshot.frozenTicks = player.getFreezeTicks();
        snapshot.fallDistance = player.getFallDistance();
        snapshot.noDamageTicks = player.getNoDamageTicks();
        snapshot.maximumNoDamageTicks = player.getMaximumNoDamageTicks();
        snapshot.lastDamage = player.getLastDamage();
        snapshot.velocity = player.getVelocity().clone();
        snapshot.effects = new ArrayList<>(player.getActivePotionEffects());
        return snapshot;
    }

    public void apply(Player player, PaperCombatBody adapter) throws ReflectiveOperationException {
        clear(player);
        adapter.loadAttributes(player, attributes);
        player.getInventory().setContents(Arrays.stream(inventory)
                .map(item -> item == null ? null : item.clone()).toArray(ItemStack[]::new));
        player.getInventory().setHeldItemSlot(selectedSlot);
        player.setItemOnCursor(cursor == null ? null : cursor.clone());
        for (PotionEffect effect : new ArrayList<>(player.getActivePotionEffects())) {
            player.removePotionEffect(effect.getType());
        }
        player.addPotionEffects(effects);
        adapter.synchronizeEquipment(player);
        player.setHealth(Math.max(0.01, Math.min(health, player.getAttribute(Attribute.MAX_HEALTH).getValue())));
        player.setAbsorptionAmount(absorption);
        player.setLevel(level);
        player.setExp(experience);
        player.setTotalExperience(totalExperience);
        player.setFoodLevel(food);
        player.setSaturation(saturation);
        player.setExhaustion(exhaustion);
        player.setRemainingAir(air);
        player.setFireTicks(fireTicks);
        player.setFreezeTicks(frozenTicks);
        player.setFallDistance(fallDistance);
        player.setNoDamageTicks(noDamageTicks);
        player.setMaximumNoDamageTicks(maximumNoDamageTicks);
        player.setLastDamage(lastDamage);
        player.setVelocity(velocity.clone());
    }

    public static void clear(Player player) {
        player.getInventory().clear();
        player.setItemOnCursor(null);
        player.setLevel(0);
        player.setExp(0);
        player.setTotalExperience(0);
    }

    public Location getLocation() {
        World world = Bukkit.getWorld(worldId);
        if (world == null) {
            throw new IllegalStateException("Combat session world is not loaded: " + worldName);
        }
        return new Location(world, x, y, z, yaw, pitch);
    }

    public ItemStack[] getInventory() {
        ItemStack[] items = Arrays.copyOf(inventory, inventory.length + 1);
        items[inventory.length] = cursor;
        return items;
    }

    public int getExperienceToDrop() {
        double base = level <= 16 ? (double) level * level + 6.0 * level
                : level <= 31 ? 2.5 * level * level - 40.5 * level + 360
                : 4.5 * level * level - 162.5 * level + 2220;
        long toNext = level >= 30 ? 9L * level - 158 : level >= 15 ? 5L * level - 38 : 2L * level + 7;
        return (int) Math.min(Integer.MAX_VALUE, Math.max(0, Math.floor(base + experience * toNext)));
    }

    public void save(ConfigurationSection section) {
        section.set("world-id", worldId.toString());
        section.set("world-name", worldName);
        section.set("x", x);
        section.set("y", y);
        section.set("z", z);
        section.set("yaw", yaw);
        section.set("pitch", pitch);
        section.set("health", health);
        section.set("absorption", absorption);
        section.set("attributes", attributes);
        section.set("inventory", Arrays.asList(inventory));
        section.set("cursor", cursor);
        section.set("selected-slot", selectedSlot);
        section.set("level", level);
        section.set("experience", experience);
        section.set("total-experience", totalExperience);
        section.set("food", food);
        section.set("saturation", saturation);
        section.set("exhaustion", exhaustion);
        section.set("air", air);
        section.set("fire-ticks", fireTicks);
        section.set("frozen-ticks", frozenTicks);
        section.set("fall-distance", fallDistance);
        section.set("no-damage-ticks", noDamageTicks);
        section.set("maximum-no-damage-ticks", maximumNoDamageTicks);
        section.set("last-damage", lastDamage);
        section.set("velocity", velocity);
        section.set("effects", new ArrayList<>(effects));
    }

    public static CombatPlayerSnapshot load(ConfigurationSection section) {
        if (section == null) {
            throw new IllegalArgumentException("Missing combat player snapshot");
        }
        CombatPlayerSnapshot snapshot = new CombatPlayerSnapshot();
        snapshot.worldId = UUID.fromString(section.getString("world-id"));
        snapshot.worldName = section.getString("world-name");
        snapshot.x = section.getDouble("x");
        snapshot.y = section.getDouble("y");
        snapshot.z = section.getDouble("z");
        snapshot.yaw = (float) section.getDouble("yaw");
        snapshot.pitch = (float) section.getDouble("pitch");
        snapshot.health = section.getDouble("health");
        snapshot.absorption = section.getDouble("absorption");
        snapshot.attributes = section.getString("attributes");
        List<?> items = section.getList("inventory");
        if (items == null || items.size() != 41 || snapshot.attributes == null) {
            throw new IllegalArgumentException("Invalid combat player inventory or attributes");
        }
        snapshot.inventory = items.toArray(new ItemStack[0]);
        snapshot.cursor = section.getItemStack("cursor");
        snapshot.selectedSlot = section.getInt("selected-slot");
        snapshot.level = section.getInt("level");
        snapshot.experience = (float) section.getDouble("experience");
        snapshot.totalExperience = section.getInt("total-experience");
        snapshot.food = section.getInt("food");
        snapshot.saturation = (float) section.getDouble("saturation");
        snapshot.exhaustion = (float) section.getDouble("exhaustion");
        snapshot.air = section.getInt("air");
        snapshot.fireTicks = section.getInt("fire-ticks");
        snapshot.frozenTicks = section.getInt("frozen-ticks");
        snapshot.fallDistance = (float) section.getDouble("fall-distance");
        snapshot.noDamageTicks = section.getInt("no-damage-ticks");
        snapshot.maximumNoDamageTicks = section.getInt("maximum-no-damage-ticks", 20);
        snapshot.lastDamage = section.getDouble("last-damage");
        snapshot.velocity = section.getVector("velocity", new Vector());
        snapshot.effects = new ArrayList<>();
        for (Object effect : section.getList("effects", new ArrayList<>())) {
            snapshot.effects.add((PotionEffect) effect);
        }
        return snapshot;
    }
}
