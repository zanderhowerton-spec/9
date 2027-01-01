package dev.npclife;

import com.destroystokyo.paper.event.server.AsyncTabCompleteEvent;
import net.citizensnpcs.api.CitizensAPI;
import net.citizensnpcs.api.npc.NPC;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Suggestions for every command while you type it: what can come next, every setting, every value - each with a line that says what it
 * does (hold the mouse over it). It all comes from commands.txt.
 */
final class Autofill implements Listener {
    private final NPCLifePlugin plugin;
    private final Manual manual;
    private final ArmyCommand army;

    Autofill(NPCLifePlugin plugin, Manual manual, ArmyCommand army) { this.plugin = plugin; this.manual = manual; this.army = army; Bukkit.getPluginManager().registerEvents(this, plugin); }

    /** With explanations: only Paper's own event can carry those. */
    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onTab(AsyncTabCompleteEvent e) {
        if (!e.isCommand() && !e.getBuffer().startsWith("/")) return;
        String b = e.getBuffer().startsWith("/") ? e.getBuffer().substring(1) : e.getBuffer();
        int sp = b.indexOf(' ');
        if (sp < 0) return;
        String cmd = b.substring(0, sp).toLowerCase(Locale.ROOT);
        if (cmd.startsWith("npclife:")) cmd = cmd.substring(8);
        if (!List.of("npclife", "npcx", "nlife").contains(cmd) || !e.getSender().hasPermission("npclife.use") || manual.empty()) return;
        String[] a = b.substring(sp + 1).split(" ", -1);
        Map<String, String> got;
        try { got = Bukkit.isPrimaryThread() ? complete(e.getSender(), a) : Bukkit.getScheduler().callSyncMethod(plugin, () -> complete(e.getSender(), a)).get(2, TimeUnit.SECONDS); }
        catch (Exception ex) { return; }                                             // (the server is stopping, say) then the plain way
        List<AsyncTabCompleteEvent.Completion> out = new ArrayList<>();
        for (Map.Entry<String, String> x : got.entrySet()) out.add(AsyncTabCompleteEvent.Completion.completion(x.getKey(), x.getValue().isEmpty() ? null : Component.text(x.getValue(), NamedTextColor.GRAY)));
        e.completions(out);
        e.setHandled(true);
    }

    // ------------------------------------------------------------------ what can come next
    /** a = the words after /npcx; the last one is the one being typed (it may be empty). Suggestion -> what it does. */
    Map<String, String> complete(CommandSender s, String[] a) {
        Map<String, String> out = new LinkedHashMap<>();
        if (a.length > 1 && List.of("help", "?", "commands").contains(a[0].toLowerCase(Locale.ROOT))) { helpOn(s, Arrays.copyOfRange(a, 1, a.length), out); return out; }
        for (boolean strict : new boolean[]{true, false}) {                           // first only what fits exactly; if nothing does (a team that isn't there yet), names and values of your own count as well
            for (Manual.Form f : manual.forms) walk(new Ask(s, f, a, strict, out), 0, 0, new HashSet<>(), false);
            if (!out.isEmpty()) break;
        }
        String typed = a[a.length - 1].toLowerCase(Locale.ROOT);
        out.keySet().removeIf(x -> !x.toLowerCase(Locale.ROOT).startsWith(typed));
        return out;
    }

    /** /npcx help army pat.. : the words of the commands themselves. */
    private void helpOn(CommandSender s, String[] a, Map<String, String> out) {
        next:
        for (Manual.Form f : manual.forms) {
            if (a.length > f.fixed) continue;
            for (int i = 0; i < a.length - 1; i++) { final String t = a[i]; if (f.slots.get(i).alts().get(0).words().stream().noneMatch(w -> w.equalsIgnoreCase(t))) continue next; }
            String w = f.slots.get(a.length - 1).alts().get(0).words().get(0);
            if (w.toLowerCase(Locale.ROOT).startsWith(a[a.length - 1].toLowerCase(Locale.ROOT))) put(new Ask(s, f, a, true, out), w, a.length == f.fixed ? f.why : about(f, a.length - 1));
        }
    }

    private record Ask(CommandSender s, Manual.Form f, String[] a, boolean strict, Map<String, String> out) { int last() { return a.length - 1; } }

