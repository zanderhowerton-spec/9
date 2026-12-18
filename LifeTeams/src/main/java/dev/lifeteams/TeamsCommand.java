package dev.lifeteams;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** /teams ... : make, join and run teams. Admins can manage every team, including the ones NPCLife's armies use. */
final class TeamsCommand implements CommandExecutor, TabCompleter {
    private static final MiniMessage MM = MiniMessage.miniMessage();
    private static final String PREFIX = "<dark_aqua>[Teams]</dark_aqua> ";
    private static final Pattern NAME = Pattern.compile("[a-z0-9_]{1,16}");

    private final LifeTeamsPlugin pl;

    TeamsCommand(LifeTeamsPlugin pl) { this.pl = pl; }

    // ------------------------------------------------------------------ messages

    static void say(CommandSender s, String mm, TagResolver... r) { s.sendMessage(MM.deserialize(PREFIX + "<gray>" + mm, r)); }
    static void err(CommandSender s, String mm, TagResolver... r) { s.sendMessage(MM.deserialize(PREFIX + "<red>" + mm, r)); }
    static TagResolver t(String key, Object value) { return Placeholder.unparsed(key, String.valueOf(value)); }

    private static String esc(String s) { return MM.escapeTags(s); }

    private boolean admin(CommandSender s) { return s.hasPermission("lifeteams.admin"); }

    private static String myTeam(CommandSender s) { return s instanceof Player p ? Bridge.teamOfPlayer(p.getUniqueId()) : null; }

    private static String nameOf(UUID id) {
        OfflinePlayer op = Bukkit.getOfflinePlayer(id);
        return op.getName() != null ? op.getName() : id.toString().substring(0, 8);
    }

    /** An online player, or one who has played on this server before. Null if unknown. */
    private static OfflinePlayer findPlayer(String name) {
        Player p = Bukkit.getPlayerExact(name);
        return p != null ? p : Bukkit.getOfflinePlayerIfCached(name);
    }

    /** The owner of the team, or an admin. */
    private boolean canManage(CommandSender s, String team) {
        return admin(s) || (s instanceof Player p && pl.data().isOwner(p.getUniqueId(), team));
    }

    private static boolean onTeam(CommandSender s, String team) { return team != null && team.equals(myTeam(s)); }

    /** Sends a message to every online player on the team (except one). */
    private void tellTeam(String team, String mm, UUID except, TagResolver... r) {
        for (UUID u : Bridge.players(team)) {
            if (u.equals(except)) continue;
            Player p = Bukkit.getPlayer(u);
            if (p != null) say(p, mm, r);
        }
    }

    /** Takes a player off a team, passes ownership on if they owned it, and removes a /teams create team nobody is left in. */
    private void leaveTeam(UUID id, String team, String how) {
        Bridge.setTeam(id, null);
        TeamData d = pl.data();
        TeamData.Info in = d.peek(team);
        tellTeam(team, "<white><player></white> " + how + " the team.", id, t("player", nameOf(id)));
        if (id.equals(in.owner)) {
            UUID next = null;
            for (UUID u : Bridge.players(team)) if (Bukkit.getPlayer(u) != null) { next = u; break; }
            if (next == null) for (UUID u : Bridge.players(team)) { next = u; break; }
            d.edit(team).owner = next;
            d.save();
            if (next != null) tellTeam(team, "<white><player></white> is the team's owner now.", null, t("player", nameOf(next)));
        }
        if (in.playerMade && Bridge.players(team).isEmpty() && Bridge.npcs(team)[0] == 0) {
            Bridge.delete(team);
            d.forget(team);
        }
    }

    // ------------------------------------------------------------------ commands

