package dev.npclife;

import net.citizensnpcs.api.npc.NPC;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;

/** Fight recorder: /npcx combat log on writes every decision of the selected NPCs to plugins/NPCLife/fightlogs/. */
final class CombatLog {
    private static final Map<Integer, PrintWriter> open = new HashMap<>();
    private static final Map<Integer, String> files = new HashMap<>();

    static String start(NPC npc) {
        stop(npc);
        File dir = new File(NPCLifePlugin.get().getDataFolder(), "fightlogs");
        dir.mkdirs();
        String name = "fight-" + npc.getName() + "-" + npc.getId() + "-" + new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date()) + ".log";
        try {
            PrintWriter w = new PrintWriter(new FileWriter(new File(dir, name), true), true);
            open.put(npc.getId(), w);
            files.put(npc.getId(), name);
            if (npc.hasTrait(LifeTrait.class)) {
                LifeTrait t = npc.getOrAddTrait(LifeTrait.class);
                w.println("# NPC " + npc.getName() + " #" + npc.getId() + " skill=" + t.skill() + " style=" + t.style() + " team=" + t.team()
                        + " ping-ms=" + Combat.cfg("ping-ms", 20));
            }
            return name;
        } catch (IOException ex) {
            NPCLifePlugin.get().getLogger().warning("Could not open fight log: " + ex);
            return null;
        }
    }

    static void stop(NPC npc) {
        PrintWriter w = open.remove(npc.getId());
        files.remove(npc.getId());
        if (w != null) w.close();
    }

    static void stopAll() {
        for (PrintWriter w : open.values()) w.close();
        open.clear();
        files.clear();
    }

    static void write(NPC npc, long tick, String line) {
        PrintWriter w = open.get(npc.getId());
        if (w != null) w.println(tick + " " + line);
    }
}
