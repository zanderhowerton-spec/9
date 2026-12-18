package dev.lifeteams;

import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * LifeTeams: teams for players and NPCLife NPCs. The teams themselves live in NPCLife (one shared list), so a player who
 * joins team "red" here is on the same side as every NPC NPCLife put in "red". On top of that this plugin stops
 * teammates from hurting each other, and gives every player commands to make, join and run teams.
 */
public final class LifeTeamsPlugin extends JavaPlugin {
    private TeamData data;
    private Protection protection;

    @Override
    public void onEnable() {
        org.bukkit.plugin.Plugin npcLife = getServer().getPluginManager().getPlugin("NPCLife");
        if (npcLife == null || !npcLife.isEnabled()) {
            getLogger().severe("NPCLife isn't running, so LifeTeams can't work. Check the console above for NPCLife's (or Citizens') own error.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        try {
            Class.forName("dev.npclife.NPCLifeAPI", false, getClassLoader());
        } catch (ClassNotFoundException | LinkageError ex) {
            getLogger().severe("LifeTeams needs NPCLife 0.9.25 or newer (yours has no API for other plugins). Update NPCLife, then restart.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        if (!Bridge.ready()) {
            getLogger().severe("NPCLife isn't running, so LifeTeams can't work. Check the console for NPCLife's own errors.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        saveDefaultConfig();
        data = new TeamData(this);
        data.load();
        getServer().getScheduler().runTaskTimer(this, data::cleanup, 200L, 200L);   // every 10 s
        protection = new Protection(this);
        getServer().getPluginManager().registerEvents(protection, this);
        TeamsCommand cmd = new TeamsCommand(this);
        PluginCommand pc = getCommand("teams");
        if (pc != null) { pc.setExecutor(cmd); pc.setTabCompleter(cmd); }
        getLogger().info("Teammates (players and NPCs) can't hurt each other now. " + Bridge.teams().size() + " team(s) loaded from NPCLife.");
    }

    @Override
    public void onDisable() {
        if (data != null) data.save();
    }

    TeamData data() { return data; }
    Protection protection() { return protection; }

    void reload() {
        reloadConfig();
        data.load();
    }
}
