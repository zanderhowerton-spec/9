package dev.npclife;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.CommandSender;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** commands.txt: every command with everything that can stand in it. What Autofill suggests and what /npcx help shows both come from there. */
final class Manual {
    enum Kind { WORDS, LIST, NUMBER, TEXT, PLACE }

    /** One thing that can stand in a place: words, a list of what there is, a number, your own words, x y z. */
    record Alt(Kind kind, List<String> words, String list, boolean rest, String why) { }
    record Slot(boolean optional, List<Alt> alts) { }
    record Setting(String key, List<Alt> values, boolean several, String why) { }

    static final class Form {
        String section, why;
        int fixed;                                                                  // so many of the slots are the words of the command itself
        final List<Slot> slots = new ArrayList<>();
        final List<Setting> settings = new ArrayList<>();
        final List<Alt> flags = new ArrayList<>();
        boolean who;

        /** The words of the command: "army patrol stop". */
        String name() { StringBuilder b = new StringBuilder(); for (int i = 0; i < fixed; i++) b.append(i > 0 ? " " : "").append(slots.get(i).alts.get(0).words.get(0)); return b.toString(); }
    }

    final List<Form> forms = new ArrayList<>();
    final List<String> sections = new ArrayList<>();
    private final Map<String, List<Setting>> groups = new HashMap<>();
    final Map<String, String> about = new HashMap<>();                              // "army kit" -> what that's all about

