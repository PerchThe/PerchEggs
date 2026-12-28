package me.perch.manager;

import me.perch.Eggs;
import me.perch.util.ColorUtil;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Registry;
import org.bukkit.Sound;
import org.bukkit.configuration.ConfigurationSection;

import java.util.List;
import java.util.Locale;

public class ConfigManager {

    private final Eggs plugin;
    private Material eggMaterial;
    private String eggNameRaw;
    private List<String> eggLoreTemplate;

    private String filledEggNameFormat;
    private String filledEggHeaderFormat;
    private String filledEggStatFormat;
    private String filledEggDefaultColor;
    private int safariNetSingleUseUses;
    private int safariNetReusableUses;

    public ConfigManager(Eggs plugin) {
        this.plugin = plugin;
        load();
    }

    public void load() {
        plugin.reloadConfig();
        this.eggMaterial = Material.valueOf(plugin.getConfig().getString("items.empty-egg.material", "EGG"));
        this.eggNameRaw = plugin.getConfig().getString("items.empty-egg.name", "<yellow>Mob Egg");
        this.eggLoreTemplate = plugin.getConfig().getStringList("items.empty-egg.lore");

        this.filledEggNameFormat = plugin.getConfig().getString("items.filled-egg.name-format", "<yellow>Mob Egg: <reset><name>");
        this.filledEggHeaderFormat = plugin.getConfig().getString("items.filled-egg.header-format", "<gray>Contains: <name>");
        this.filledEggStatFormat = plugin.getConfig().getString("items.filled-egg.stat-format", "<white>%label%: %value%");
        this.filledEggDefaultColor = plugin.getConfig().getString("items.filled-egg.default-stat-color", "<#FFFF3A>");
        this.safariNetSingleUseUses = Math.max(1, plugin.getConfig().getInt("safarinet-conversion.single-use-uses", 1));
        this.safariNetReusableUses = Math.max(1, plugin.getConfig().getInt("safarinet-conversion.reusable-uses", 20));
    }

    public int getSafariNetSingleUseUses() { return safariNetSingleUseUses; }
    public int getSafariNetReusableUses() { return safariNetReusableUses; }

    public String getEggNameRaw() { return eggNameRaw; }
    public Component getEggName() { return parse(eggNameRaw); }

    public String getFilledEggNameFormat() { return filledEggNameFormat; }
    public String getFilledEggHeaderFormat() { return filledEggHeaderFormat; }
    public String getFilledEggStatFormat() { return filledEggStatFormat; }
    public String getFilledEggDefaultColor() { return filledEggDefaultColor; }

    public Component parse(String text) {
        return ColorUtil.parse(text);
    }

    public Material getEggMaterial() { return eggMaterial; }
    public List<String> getEggLoreTemplate() { return eggLoreTemplate; }

    public Component getMessage(String path) {
        String prefix = plugin.getConfig().getString("messages.prefix", "");
        String msg = plugin.getConfig().getString(path, "Message not found");
        return parse(prefix + msg);
    }

    public List<String> getBlacklist() { return plugin.getConfig().getStringList("blacklist"); }

    private Sound resolveSound(String rawName) {
        if (rawName == null || rawName.isBlank()) return null;
        String lower = rawName.trim().toLowerCase(Locale.ROOT);
        NamespacedKey key = NamespacedKey.fromString(lower);
        if (key != null) {
            Sound s = Registry.SOUNDS.get(key);
            if (s != null) return s;
        }
        Sound dotted = Registry.SOUNDS.get(NamespacedKey.minecraft(lower.replace('_', '.')));
        if (dotted != null) return dotted;
        for (Sound s : Registry.SOUNDS) {
            if (s.getKey().getKey().replace('.', '_').equalsIgnoreCase(lower)) {
                return s;
            }
        }
        return null;
    }

    public SoundData getSound(String type) {
        String path = "sounds." + type;

        if (plugin.getConfig().isConfigurationSection(path)) {
            ConfigurationSection section = plugin.getConfig().getConfigurationSection(path);
            String soundName = section.getString("sound");
            double volume = section.getDouble("volume", 1.0);
            double pitch = section.getDouble("pitch", 1.0);

            Sound sound = resolveSound(soundName);
            return sound != null ? new SoundData(sound, (float) volume, (float) pitch) : null;
        } else {
            String name = plugin.getConfig().getString(path);
            Sound sound = resolveSound(name);
            return sound != null ? new SoundData(sound, 1.0f, 1.0f) : null;
        }
    }

    public Particle getParticle(String type) {
        String name = plugin.getConfig().getString("particles." + type);
        if (name == null) return null;
        if (name.equalsIgnoreCase("VILLAGER_HAPPY")) name = "HAPPY_VILLAGER";
        try { return Particle.valueOf(name.toUpperCase(Locale.ROOT)); } catch (IllegalArgumentException e) { return null; }
    }

    public record SoundData(Sound sound, float volume, float pitch) {}
}