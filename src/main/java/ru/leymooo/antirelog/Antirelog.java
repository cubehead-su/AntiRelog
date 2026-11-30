package ru.leymooo.antirelog;

import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.codemc.worldguardwrapper.WorldGuardWrapper;
import ru.leymooo.annotatedyaml.Configuration;
import ru.leymooo.annotatedyaml.ConfigurationProvider;
import ru.leymooo.annotatedyaml.provider.BukkitConfigurationProvider;
import ru.leymooo.antirelog.config.Settings;
import ru.leymooo.antirelog.combat.CombatNpcDebug;
import ru.leymooo.antirelog.combat.CombatNpcManager;
import ru.leymooo.antirelog.listeners.CooldownListener;
import ru.leymooo.antirelog.listeners.PvPListener;
import ru.leymooo.antirelog.listeners.WorldGuardListener;
import ru.leymooo.antirelog.manager.BossbarManager;
import ru.leymooo.antirelog.manager.CooldownManager;
import ru.leymooo.antirelog.manager.PowerUpsManager;
import ru.leymooo.antirelog.manager.PvPManager;
import ru.leymooo.antirelog.manager.PvpBorderManager;
import ru.leymooo.antirelog.util.ProtocolLibUtils;
import ru.leymooo.antirelog.util.VersionUtils;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Comparator;
import java.util.List;
import java.util.logging.Level;
import java.util.stream.Stream;

public class Antirelog extends JavaPlugin {
    private Settings settings;
    private PvPManager pvpManager;
    private CooldownManager cooldownManager;
    private PvpBorderManager pvpBorderManager;
    private final CombatNpcDebug combatNpcDebug = new CombatNpcDebug(this);
    private CombatNpcManager combatNpcManager;
    private boolean protocolLib;
    private boolean worldguard;

    @Override
    public void onEnable() {
        loadConfig();
        pvpManager = new PvPManager(settings, this);
        detectPlugins();
        cooldownManager = new CooldownManager(this, settings);
        enableCombatNpcs();
        if (protocolLib) {
            ProtocolLibUtils.createListener(cooldownManager, pvpManager, this);
        }
        getServer().getPluginManager().registerEvents(new PvPListener(this, pvpManager, settings), this);
        getServer().getPluginManager().registerEvents(new CooldownListener(this, cooldownManager, pvpManager, settings), this);
    }

    @Override
    public void onDisable() {
        combatNpcDebug.setEnabled(false);
        if (combatNpcManager != null) {
            combatNpcManager.close();
        }
        if (pvpManager != null) {
            pvpManager.onPluginDisable();
        }
        if (cooldownManager != null) {
            cooldownManager.clearAll();
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length > 0) {
            if (args[0].equalsIgnoreCase("debug")) {
                return combatDebugCommand(sender, label, args);
            }
            if (args[0].equalsIgnoreCase("reload") && sender.hasPermission("antirelog.reload")) {
                reloadSettings();
                sender.sendMessage("§aReloaded");
                getLogger().info(settings.toString());
                return true;
            }
            if (args[0].equalsIgnoreCase("unpvp") && sender.hasPermission("antirelog.admin")) {
                if (args.length < 2) {
                    sender.sendMessage("§cИспользование: /antirelog unpvp <player>");
                    return true;
                }
                Player target = Bukkit.getPlayer(args[1]);
                if (target == null) {
                    sender.sendMessage("§cИгрок §e" + args[1] + " §cне найден.");
                    return true;
                }
                if (!pvpManager.isInPvP(target) && !pvpManager.isInSilentPvP(target)) {
                    sender.sendMessage("§cИгрок §e" + target.getName() + " §cне находится в PvP.");
                    return true;
                }
                pvpManager.stopPvP(target);
                sender.sendMessage("§aPvP режим снят с игрока §e" + target.getName());
                return true;
            }
            if (args[0].equalsIgnoreCase("test") && sender.hasPermission("antirelog.reload")) {
                getPvpManager().tryStartPvP((Player) sender, (Player) sender);
                sender.sendMessage("§aTest");
                return true;
            }
        }
        return true;
    }

    private boolean combatDebugCommand(CommandSender sender, String label, String[] args) {
        if (!sender.hasPermission("antirelog.debug") && !sender.hasPermission("antirelog.admin")) {
            sender.sendMessage("§cНет прав на управление диагностикой AntiRelog.");
            return true;
        }
        if (args.length == 2 && args[1].equalsIgnoreCase("on")) {
            combatNpcDebug.setEnabled(true);
        } else if (args.length == 2 && args[1].equalsIgnoreCase("off")) {
            combatNpcDebug.setEnabled(false);
        } else if (args.length != 1) {
            sender.sendMessage("§cИспользование /" + label + " debug <on|off>");
            return true;
        }
        sender.sendMessage(combatNpcDebug.isEnabled() ? "§aДиагностика PvP-кукол включена. Ищите [CombatDebug] в консоли."
                : "§7Диагностика PvP-кукол выключена.");
        return true;
    }