    @Override
    public boolean onCommand(CommandSender s, Command c, String label, String[] a) {
        if (!Bridge.ready()) { err(s, "NPCLife isn't running."); return true; }
        if (!s.hasPermission("lifeteams.use")) { err(s, "You don't have permission to use teams."); return true; }
        String sub = a.length == 0 ? "help" : a[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "list" -> list(s);
            case "info" -> info(s, a);
            case "create" -> create(s, a);
            case "invite" -> invite(s, a);
            case "join", "accept" -> join(s, a);
            case "leave" -> leave(s);
            case "kick" -> kick(s, a);
            case "open", "close" -> setOpen(s, a, sub.equals("open"));
            case "owner" -> owner(s, a);
            case "disband", "delete" -> disband(s, a);
            case "add" -> add(s, a);
            case "remove" -> remove(s, a);
            case "enemy", "hostile" -> enemy(s, a);
            case "bypass" -> bypass(s);
            case "reload" -> reload(s);
            default -> help(s);
        }
        return true;
    }

    private void help(CommandSender s) {
        List<String> l = new ArrayList<>(List.of(
                "/teams list <gray>- every team",
                "/teams info [team] <gray>- players, NPCs, owner, enemies",
                "/teams create \\<name> <gray>- make a team (you own it)",
                "/teams invite \\<player> <gray>- invite someone to your team",
                "/teams join \\<team> <gray>- join a team you were invited to (or an open one)",
                "/teams leave",
                "/teams kick \\<player>",
                "/teams open <gray>|</gray> close <gray>- anyone can join, or invite only",
                "/teams owner \\<player> <gray>- hand your team to another member",
                "/teams disband <gray>- delete your team"));
        if (admin(s)) l.addAll(List.of(
                "<gold>Admin:</gold> /teams add \\<player> \\<team> <gray>|</gray> remove \\<player>",
                "/teams enemy \\<teamA> \\<teamB> [on|off] <gray>- enemy teams' NPCs fight each other and the other side's players",
                "/teams disband \\<team> [confirm] <gray>|</gray> owner \\<player> \\<team> <gray>|</gray> open|close \\<team>",
                "/teams bypass <gray>- lets you hit your own teammates (for testing); run again to turn off",
                "/teams reload"));
        s.sendMessage(MM.deserialize("<dark_aqua>LifeTeams</dark_aqua> <gray>- teammates (players and NPCs) can't hurt each other"));
        for (String x : l) s.sendMessage(MM.deserialize("<white>" + x));
    }

    private void list(CommandSender s) {
        Set<String> all = Bridge.teams();
        if (all.isEmpty()) { say(s, "No teams yet. Make one: <white>/teams create \\<name>"); return; }
        String mine = myTeam(s);
        say(s, "Teams <dark_gray>(" + all.size() + ")</dark_gray>:");
        for (String team : all) {
            Set<UUID> ps = Bridge.players(team);
            long online = ps.stream().filter(u -> Bukkit.getPlayer(u) != null).count();
            int[] n = Bridge.npcs(team);
            List<String> en = Bridge.enemies(team);
            s.sendMessage(MM.deserialize(" <white><team></white>" + (team.equals(mine) ? " <green>(yours)</green>" : "")
                            + "<gray> - <players> player(s) (<online> online), <alive>/<npcs> NPCs alive"
                            + (pl.data().peek(team).open ? ", <aqua>open</aqua>" : "")
                            + (en.isEmpty() ? "" : ", enemies: <red><enemies></red>"),
                    t("team", team), t("players", ps.size()), t("online", online), t("alive", n[1]), t("npcs", n[0]), t("enemies", String.join(", ", en))));
        }
    }

