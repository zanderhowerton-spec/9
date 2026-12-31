package dev.npclife;

import net.citizensnpcs.api.CitizensAPI;
import net.citizensnpcs.api.npc.NPC;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.stream.Stream;

/**
 * Keeps everything across plugin updates:
 * - on a new version, copies every NPCLife file (kits, teams, routes, saved armies, names/skins, config...) to backups/<old version>/
 * - adds new config settings to config.yml without touching the values (or comments) already there
 * - keeps its own copy of every NPC's NPCLife data (army-backup.yml): if Citizens ever loads an NPC without it, it is put back
 * - asks Citizens to save its NPCs every few minutes and when the server stops
 */
final class DataSafety {
    private final NPCLifePlugin plugin;
    private BukkitTask task;
    private boolean started;

    DataSafety(NPCLifePlugin plugin) { this.plugin = plugin; }

    private File dir() { return plugin.getDataFolder(); }
    private File backupFile() { return new File(dir(), "army-backup.yml"); }

    /** Call first thing in onEnable (before anything reads the config). */
    void beforeLoad() {
        dir().mkdirs();
        File verFile = new File(dir(), "data-version.txt");
        String now = plugin.getDescription().getVersion();
        String was = null;
        try { if (verFile.exists()) was = Files.readString(verFile.toPath()).trim(); } catch (IOException ignored) { }
        boolean hasData = new File(dir(), "config.yml").exists();
        if (hasData && !now.equals(was)) backupFiles(was == null ? "before-" + now : was);
        try { Files.writeString(verFile.toPath(), now); } catch (IOException ignored) { }
        plugin.saveDefaultConfig();
        mergeConfig();
    }

    private void backupFiles(String label) {
        String stamp = new SimpleDateFormat("yyyy-MM-dd_HH-mm").format(new Date());
        Path to = dir().toPath().resolve("backups").resolve(label.replaceAll("[^A-Za-z0-9._-]", "_") + "_" + stamp);
        Path from = dir().toPath();
        try (Stream<Path> walk = Files.walk(from)) {
            walk.filter(Files::isRegularFile).forEach(f -> {
                Path rel = from.relativize(f);
                String top = rel.getName(0).toString();
                if (top.equals("backups") || top.equals("fightlogs")) return;
                try {
                    Path target = to.resolve(rel);
                    Files.createDirectories(target.getParent());
                    Files.copy(f, target, StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException ex) { plugin.getLogger().warning("Backup: could not copy " + rel + ": " + ex.getMessage()); }
            });
            plugin.getLogger().info("New NPCLife version: your data was backed up to " + dir().toPath().relativize(to));
        } catch (IOException ex) { plugin.getLogger().warning("Could not back up the data folder: " + ex); }
    }

    /** New settings from the new version are added; everything already in config.yml stays exactly as it is. */
    private void mergeConfig() {
        try (var in = plugin.getResource("config.yml")) {
            if (in == null) return;
            YamlConfiguration def = YamlConfiguration.loadConfiguration(new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8));
            YamlConfiguration cur = YamlConfiguration.loadConfiguration(new File(dir(), "config.yml"));
            boolean one = cur.isSet("combat.chamber") && !cur.isSet("combat.torture-chamber");   // up to 0.9.30 one setting stood for both chambers
            int added = 0;
            for (String k : def.getKeys(true)) {
                if (def.isConfigurationSection(k) || cur.isSet(k)) continue;
                cur.set(k, def.get(k));
                cur.setComments(k, def.getComments(k));
                cur.setInlineComments(k, def.getInlineComments(k));
                added++;
            }
            if (one) for (String k : new String[]{"", "-chance"}) if (cur.isSet("combat.chamber" + k)) cur.set("combat.torture-chamber" + k, cur.get("combat.chamber" + k));
            if (added > 0) {
                cur.save(new File(dir(), "config.yml"));
                plugin.reloadConfig();
                plugin.getLogger().info("Added " + added + " new setting(s) to config.yml (your own values were kept).");
            }
        } catch (Exception ex) { plugin.getLogger().warning("Could not update config.yml with new settings: " + ex); }
    }

    /** Call once the trait is registered. Restores lost NPCLife data and starts the periodic saves. */
    void start() {
        started = true;
        Bukkit.getScheduler().runTaskLater(plugin, this::restore, 60L);          // after Citizens has loaded its NPCs
        long every = 20L * 60 * Math.max(1, plugin.getConfig().getLong("autosave-minutes", 5));
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::saveAll, every, every);
    }

    void stop() {
        if (task != null) task.cancel();
        if (started) saveAll();                                                 // not if NPCLife never got going (e.g. Citizens missing)
    }

    /** Writes the backup copy of every NPC's NPCLife data and asks Citizens to save. */
    void saveAll() {
        YamlConfiguration y = new YamlConfiguration();
        int n = 0;
        try {
            for (NPC npc : CitizensAPI.getNPCRegistry()) {
                if (!npc.hasTrait(LifeTrait.class)) continue;
                String k = "npcs." + npc.getUniqueId();
                y.set(k + ".id", npc.getId());
                y.set(k + ".name", npc.getName());
                y.set(k + ".state", npc.getOrAddTrait(LifeTrait.class).exportState());
                n++;
            }
            if (n > 0 || !backupFile().exists()) y.save(backupFile());
        } catch (Exception ex) { plugin.getLogger().warning("Could not write army-backup.yml: " + ex); }
        try { CitizensAPI.getNPCRegistry().saveToStore(); } catch (Throwable ignored) { /* Citizens saves on its own too */ }
    }

    /** Any NPC that Citizens loaded without its NPCLife data gets it back from army-backup.yml. */
    private void restore() {
        if (!backupFile().exists()) { saveAll(); return; }
        YamlConfiguration y = YamlConfiguration.loadConfiguration(backupFile());
        if (!y.isConfigurationSection("npcs")) return;
        int fixed = 0;
        for (String uuid : y.getConfigurationSection("npcs").getKeys(false)) {
            NPC npc = null;
            try { npc = CitizensAPI.getNPCRegistry().getByUniqueIdGlobal(java.util.UUID.fromString(uuid)); } catch (Throwable ignored) { }
            if (npc == null) npc = CitizensAPI.getNPCRegistry().getById(y.getInt("npcs." + uuid + ".id", -1));
            if (npc == null || npc.hasTrait(LifeTrait.class)) continue;
            LifeTrait t = npc.getOrAddTrait(LifeTrait.class);
            t.importState(y.getString("npcs." + uuid + ".state", ""));
            if (npc.isSpawned() && t.kit() != null && plugin.kits().get(t.kit()) != null) KitManager.apply(npc, plugin.kits().get(t.kit()));
            fixed++;
        }
        if (fixed > 0) plugin.getLogger().info("Restored NPCLife data (team, kit, skill, army...) for " + fixed + " NPC(s) from army-backup.yml.");
        saveAll();
    }
}
