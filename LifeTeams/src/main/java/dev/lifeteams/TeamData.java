package dev.lifeteams;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * What LifeTeams adds to NPCLife's teams: who owns each team, whether anyone can join it, and pending invites.
 * Membership itself is stored by NPCLife (teams.yml), so it's shared with every NPC.
 */
final class TeamData {
    static final class Info {
        UUID owner;
        boolean open;
        boolean playerMade;           // made with /teams create: removed automatically once nobody (no player, no NPC) is left in it
    }

    private final LifeTeamsPlugin plugin;
    private final Map<String, Info> info = new TreeMap<>();
    private final Map<UUID, Map<String, Long>> invites = new HashMap<>();

    TeamData(LifeTeamsPlugin plugin) { this.plugin = plugin; }

    private File file() { return new File(plugin.getDataFolder(), "data.yml"); }
    private static String k(String team) { return team.toLowerCase(Locale.ROOT); }

    void load() {
        info.clear();
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file());
        ConfigurationSection s = y.getConfigurationSection("teams");
        if (s != null) for (String t : s.getKeys(false)) {
            Info i = new Info();
            String o = s.getString(t + ".owner");
            try { i.owner = o == null ? null : UUID.fromString(o); } catch (IllegalArgumentException ex) { i.owner = null; }
            i.open = s.getBoolean(t + ".open");
            i.playerMade = s.getBoolean(t + ".player-made");
            info.put(k(t), i);
        }
        info.keySet().removeIf(t -> !Bridge.exists(t));                          // teams deleted in NPCLife meanwhile
    }

    void save() {
        info.keySet().removeIf(t -> !Bridge.exists(t));
        YamlConfiguration y = new YamlConfiguration();
        for (Map.Entry<String, Info> en : info.entrySet()) {
            Info i = en.getValue();
            if (i.owner == null && !i.open && !i.playerMade) continue;
            String p = "teams." + en.getKey();
            if (i.owner != null) y.set(p + ".owner", i.owner.toString());
            y.set(p + ".open", i.open);
            y.set(p + ".player-made", i.playerMade);
        }
        try { plugin.getDataFolder().mkdirs(); y.save(file()); }
        catch (IOException ex) { plugin.getLogger().warning("Could not save data.yml: " + ex.getMessage()); }
    }

    /** Read-only view; never null. */
    Info peek(String team) { Info i = team == null ? null : info.get(k(team)); return i == null ? new Info() : i; }

    /** For changes: creates the entry if needed. Call save() afterwards. */
    Info edit(String team) { return info.computeIfAbsent(k(team), x -> new Info()); }

    /** A brand-new team: nothing left over from an older team that had the same name. Call save() afterwards. */
    Info fresh(String team) {
        Info i = new Info();
        info.put(k(team), i);
        for (Map<String, Long> m : invites.values()) m.remove(k(team));
        return i;
    }

    /** Forgets teams that were deleted elsewhere (e.g. /npcx team delete), so a new team with that name starts clean. */
    void cleanup() {
        if (info.keySet().removeIf(t -> !Bridge.exists(t))) save();
        for (Map<String, Long> m : invites.values()) m.keySet().removeIf(t -> !Bridge.exists(t));
    }

    void forget(String team) {
        info.remove(k(team));
        for (Map<String, Long> m : invites.values()) m.remove(k(team));
        save();
    }

    boolean isOwner(UUID player, String team) { return team != null && player != null && player.equals(peek(team).owner); }

    // ------------------------------------------------------------------ invites (not saved: they expire anyway)

    void invite(UUID player, String team) {
        long ms = Math.max(1, plugin.getConfig().getLong("invite-minutes", 5)) * 60_000L;
        invites.computeIfAbsent(player, x -> new HashMap<>()).put(k(team), System.currentTimeMillis() + ms);
    }

    boolean hasInvite(UUID player, String team) {
        Map<String, Long> m = invites.get(player);
        if (m == null) return false;
        Long until = m.get(k(team));
        if (until == null) return false;
        if (until < System.currentTimeMillis()) { m.remove(k(team)); return false; }
        return true;
    }

    void clearInvite(UUID player, String team) {
        Map<String, Long> m = invites.get(player);
        if (m != null) m.remove(k(team));
    }
}