    private void info(CommandSender s, String[] a) {
        String team = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : myTeam(s);
        if (team == null) { err(s, "You're not on a team. To see one: /teams info \\<team>"); return; }
        if (!Bridge.exists(team)) { err(s, "There's no team called <white><team></white>.", t("team", team)); return; }
        TeamData.Info in = pl.data().peek(team);
        List<String> names = new ArrayList<>();
        for (UUID u : Bridge.players(team))
            names.add(Bukkit.getPlayer(u) != null ? "<green>" + esc(nameOf(u)) + "</green>" : "<dark_gray>" + esc(nameOf(u)) + "</dark_gray>");
        int[] n = Bridge.npcs(team);
        List<String> npcs = Bridge.npcNames(team);
        String npcList = npcs.isEmpty() ? "" : " <dark_gray>(" + esc(String.join(", ", npcs.subList(0, Math.min(20, npcs.size()))))
                + (npcs.size() > 20 ? " and " + (npcs.size() - 20) + " more" : "") + ")</dark_gray>";
        List<String> en = Bridge.enemies(team);
        say(s, "Team <white><team></white>" + (onTeam(s, team) ? " <green>(yours)</green>" : ""), t("team", team));
        s.sendMessage(MM.deserialize(" <gray>Owner: <white><owner></white>   Joining: " + (in.open ? "<aqua>open to anyone</aqua>" : "<white>invite only</white>"),
                t("owner", in.owner == null ? "none" : nameOf(in.owner))));
        s.sendMessage(MM.deserialize(" <gray>Players (" + names.size() + "): " + (names.isEmpty() ? "none" : String.join("<gray>, ", names))));
        s.sendMessage(MM.deserialize(" <gray>NPCs: <white>" + n[1] + "</white> alive of <white>" + n[0] + "</white>" + npcList));
        s.sendMessage(MM.deserialize(" <gray>Enemies: " + (en.isEmpty() ? "none" : "<red>" + esc(String.join(", ", en)))));
    }

    private void create(CommandSender s, String[] a) {
        if (!(s instanceof Player p)) { err(s, "Only players can create a team here. From the console: /npcx team create \\<name>"); return; }
        if (!s.hasPermission("lifeteams.create")) { err(s, "You don't have permission to create teams."); return; }
        if (a.length < 2) { err(s, "Usage: /teams create \\<name>"); return; }
        String name = a[1].toLowerCase(Locale.ROOT);
        if (!NAME.matcher(name).matches()) { err(s, "Team names are 1-16 letters, numbers or _."); return; }
        if (Bridge.exists(name)) { err(s, "Team <white><team></white> already exists.", t("team", name)); return; }
        String cur = myTeam(s);
        if (cur != null) { err(s, "You're on team <white><team></white>. Leave it first: /teams leave", t("team", cur)); return; }
        Bridge.create(name);
        Bridge.setTeam(p.getUniqueId(), name);
        TeamData.Info in = pl.data().fresh(name);
        in.owner = p.getUniqueId();
        in.playerMade = true;
        pl.data().save();
        say(s, "Created team <white><team></white>. You own it. Invite people with <white>/teams invite \\<player></white>.", t("team", name));
        if (s.hasPermission("npclife.use"))
            say(s, "Put NPCs on it with <white>/npcx team add <team> selected</white>, or spawn an army: <white>/npcx army spawn \\<count> <team></white>", t("team", name));
    }

    private void invite(CommandSender s, String[] a) {
        if (a.length < 2) { err(s, "Usage: /teams invite \\<player>"); return; }
        String team = a.length > 2 && admin(s) ? a[2].toLowerCase(Locale.ROOT) : myTeam(s);
        if (team == null) { err(s, "You're not on a team."); return; }
        if (!Bridge.exists(team)) { err(s, "There's no team called <white><team></white>.", t("team", team)); return; }
        if (!canManage(s, team)) { err(s, "Only the team's owner can invite people."); return; }
        Player target = Bukkit.getPlayerExact(a[1]);
        if (target == null) { err(s, "<white><player></white> isn't online.", t("player", a[1])); return; }
        if (team.equals(Bridge.teamOfPlayer(target.getUniqueId()))) { err(s, "<white><player></white> is already on <team>.", t("player", target.getName()), t("team", team)); return; }
        pl.data().invite(target.getUniqueId(), team);
        say(s, "Invited <white><player></white> to <white><team></white>.", t("player", target.getName()), t("team", team));
        Component join = Component.text("[Join]", NamedTextColor.GREEN)
                .clickEvent(ClickEvent.runCommand("/teams join " + team))
                .hoverEvent(HoverEvent.showText(Component.text("Join team " + team)));
        say(target, "<white><from></white> invited you to team <white><team></white>. <join> <dark_gray>(or /teams join <team>, within <min> min)</dark_gray>",
                t("from", s.getName()), t("team", team), t("min", Math.max(1, pl.getConfig().getLong("invite-minutes", 5))), Placeholder.component("join", join));
    }