    private void walk(Ask q, int slot, int i, Set<String> used, boolean rest) {
        Manual.Form f = q.f;
        if (i >= q.last()) { suggest(q, slot, used); return; }
        String t = q.a[i];
        if (slot >= f.fixed) {
            int eq = t.indexOf('=');
            if (eq > 0) {
                String k = t.substring(0, eq).toLowerCase(Locale.ROOT);
                if (f.settings.stream().anyMatch(x -> x.key().equals(k)) || (f.who && (k.equals("team") || k.equals("army"))) || !q.strict) { Set<String> u = new HashSet<>(used); u.add(k + "="); walk(q, slot, i + 1, u, rest); }
                return;
            }
            for (Manual.Alt x : f.flags) if (is(q, x, t)) { Set<String> u = new HashSet<>(used); u.add(t.toLowerCase(Locale.ROOT)); if (x.kind() == Manual.Kind.LIST) u.add("@" + x.list()); walk(q, slot, i + 1, u, rest); return; }
            if (f.who && (t.equalsIgnoreCase("all") || t.equalsIgnoreCase("selected")) && !(slot < f.slots.size() && f.slots.get(slot).alts().stream().anyMatch(x -> x.words().contains(t.toLowerCase(Locale.ROOT))))) { Set<String> u = new HashSet<>(used); u.add("who"); walk(q, slot, i + 1, u, rest); return; }
        }
        if (slot < f.slots.size()) {
            Manual.Slot sl = f.slots.get(slot);
            for (Manual.Alt x : sl.alts()) {
                if (x.kind() == Manual.Kind.PLACE) {
                    if (!number(t)) continue;
                    int n = 1;
                    while (n < 3 && i + n < q.last() && number(q.a[i + n])) n++;
                    if (n < 3) { if (i + n == q.last()) place(q, n); return; }        // y or z is still to come
                    walk(q, slot + 1, i + 3, used, rest);
                    return;
                }
                if (is(q, x, t)) { walk(q, slot + 1, i + 1, used, rest || x.rest()); return; }
            }
            if (sl.optional()) { walk(q, slot + 1, i, used, rest); return; }
            if (slot < f.fixed || q.strict) return;
            walk(q, slot + 1, i + 1, used, rest || sl.alts().stream().anyMatch(Manual.Alt::rest));
            return;
        }
        if (rest || !q.strict) walk(q, slot, i + 1, used, rest);                     // one more word of a text
    }

    private boolean is(Ask q, Manual.Alt x, String t) {
        return switch (x.kind()) {
            case WORDS -> x.words().stream().anyMatch(w -> w.equalsIgnoreCase(t));
            case NUMBER -> number(t.replace("%", "")) || x.words().stream().anyMatch(w -> w.equalsIgnoreCase(t));
            case TEXT -> true;
            case LIST -> list(q.s, x.list()).keySet().stream().anyMatch(w -> w.equalsIgnoreCase(t)) || (x.list().equals("npc") && number(t)) || (x.list().equals("kits") && t.contains(":"));
            case PLACE -> number(t);
        };
    }

    private static boolean number(String t) { try { Double.parseDouble(t); return true; } catch (NumberFormatException ex) { return false; } }

    private void suggest(Ask q, int slot, Set<String> used) {
        Manual.Form f = q.f;
        String t = q.a[q.last()];
        int eq = t.indexOf('=');
        if (slot >= f.fixed && eq > 0) { values(q, t.substring(0, eq).toLowerCase(Locale.ROOT), t.substring(eq + 1)); return; }
        boolean done = true;
        for (int k = slot; k < f.slots.size(); k++) {
            Manual.Slot sl = f.slots.get(k);
            for (Manual.Alt x : sl.alts()) {
                if (k < f.fixed) { put(q, x.words().get(0), k == f.fixed - 1 ? f.why : about(f, k)); continue; }   // (only its first name: the others work too)
                offer(q, x, "", x.why());
            }
            if (!sl.optional()) { done = false; break; }
        }
        if (!done) return;
        for (Manual.Alt x : f.flags) if (x.kind() != Manual.Kind.LIST || !used.contains("@" + x.list())) for (Map.Entry<String, String> e : words(q.s, x).entrySet()) if (!used.contains(e.getKey().toLowerCase(Locale.ROOT))) put(q, e.getKey(), x.why());
        for (Manual.Setting x : f.settings) if (!used.contains(x.key() + "=")) put(q, x.key() + "=", x.why() + examples(x));
        if (f.who && !used.contains("who") && !used.contains("team=") && !used.contains("army=")) {
            put(q, "all", "every soldier there is");
            put(q, "selected", "the ones you've selected (the same as nothing)");
            put(q, "team=", "everybody in that team");
            put(q, "army=", "everybody in that army");
        }
    }

    private static String examples(Manual.Setting x) {
        List<String> ex = new ArrayList<>();
        for (Manual.Alt v : x.values()) ex.addAll(v.words());
        return ex.isEmpty() ? "" : ": " + String.join(", ", ex.size() > 9 ? ex.subList(0, 9) : ex) + (ex.size() > 9 ? " ..." : "");
    }

