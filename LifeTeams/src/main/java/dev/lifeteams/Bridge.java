package dev.lifeteams;

import dev.npclife.NPCLifeAPI;
import org.bukkit.entity.Entity;

import java.util.List;
import java.util.Set;
import java.util.UUID;

/** The only class that talks to NPCLife. Team names are lower case; null = no team. */
final class Bridge {
    private Bridge() { }

    static boolean ready() { return NPCLifeAPI.isReady(); }

    static String teamOf(Entity e) { return NPCLifeAPI.teamOf(e); }
    static String teamOfPlayer(UUID id) { return NPCLifeAPI.teamOfPlayer(id); }
    static boolean isNpc(Entity e) { return NPCLifeAPI.isNpc(e); }

    static boolean exists(String team) { return NPCLifeAPI.teamExists(team); }
    static Set<String> teams() { return NPCLifeAPI.teams(); }
    static boolean create(String team) { return NPCLifeAPI.createTeam(team); }
    static boolean delete(String team) { return NPCLifeAPI.deleteTeam(team); }

    static Set<UUID> players(String team) { return NPCLifeAPI.playersOf(team); }
    static boolean setTeam(UUID player, String team) { return NPCLifeAPI.setPlayerTeam(player, team); }

    /** {total, alive} */
    static int[] npcs(String team) { return NPCLifeAPI.npcCount(team); }
    static List<String> npcNames(String team) { return NPCLifeAPI.npcNames(team); }

    static List<String> enemies(String team) { return NPCLifeAPI.enemiesOf(team); }
    static void setHostile(String a, String b, boolean on) { NPCLifeAPI.setHostile(a, b, on); }
}