    private void join(CommandSender s, String[] a) {
        if (!(s instanceof Player p)) { err(s, "Only players can join a team."); return; }
        if (a.length < 2) { err(s, "Usage: /teams join \\<team>"); return; }
        String team = a[1].toLowerCase(Locale.ROOT);
        if (!Bridge.exists(team)) { err(s, "There's no team called <white><team></white>.", t("team", team)); return; }
        String cur = myTeam(s);
        if (team.equals(cur)) { err(s, "You're already on <white><team></white>.", t("team", team)); return; }
        TeamData.Info in = pl.data().peek(team);
        if (!pl.data().hasInvite(p.getUniqueId(), team) && !in.open && !admin(s)) {
            err(s, "You need an invite to join <white><team></white>." + (in.owner != null ? " Ask its owner, <white><owner></white>." : ""),
                    t("team", team), t("owner", in.owner == null ? "" : nameOf(in.owner)));
            return;
        }
        if (cur != null) leaveTeam(p.getUniqueId(), cur, "left");
        Bridge.setTeam(p.getUniqueId(), team);
        pl.data().clearInvite(p.getUniqueId(), team);
        say(s, "You joined team <white><team></white>." + (cur != null ? " (You left <white><old></white>.)" : "")
                + " You and your teammates, players and NPCs, can't hurt each other.", t("team", team), t("old", cur));
        tellTeam(team, "<white><player></white> joined the team.", p.getUniqueId(), t("player", p.getName()));
    }

    private void leave(CommandSender s) {
        if (!(s instanceof Player p)) { err(s, "Only players can leave a team."); return; }
        String cur = myTeam(s);
        if (cur == null) { err(s, "You're not on a team."); return; }
        leaveTeam(p.getUniqueId(), cur, "left");
        say(s, "You left team <white><team></white>." + (Bridge.exists(cur) ? "" : " Nobody was left on it, so it was removed."), t("team", cur));
    }

    private void kick(CommandSender s, String[] a) {
        if (a.length < 2) { err(s, "Usage: /teams kick \\<player>"); return; }
        OfflinePlayer target = findPlayer(a[1]);
        if (target == null) { err(s, "<white><player></white> has never played here.", t("player", a[1])); return; }
        String team = Bridge.teamOfPlayer(target.getUniqueId());
        if (team == null) { err(s, "<white><player></white> isn't on a team.", t("player", a[1])); return; }
        if (!canManage(s, team)) { err(s, "Only the owner of <white><team></white> can kick people.", t("team", team)); return; }
        if (s instanceof Player p && p.getUniqueId().equals(target.getUniqueId())) { err(s, "To leave your team, use /teams leave."); return; }
        boolean senderOnTeam = onTeam(s, team);
        leaveTeam(target.getUniqueId(), team, "was kicked from");
        if (!senderOnTeam) say(s, "Kicked <white><player></white> from <white><team></white>.", t("player", nameOf(target.getUniqueId())), t("team", team));
        if (target.getPlayer() != null) err(target.getPlayer(), "You were kicked from team <white><team></white>.", t("team", team));
    }

    private void setOpen(CommandSender s, String[] a, boolean open) {
        String team = a.length > 1 && admin(s) ? a[1].toLowerCase(Locale.ROOT) : myTeam(s);
        if (team == null) { err(s, "You're not on a team."); return; }
        if (!Bridge.exists(team)) { err(s, "There's no team called <white><team></white>.", t("team", team)); return; }
        if (!canManage(s, team)) { err(s, "Only the team's owner can change that."); return; }
        pl.data().edit(team).open = open;
        pl.data().save();
        say(s, open ? "Anyone can join <white><team></white> now with <white>/teams join <team></white>." : "<white><team></white> is invite only now.", t("team", team));
    }