    /** What can stand behind "radius=". */
    private void values(Ask q, String key, String typed) {
        if (q.f.who && !q.f.settings.stream().anyMatch(x -> x.key().equals(key))) {
            if (key.equals("team")) for (String n : plugin.teams().names()) put(q, "team=" + n, "everybody in that team");
            if (key.equals("army")) for (String n : army.armyNames()) put(q, "army=" + n, "everybody in that army");
            return;
        }
        for (Manual.Setting x : q.f.settings) {
            if (!x.key().equals(key)) continue;
            String before = x.several() && typed.contains(",") ? typed.substring(0, typed.lastIndexOf(',') + 1) : "";
            Set<String> has = new HashSet<>(Arrays.asList(before.toLowerCase(Locale.ROOT).split(",")));
            for (Manual.Alt v : x.values()) for (String w : words(q.s, v).keySet()) if (!has.contains(w.toLowerCase(Locale.ROOT))) put(q, key + "=" + before + w, x.why());
        }
    }

    private void offer(Ask q, Manual.Alt x, String before, String why) {
        if (x.kind() == Manual.Kind.PLACE) { place(q, 0); return; }
        for (Map.Entry<String, String> e : words(q.s, x).entrySet()) put(q, before + e.getKey(), e.getValue().isEmpty() ? why : e.getValue());
    }

    /** x, y or z: of the block you look at, or else of where you stand. */
    private void place(Ask q, int which) {
        if (!(q.s instanceof Player p)) return;
        Block b = p.getTargetBlockExact(60);
        Location l = b != null ? b.getLocation().add(0, 1, 0) : p.getLocation();
        String near = b != null ? " of the block you look at" : " of where you stand";
        put(q, String.valueOf(which == 0 ? l.getBlockX() : which == 1 ? l.getBlockY() : l.getBlockZ()), which == 0 ? "x y z of a place: x" + near : which == 1 ? "y (height)" + near : "z" + near);
    }

    private String about(Manual.Form f, int k) { StringBuilder b = new StringBuilder(); for (int i = 0; i <= k; i++) b.append(i > 0 ? " " : "").append(f.slots.get(i).alts().get(0).words().get(0)); return manual.about.getOrDefault(b.toString(), ""); }

    private static void put(Ask q, String what, String why) { String old = q.out.get(what); if (old == null || (old.isEmpty() && !why.isEmpty())) q.out.put(what, why); }

    private Map<String, String> words(CommandSender s, Manual.Alt x) {
        if (x.kind() == Manual.Kind.LIST) return list(s, x.list());
        Map<String, String> o = new LinkedHashMap<>();
        for (String w : x.words()) o.put(w, "");
        return o;
    }

    // ------------------------------------------------------------------ lists of what there is right now
    private Map<String, String> list(CommandSender s, String name) {
        Map<String, String> o = new LinkedHashMap<>();
        switch (name) {
            case "player" -> { for (Player p : Bukkit.getOnlinePlayers()) o.put(p.getName(), ""); }
            case "team" -> { for (String t : plugin.teams().names()) o.put(t, ""); }
            case "group" -> { for (String t : plugin.teams().names()) o.put(t, ""); for (String t : army.armyNames()) o.putIfAbsent(t, ""); }
            case "enemy" -> { for (String t : plugin.teams().names()) o.put(t, ""); for (String t : army.armyNames()) o.putIfAbsent(t, ""); for (Player p : Bukkit.getOnlinePlayers()) o.putIfAbsent(p.getName(), ""); }
            case "npc" -> {                                                          // the nearest ones, with their names
                Location at = s instanceof Player p ? p.getLocation() : null;
                List<NPC> ns = new ArrayList<>();
                for (NPC n : CitizensAPI.getNPCRegistry()) if (n.isSpawned() && (at == null || n.getEntity().getWorld() == at.getWorld())) ns.add(n);
                if (at != null) ns.sort(java.util.Comparator.comparingDouble(n -> n.getEntity().getLocation().distanceSquared(at)));
                for (NPC n : ns.subList(0, Math.min(25, ns.size()))) o.put(String.valueOf(n.getId()), org.bukkit.ChatColor.stripColor(n.getName()) + (at == null ? "" : ", " + (int) n.getEntity().getLocation().distance(at) + " blocks away"));
            }
            case "kit", "kits" -> { for (String k : plugin.kits().names()) o.put(k, ""); }
            case "route" -> { for (String k : plugin.march().routeNames()) o.put(k, ""); }
            case "save" -> { for (String k : army.saveNames()) o.put(k, ""); }
            case "scene" -> { for (String k : plugin.scenes().names()) o.put(k, ""); }
            case "sequence" -> { for (String k : plugin.sequences().names()) o.put(k, ""); }
            case "personality" -> { for (String k : plugin.personalities().names()) o.put(k, ""); }
            case "color" -> { for (String k : Paint.names()) o.put(k, ""); }
            case "action" -> { for (ActionType t : ActionType.values()) o.put(t.name().toLowerCase(Locale.ROOT), ""); }
            case "item" -> { for (Material m : Material.values()) if (!m.isLegacy() && m.isItem() && !m.isAir()) o.put(m.name().toLowerCase(Locale.ROOT), ""); }
            default -> { }
        }
        return o;
    }
}
