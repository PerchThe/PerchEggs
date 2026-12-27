package me.perch;

import me.perch.listeners.EggListener;
import me.perch.listeners.SafariNetConverter;
import me.perch.manager.ConfigManager;
import me.perch.manager.EggManager;
import me.perch.util.EggCommand;
import org.bukkit.plugin.java.JavaPlugin;

public class Eggs extends JavaPlugin {

    private ConfigManager configManager;
    private EggManager eggManager;

    private void migrateLegacyDataFolder(String legacyName) {
        java.io.File oldDir = new java.io.File(getDataFolder().getParentFile(), legacyName);
        java.io.File newDir = getDataFolder();
        if (!oldDir.isDirectory()) return;
        if (!newDir.exists()) newDir.mkdirs();
        int copied = 0;
        try (java.util.stream.Stream<java.nio.file.Path> stream = java.nio.file.Files.walk(oldDir.toPath())) {
            for (java.nio.file.Path src : stream.toList()) {
                java.nio.file.Path rel = oldDir.toPath().relativize(src);
                if (rel.toString().isEmpty()) continue;
                String name = src.getFileName().toString().toLowerCase(java.util.Locale.ROOT);
                if (name.endsWith(".tar.gz") || name.endsWith(".zip")) continue;
                java.nio.file.Path dst = newDir.toPath().resolve(rel);
                if (java.nio.file.Files.isDirectory(src)) {
                    if (!java.nio.file.Files.exists(dst)) java.nio.file.Files.createDirectories(dst);
                } else if (!java.nio.file.Files.exists(dst)) {
                    if (dst.getParent() != null) java.nio.file.Files.createDirectories(dst.getParent());
                    java.nio.file.Files.copy(src, dst);
                    copied++;
                }
            }
        } catch (java.io.IOException e) {
            getLogger().warning("Failed migrating data from " + legacyName + ": " + e.getMessage());
        }
        if (copied > 0) {
            getLogger().info("Migrated " + copied + " file(s) from " + legacyName + " to " + getName() + ".");
        }
    }

    @Override
    public void onEnable() {
        migrateLegacyDataFolder("PerchEggs");
        saveDefaultConfig();

        this.configManager = new ConfigManager(this);
        this.eggManager = new EggManager(this);

        getServer().getPluginManager().registerEvents(new EggListener(this), this);
        getServer().getPluginManager().registerEvents(new SafariNetConverter(this), this);
        getCommand("percheggs").setExecutor(new EggCommand(this));
    }

    public ConfigManager getConfigManager() {
        return configManager;
    }

    public EggManager getEggManager() {
        return eggManager;
    }
}