    private void owner(CommandSender s, String[] a) {
        if (a.length < 2) { err(s, "Usage: /teams owner \\<player>" + (admin(s) ? " [team]" : "")); return; }
        String team = a.length > 2 && admin(s) ? a[2].toLowerCase(Locale.ROOT) : myTeam(s);
        if (team == null) { err(s, "You're not on a team."); return; }
        if (!Bridge.exists(team)) { err(s, "There's no team called <white><team></white>.", t("team", team)); return; }
        if (!canManage(s, team)) { err(s, "Only the team's owner can hand it over."); return; }
        OfflinePlayer target = findPlayer(a[1]);
        if (target == null) { err(s, "<white><player></white> has never played here.", t("player", a[1])); return; }
        if (!team.equals(Bridge.teamOfPlayer(target.getUniqueId()))) {
            err(s, "<white><player></white> isn't on <white><team></white>." + (admin(s) ? " Add them first: /teams add <player> <team>" : ""),
                    t("player", nameOf(target.getUniqueId())), t("team", team));
            return;
        }
        pl.data().edit(team).owner = target.getUniqueId();
        pl.data().save();
        tellTeam(team, "<white><player></white> is the owner of <white><team></white> now.", null, t("player", nameOf(target.getUniqueId())), t("team", team));
        if (!onTeam(s, team)) say(s, "<white><player></white> is the owner of <white><team></white> now.", t("player", nameOf(target.getUniqueId())), t("team", team));
    }

    private void disband(CommandSender s, String[] a) {
        boolean confirm = Arrays.stream(a).anyMatch(x -> x.equalsIgnoreCase("confirm"));
        String team = a.length > 1 && !a[1].equalsIgnoreCase("confirm") ? a[1].toLowerCase(Locale.ROOT) : myTeam(s);
        if (team == null) { err(s, "You're not on a team."); return; }
        if (!Bridge.exists(team)) { err(s, "There's no team called <white><team></white>.", t("team", team)); return; }
        if (!canManage(s, team)) { err(s, "Only the owner of <white><team></white> can disband it.", t("team", team)); return; }
        int npcs = Bridge.npcs(team)[0];
        if (npcs > 0 && !admin(s)) { err(s, "<white><team></white> has <n> NPC(s) on it, so only an admin can disband it.", t("team", team), t("n", npcs)); return; }
        if (npcs > 0 && !confirm) {
            err(s, "<white><team></white> has <n> NPC(s). Disbanding takes them off the team too, so they stop being anyone's teammates. To go ahead: <white>/teams disband <team> confirm",
                    t("team", team), t("n", npcs));
            return;
        }
        Set<UUID> members = Bridge.players(team);
        Bridge.delete(team);
        pl.data().forget(team);
        for (UUID u : members) {
            Player p = Bukkit.getPlayer(u);
            if (p != null && p != s) say(p, "Team <white><team></white> was disbanded.", t("team", team));
        }
        say(s, "Disbanded team <white><team></white>.", t("team", team));
    }

    // ------------------------------------------------------------------ admin

    private void add(CommandSender s, String[] a) {
        if (!admin(s)) { err(s, "Only admins can add people to a team. Players: /teams invite \\<player>"); return; }
        if (a.length < 3) { err(s, "Usage: /teams add \\<player> \\<team>"); return; }
        OfflinePlayer target = findPlayer(a[1]);
        if (target == null) { err(s, "<white><player></white> has never played here.", t("player", a[1])); return; }
        String team = a[2].toLowerCase(Locale.ROOT);
        if (!Bridge.exists(team)) { err(s, "There's no team called <white><team></white>. Make it with /teams create or /npcx team create.", t("team", team)); return; }
        String cur = Bridge.teamOfPlayer(target.getUniqueId());
        String who = nameOf(target.getUniqueId());
        if (team.equals(cur)) { err(s, "<white><player></white> is already on <white><team></white>.", t("player", who), t("team", team)); return; }
        if (cur != null) leaveTeam(target.getUniqueId(), cur, "left");
        Bridge.setTeam(target.getUniqueId(), team);
        tellTeam(team, "<white><player></white> joined the team.", target.getUniqueId(), t("player", who));
        if (!onTeam(s, team)) say(s, "Put <white><player></white> on team <white><team></white>.", t("player", who), t("team", team));
        if (target.getPlayer() != null && target.getPlayer() != s) say(target.getPlayer(), "You're on team <white><team></white> now.", t("team", team));
    }