    private void loadConfig() {
        fixFolder();
        settings = Configuration.builder(Settings.class)
                .file(new File(getDataFolder(), "config.yml"))
                .provider(BukkitConfigurationProvider.class).build();
        ConfigurationProvider provider = settings.getConfigurationProvider();
        provider.reloadFileFromDisk();
        File file = provider.getConfigFile();
        //rename old config
        if (file.exists() && provider.get("config-version") == null) {
            try {
                Files.move(file.toPath(), new File(file.getParentFile(), "config.old." + System.nanoTime()).toPath(),
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                e.printStackTrace();
            }
            provider.reloadFileFromDisk();
        }
        if (!file.exists()) {
            //create new file
            settings.save();
            settings.loaded();
            getLogger().info("config.yml успешно создан");
        } else if (provider.isFileSuccessfullyLoaded()) {
            if (settings.load()) {
                if (!((String) provider.get("config-version")).equals(settings.getConfigVersion())) {
                    getLogger().info("Конфиг был обновлен. Проверьте новые значения");
                    settings.save();
                }
                getLogger().info("Конфиг успешно загружен");
            } else {
                getLogger().warning("Не удалось загрузить конфиг");
                settings.loaded();
            }
        } else {
            getLogger().warning("Can't load settings from file, using default...");
        }
    }


    private void fixFolder() {
        File oldFolder = new File(getDataFolder().getParentFile(), "Antirelog");
        if (!oldFolder.exists()) {
            return;
        }


        try {

            File actualFolder = oldFolder.getCanonicalFile();
            //Check if folder name is Antirelog
            if (actualFolder.getName().equals("Antirelog")) {
                File oldConfig = new File(actualFolder, "config.yml");
                if (!oldConfig.exists()) {
                    deleteFolder(actualFolder.toPath());
                    return;
                }
                //save old config
                List<String> oldConfigLines = Files.readAllLines(oldConfig.toPath(), StandardCharsets.UTF_8);
                String firstLine = oldConfigLines.size() > 0 ? oldConfigLines.get(0) : null;
                //delete old folder
                deleteFolder(actualFolder.toPath());

                //create new folder if needed
                File newFolder = getDataFolder();
                if (!newFolder.exists()) {
                    newFolder.mkdir();
                }
                File oldConfigInNewFolder = new File(newFolder, "config.yml");

                if (firstLine != null && firstLine.startsWith("config-version")) {
                    if (oldConfigInNewFolder.exists()) {
                        //save old config
                        Files.move(oldConfigInNewFolder.toPath(), new File(oldConfigInNewFolder.getParentFile(),
                                "config.old." + System.nanoTime()).toPath());
                    }
                    //write old config from Antirelog folder to AntiRelog folder
                    Files.write(oldConfigInNewFolder.toPath(), oldConfigLines, StandardCharsets.UTF_8, StandardOpenOption.CREATE);
                    getLogger().log(Level.WARNING, "Old config.yml file from folder 'Antirelog' was moved to 'AntiRelog' folder");
                } else {
                    //Olny write old config to different file
                    Files.write(new File(oldConfigInNewFolder.getParentFile(), "config.old." + System.nanoTime()).toPath(),
                            oldConfigLines, StandardCharsets.UTF_8, StandardOpenOption.CREATE);
                    getLogger().log(Level.WARNING, "Old config.yml file from folder 'Antirelog' was moved to 'AntiRelog' folder with " +
                            "different name");
                }
            }
        } catch (IOException e) {
            getLogger().log(Level.WARNING, "Something going wrong while renaming folder Antirelog -> AntiRelog", e);
        }
    }

    private void deleteFolder(Path folder) throws IOException {
        try (Stream<Path> walk = Files.walk(folder)) {
            walk.sorted(Comparator.reverseOrder())
                    .map(Path::toFile)
                    .forEach(File::delete);
        }
    }

    public void reloadSettings() {
        settings.getConfigurationProvider().reloadFileFromDisk();
        if (settings.getConfigurationProvider().isFileSuccessfullyLoaded()) {
            settings.load();
        }
        getServer().getScheduler().cancelTasks(this);
        if (combatNpcManager != null) {
            combatNpcManager.reload();
        } else {
            enableCombatNpcs();
        }
        pvpManager.onPluginDisable();
        pvpManager.onPluginEnable();
        cooldownManager.clearAll();
        if (pvpBorderManager != null) {
            pvpBorderManager.clearAll();
        }
    }

    public boolean isProtocolLibEnabled() {
        return protocolLib;
    }

    public boolean isWorldguardEnabled() {
        return worldguard;
    }

    private void detectPlugins() {
        if (Bukkit.getPluginManager().isPluginEnabled("WorldGuard")) {
            WorldGuardWrapper.getInstance().registerEvents(this);
            Bukkit.getPluginManager().registerEvents(new WorldGuardListener(settings, pvpManager), this);
            pvpBorderManager = new PvpBorderManager(settings, pvpManager);
            Bukkit.getPluginManager().registerEvents(pvpBorderManager, this);
            worldguard = true;
        }
        protocolLib = Bukkit.getPluginManager().isPluginEnabled("ProtocolLib") && VersionUtils.isVersion(9);
    }

    public Settings getSettings() {
        return settings;
    }

    public PvPManager getPvpManager() {
        return pvpManager;
    }

    public PowerUpsManager getPowerUpsManager() {
        return pvpManager.getPowerUpsManager();
    }

    public BossbarManager getBossbarManager() {
        return pvpManager.getBossbarManager();
    }

    public CooldownManager getCooldownManager() {
        return cooldownManager;
    }

    private void enableCombatNpcs() {
        boolean tabPlaceholders = Bukkit.getBukkitVersion().startsWith("1.21.4-")
                && getServer().getPluginManager().isPluginEnabled("TAB");
        if (!settings.isCombatNpcEnabled() && !new File(getDataFolder(), "combat-sessions.yml").exists()
                && !tabPlaceholders) {
            return;
        }
        try {
            combatNpcManager = new CombatNpcManager(this);
            getServer().getPluginManager().registerEvents(combatNpcManager, this);
        } catch (Exception failure) {
            throw new IllegalStateException("Cannot initialize combat NPC sessions", failure);
        }
    }

    public CombatNpcManager getCombatNpcManager() {
        return combatNpcManager;
    }

    public CombatNpcDebug getCombatNpcDebug() {
        return combatNpcDebug;
    }
}