    Manual(NPCLifePlugin plugin) {
        try (InputStream in = plugin.getResource("commands.txt")) {
            if (in == null) return;
            read(new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8)));
        } catch (IOException | RuntimeException ex) { plugin.getLogger().log(java.util.logging.Level.WARNING, "commands.txt", ex); }
    }

    // ------------------------------------------------------------------ reading it
    private static final Pattern TOKEN = Pattern.compile("\"[^\"]*\"(?:\\.\\.\\.)?|\\S+");

    private void read(BufferedReader in) throws IOException {
        List<Form> now = List.of();
        List<Setting> group = null;
        String section = "", line;
        while ((line = in.readLine()) != null) {
            if (line.isBlank() || line.startsWith("#")) continue;
            if (line.startsWith("== ")) { section = line.substring(3).trim(); sections.add(section); now = List.of(); group = null; continue; }
            if (line.startsWith("about ")) { String[] p = split(line.substring(6), " | "); about.put(p[0], p[1]); continue; }
            if (line.startsWith("def ")) { groups.put(line.substring(4).trim(), group = new ArrayList<>()); now = List.of(); continue; }
            if (!Character.isWhitespace(line.charAt(0))) { group = null; now = command(line, section); forms.addAll(now); continue; }
            String t = line.trim();
            if (t.startsWith("- ")) { Setting s = setting(t.substring(2)); if (group != null) group.add(s); else for (Form f : now) f.settings.add(s); }
            else if (t.startsWith("+ ")) { String[] p = split(t.substring(2), " | "); for (Alt a : alts(p[0], p[1])) for (Form f : now) f.flags.add(a); }
            else if (t.startsWith(">")) {
                boolean opt = t.startsWith(">?");
                List<Alt> alts = new ArrayList<>();
                for (String part : t.substring(opt ? 2 : 1).split(" ; ")) { String[] p = split(part, " : "); alts.addAll(alts(p[0], p[1])); }
                for (Form f : now) f.slots.add(new Slot(opt, alts));
            } else if (t.equals("@who")) for (Form f : now) f.who = true;
            else if (t.startsWith("@")) for (Form f : now) f.settings.addAll(groups.getOrDefault(t.substring(1), List.of()));
        }
    }

    private static String[] split(String s, String at) { int i = s.indexOf(at); return i < 0 ? new String[]{s.trim(), ""} : new String[]{s.substring(0, i).trim(), s.substring(i + at.length()).trim()}; }

    /** "surround/follow size" are two commands, "patrol/guard" one with two names: two if both are commands of their own. */
    private List<Form> command(String line, String section) {
        String[] p = split(line, " | ");
        List<List<String>> heads = new ArrayList<>(List.of(new ArrayList<>()));
        for (String w : p[0].split("\\s+")) {
            if (w.equals("surround/follow")) { List<List<String>> two = new ArrayList<>(); for (List<String> h : heads) for (String x : w.split("/")) { List<String> n = new ArrayList<>(h); n.add(x); two.add(n); } heads = two; }
            else for (List<String> h : heads) h.add(w);
        }
        List<Form> out = new ArrayList<>();
        for (List<String> h : heads) {
            Form f = new Form();
            f.section = section; f.why = p[1];
            boolean fixed = true;
            for (int i = 0; i < h.size(); i++) {
                String w = h.get(i);
                if (w.startsWith("@")) { fixed = false; f.slots.add(new Slot(false, alts(w, f.why))); continue; }
                f.slots.add(new Slot(false, List.of(new Alt(Kind.WORDS, List.of(w.split("/")), null, false, f.why))));
                if (fixed) f.fixed++;
            }
            out.add(f);
        }
        return out;
    }

    private static Setting setting(String s) {
        String[] p = split(s, " | ");
        int eq = p[0].indexOf('=');
        String key = p[0].substring(0, eq), v = p[0].substring(eq + 1);
        boolean several = v.startsWith("*");
        return new Setting(key, alts(several ? v.substring(1) : v, p[1]), several, p[1]);
    }

    private static List<Alt> alts(String words, String why) {
        List<Alt> out = new ArrayList<>();
        List<String> plain = new ArrayList<>(), text = new ArrayList<>();
        boolean number = false, rest = false;
        Matcher m = TOKEN.matcher(words);
        while (m.find()) {
            String w = m.group();
            if (w.startsWith("\"")) { rest |= w.endsWith("..."); text.add(w.substring(1, w.lastIndexOf('"'))); }
            else if (w.equals("@xyz")) out.add(new Alt(Kind.PLACE, List.of(), null, false, why));
            else if (w.startsWith("@")) out.add(new Alt(Kind.LIST, List.of(), w.substring(1), false, why));
            else if (w.startsWith("#")) { number = true; plain.add(w.substring(1)); }
            else plain.add(w);
        }
        if (!plain.isEmpty()) out.add(0, new Alt(number ? Kind.NUMBER : Kind.WORDS, List.copyOf(plain), null, false, why));
        if (!text.isEmpty()) out.add(new Alt(Kind.TEXT, List.copyOf(text), null, rest, why));
        return out;
    }

    // ------------------------------------------------------------------ /npcx help
    private static final Map<String, String> SHOWN = Map.ofEntries(Map.entry("player", "<player>"), Map.entry("team", "<team>"), Map.entry("group", "<team|army>"), Map.entry("enemy", "<team|army|player>"), Map.entry("npc", "<npc id>"),
            Map.entry("kit", "<kit>"), Map.entry("kits", "<kit>"), Map.entry("route", "<route>"), Map.entry("save", "<saved army>"), Map.entry("scene", "<scene>"), Map.entry("color", "<colour>"), Map.entry("personality", "<personality>"),
            Map.entry("action", "<action>"), Map.entry("item", "<item>"), Map.entry("sequence", "<sequence>"), Map.entry("command", "<command>"));

    private static String shown(Alt a) {
        return switch (a.kind) {
            case WORDS -> a.words.size() > 7 ? String.join("|", a.words.subList(0, 6)) + "|.." : String.join("|", a.words);
            case LIST -> SHOWN.getOrDefault(a.list, "<" + a.list + ">");
            case NUMBER -> "<number>";
            case TEXT -> a.rest ? "<words>" : "<name>";
            case PLACE -> "<x y z>";
        };
    }

    private static String shown(Slot s) { List<String> o = new ArrayList<>(); for (Alt a : s.alts) o.add(shown(a)); String t = String.join("|", o); return s.optional ? "[" + t + "]" : t; }

    /** Everything, or what fits those words. */
    void help(CommandSender s, String[] words) {
        if (words.length > 0 && words[0].equalsIgnoreCase("npcx")) words = Arrays.copyOfRange(words, 1, words.length);
        if (words.length == 0) { overview(s); return; }
        List<Form> hit = find(words);
        if (hit.isEmpty()) { LifeCommand.err(s, "There's no command like '" + String.join(" ", words) + "'. /npcx help shows them all."); return; }
        if (hit.size() > 9) { lines(s, hit); return; }
        for (Form f : hit) page(s, f);
    }

    /** Commands that begin with these words, or else have them in them. */
    List<Form> find(String[] words) {
        List<Form> out = new ArrayList<>();
        for (Form f : forms) if (begins(f, words, 0)) out.add(f);
        if (out.isEmpty() && !words[0].equalsIgnoreCase("army")) for (Form f : forms) if (begins(f, words, 1)) out.add(f);
        if (out.isEmpty()) for (Form f : forms) if ((f.name() + " " + f.why).toLowerCase(Locale.ROOT).contains(String.join(" ", words).toLowerCase(Locale.ROOT))) out.add(f);
        return out;
    }

    private static boolean begins(Form f, String[] words, int from) {
        if (f.fixed < from + words.length) return false;
        for (int i = 0; i < words.length; i++) { final String w = words[i]; if (f.slots.get(from + i).alts.get(0).words.stream().noneMatch(x -> x.equalsIgnoreCase(w))) return false; }
        return true;
    }

    private void overview(CommandSender s) {
        LifeCommand.say(s, "<yellow>All commands</yellow> <gray>- click one to see everything about it, or type</gray> /npcx help <white>army patrol");
        for (String sec : sections) {
            Map<String, Form> first = new LinkedHashMap<>();
            for (Form f : forms) if (f.section.equals(sec)) { String n = f.name(), two = Arrays.stream(n.split(" ")).limit(n.startsWith("army ") || n.startsWith("team ") || n.startsWith("combat ") ? 2 : 1).reduce((a, b) -> a + " " + b).orElse(n); first.putIfAbsent(two, f); }
            TextComponent.Builder b = Component.text().append(Component.text(sec + ": ", NamedTextColor.GOLD));
            int i = 0;
            for (Map.Entry<String, Form> e : first.entrySet()) b.append(Component.text((i++ > 0 ? ", " : ""), NamedTextColor.DARK_GRAY)).append(link(e.getKey(), "/npcx help " + e.getKey(), e.getValue().why + "\n(click: everything about it)", true));
            s.sendMessage(b.build());
        }
    }

    private static Component link(String text, String cmd, String hover, boolean run) { return Component.text(text, NamedTextColor.WHITE).clickEvent(run ? ClickEvent.runCommand(cmd) : ClickEvent.suggestCommand(cmd)).hoverEvent(HoverEvent.showText(Component.text(hover, NamedTextColor.GRAY))); }

    private void lines(CommandSender s, List<Form> fs) {
        for (Form f : fs) { String cmd = "/npcx " + f.name(); s.sendMessage(link(cmd + tail(f), "/npcx help " + f.name(), "click: everything about it", true).append(Component.text("  " + f.why, NamedTextColor.GRAY))); }
    }

    private static String tail(Form f) { StringBuilder b = new StringBuilder(); for (int i = f.fixed; i < f.slots.size(); i++) b.append(" ").append(shown(f.slots.get(i))); return b.toString(); }

    private void page(CommandSender s, Form f) {
        String cmd = "/npcx " + f.name();
        s.sendMessage(Component.text().append(link(cmd + tail(f), cmd + " ", "click: puts it into your chat line", false).color(NamedTextColor.YELLOW)).append(Component.text("  " + f.why, NamedTextColor.GRAY)).build());
        for (int i = f.fixed; i < f.slots.size(); i++) for (Alt a : f.slots.get(i).alts) {
            List<String> ex = a.kind == Kind.LIST || a.kind == Kind.PLACE ? List.of(shown(a)) : a.words;
            entry(s, cmd, ex, a.kind == Kind.WORDS || a.kind == Kind.NUMBER || a.kind == Kind.TEXT, a.why.isEmpty() ? f.why : a.why, a.kind == Kind.NUMBER ? "<number>" : null);
        }
        for (Alt a : f.flags) entry(s, cmd, a.kind == Kind.LIST ? List.of(shown(a)) : a.words, a.kind != Kind.LIST, a.why, null);
        for (Setting x : f.settings) {
            List<String> ex = new ArrayList<>();
            for (Alt a : x.values) { if (a.kind == Kind.LIST) ex.add(x.key + "=" + shown(a)); else for (String w : a.words) ex.add(x.key + "=" + w); }
            entry(s, cmd, ex, true, x.why, null);
        }
        if (f.who) entry(s, cmd, List.of("team=<team>", "army=<army>", "all", "selected"), false, "who does it (nothing = the ones you've selected)", null);
    }

    private static void entry(CommandSender s, String cmd, List<String> words, boolean click, String why, String head) {
        TextComponent.Builder b = Component.text().append(Component.text("   ", NamedTextColor.GRAY));
        if (head != null) b.append(Component.text(head + " ", NamedTextColor.WHITE));
        for (int i = 0; i < words.size(); i++) {
            String w = words.get(i);
            Component c = click && !w.contains("<") ? link(w, cmd + " " + w, "click: " + cmd + " " + w, false) : Component.text(w, NamedTextColor.WHITE);
            b.append(i > 0 ? Component.text("  ") : Component.empty()).append(c);
        }
        b.append(Component.text("  - " + why, NamedTextColor.GRAY));
        s.sendMessage(b.build());
    }

    boolean empty() { return forms.isEmpty(); }
}