    private void remove(CommandSender s, String[] a) {
        if (!admin(s)) { err(s, "Only admins can do that. Team owners: /teams kick \\<player>"); return; }
        if (a.length < 2) { err(s, "Usage: /teams remove \\<player>"); return; }
        OfflinePlayer target = findPlayer(a[1]);
        if (target == null) { err(s, "<white><player></white> has never played here.", t("player", a[1])); return; }
        String cur = Bridge.teamOfPlayer(target.getUniqueId());
        if (cur == null) { err(s, "<white><player></white> isn't on a team.", t("player", a[1])); return; }
        leaveTeam(target.getUniqueId(), cur, "was removed from");
        say(s, "Took <white><player></white> off team <white><team></white>.", t("player", nameOf(target.getUniqueId())), t("team", cur));
        if (target.getPlayer() != null && target.getPlayer() != s) err(target.getPlayer(), "You were taken off team <white><team></white>.", t("team", cur));
    }

    private void enemy(CommandSender s, String[] a) {
        if (!admin(s)) { err(s, "Only admins can make teams enemies."); return; }
        if (a.length < 3) { err(s, "Usage: /teams enemy \\<teamA> \\<teamB> [on|off]"); return; }
        String x = a[1].toLowerCase(Locale.ROOT), y = a[2].toLowerCase(Locale.ROOT);
        for (String team : new String[]{x, y})
            if (!Bridge.exists(team)) { err(s, "There's no team called <white><team></white>.", t("team", team)); return; }
        if (x.equals(y)) { err(s, "A team can't be its own enemy."); return; }
        boolean on = a.length < 4 || !(a[3].equalsIgnoreCase("off") || a[3].equalsIgnoreCase("false"));
        Bridge.setHostile(x, y, on);
        say(s, on ? "<white><a></white> and <white><b></white> are enemies now: their NPCs fight each other and attack the other side's players."
                : "<white><a></white> and <white><b></white> aren't enemies any more.", t("a", x), t("b", y));
    }

    private void bypass(CommandSender s) {
        if (!admin(s)) { err(s, "Only admins can do that."); return; }
        if (!(s instanceof Player p)) { err(s, "Players only."); return; }
        boolean on = pl.protection().toggleBypass(p.getUniqueId());
        say(s, on ? "<yellow>Bypass on:</yellow> you can hit your own teammates, players and NPCs. Run <white>/teams bypass</white> again to turn it off."
                : "Bypass off: your teammates are protected from you again.");
    }

    private void reload(CommandSender s) {
        if (!admin(s)) { err(s, "Only admins can do that."); return; }
        pl.reload();
        say(s, "Reloaded config.yml and data.yml.");
    }

    // ------------------------------------------------------------------ tab completion

    @Override
    public List<String> onTabComplete(CommandSender s, Command c, String alias, String[] a) {
        List<String> out = new ArrayList<>();
        if (!Bridge.ready()) return out;
        boolean adm = admin(s);
        if (a.length == 1) {
            out.addAll(List.of("list", "info", "create", "invite", "join", "leave", "kick", "open", "close", "owner", "disband", "help"));
            if (adm) out.addAll(List.of("add", "remove", "enemy", "bypass", "reload"));
        } else {
            String sub = a[0].toLowerCase(Locale.ROOT);
            int i = a.length;
            switch (sub) {
                case "info", "join" -> { if (i == 2) out.addAll(Bridge.teams()); }
                case "invite", "kick", "owner", "add", "remove" -> {
                    if (i == 2) for (Player p : Bukkit.getOnlinePlayers()) out.add(p.getName());
                    else if (i == 3 && adm && !sub.equals("kick") && !sub.equals("remove")) out.addAll(Bridge.teams());
                }
                case "open", "close", "disband", "delete" -> {
                    if (i == 2 && adm) out.addAll(Bridge.teams());
                    if (i == 3 && (sub.equals("disband") || sub.equals("delete"))) out.add("confirm");
                }
                case "enemy", "hostile" -> {
                    if (i == 2 || i == 3) out.addAll(Bridge.teams());
                    else if (i == 4) out.addAll(List.of("on", "off"));
                }
                default -> { }
            }
        }
        String last = a[a.length - 1].toLowerCase(Locale.ROOT);
        out.removeIf(x -> !x.toLowerCase(Locale.ROOT).startsWith(last));
        return out;
    }
}
