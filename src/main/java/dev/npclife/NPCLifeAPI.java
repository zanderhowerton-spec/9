package dev.npclife;

import net.citizensnpcs.api.CitizensAPI;
import net.citizensnpcs.api.npc.NPC;
import org.bukkit.ChatColor;
import org.bukkit.entity.Entity;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * NPCLife's public API for other plugins (such as LifeTeams). Everything else in NPCLife is internal and can change
 * between versions; this class stays the same. Call it from the main server thread only.
 *
 * Team names are always lower case. A null team means "no team".
 */
public final class NPCLifeAPI {
    /** Goes up only when something here changes in a way other plugins need to know about. */
    public static final int API_VERSION = 1;

    private NPCLifeAPI() { }

    private static TeamManager tm() {
        NPCLifePlugin p = NPCLifePlugin.get();
        return p == null || !p.isEnabled() ? null : p.teams();
    }

    private static String lower(String s) { return s == null ? null : s.toLowerCase(Locale.ROOT); }

    /** True once NPCLife has started and its teams are loaded. */
    public static boolean isReady() { return tm() != null; }

    // ------------------------------------------------------------------ who is on which team

    /** The team of any entity: a real player (from teams.yml) or a Citizens NPC (from its NPCLife data). */
    public static String teamOf(Entity e) {
        TeamManager t = tm();
        return t == null || e == null ? null : lower(t.teamOf(e));
    }

    /** The team of a real player, online or not. */
    public static String teamOfPlayer(UUID player) {
        TeamManager t = tm();
        return t == null || player == null ? null : lower(t.teamOfPlayer(player));
    }

    /** True for any Citizens NPC (with or without NPCLife's data). */
    public static boolean isNpc(Entity e) {
        return e != null && (e.hasMetadata("NPC") || CitizensAPI.getNPCRegistry().isNPC(e));
    }

    // ------------------------------------------------------------------ teams

    public static boolean teamExists(String team) {
        TeamManager t = tm();
        return t != null && team != null && t.exists(team);
    }

    /** All team names (a copy). */
    public static Set<String> teams() {
        TeamManager t = tm();
        return t == null ? Set.of() : new LinkedHashSet<>(t.names());
    }

    /** Creates a team. False if it already exists. */
    public static boolean createTeam(String team) {
        TeamManager t = tm();
        return t != null && team != null && t.create(lower(team));
    }

    /** Deletes a team: its players leave it, NPCs in it lose their team, and its enemy links go. False if there was no such team. */
    public static boolean deleteTeam(String team) {
        TeamManager t = tm();
        return t != null && team != null && t.delete(lower(team));
    }

    /** The real players on a team (a copy). */
    public static Set<UUID> playersOf(String team) {
        TeamManager t = tm();
        return t == null || team == null ? Set.of() : new LinkedHashSet<>(t.playersOf(team));
    }

    /** Puts a real player on a team (and takes them off any other one). A null team takes them off their team. False if the team doesn't exist. */
    public static boolean setPlayerTeam(UUID player, String team) {
        TeamManager t = tm();
        if (t == null || player == null) return false;
        if (team == null) { t.removePlayer(player); return true; }
        if (!t.exists(team)) return false;
        t.addPlayer(player, lower(team));
        return true;
    }

    /** {total, spawned} NPCs on a team. */
    public static int[] npcCount(String team) {
        int total = 0, spawned = 0;
        if (tm() == null || team == null) return new int[]{0, 0};
        for (NPC n : CitizensAPI.getNPCRegistry()) {
            if (!n.hasTrait(LifeTrait.class) || !team.equalsIgnoreCase(n.getOrAddTrait(LifeTrait.class).team())) continue;
            total++;
            if (n.isSpawned()) spawned++;
        }
        return new int[]{total, spawned};
    }

    /** The names of the NPCs on a team. */
    public static List<String> npcNames(String team) {
        List<String> out = new ArrayList<>();
        if (tm() == null || team == null) return out;
        for (NPC n : CitizensAPI.getNPCRegistry())
            if (n.hasTrait(LifeTrait.class) && team.equalsIgnoreCase(n.getOrAddTrait(LifeTrait.class).team())) out.add(ChatColor.stripColor(n.getName()));
        return out;
    }

    // ------------------------------------------------------------------ enemies and leaders

    public static boolean areHostile(String teamA, String teamB) {
        TeamManager t = tm();
        return t != null && t.areHostile(teamA, teamB);
    }

    public static void setHostile(String teamA, String teamB, boolean hostile) {
        TeamManager t = tm();
        if (t != null && teamA != null && teamB != null) t.setHostile(teamA, teamB, hostile);
    }

    public static List<String> enemiesOf(String team) {
        TeamManager t = tm();
        return t == null || team == null ? List.of() : t.enemiesOf(team);
    }

    /** The leader NPCLife's armies follow for this team (a player or NPC id), or null. */
    public static UUID leaderOf(String team) {
        TeamManager t = tm();
        return t == null ? null : t.leaderOf(team);
    }
}
