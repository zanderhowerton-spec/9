package dev.npclife;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import org.bukkit.Bukkit;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Names for soldiers, taken from REAL Minecraft accounts.
 *
 * Candidate usernames (from names.txt first, then generated in the style real players use) are checked against Mojang's own
 * account database (the official bulk profile lookup, 10 names per request). Only names that belong to an existing account
 * are kept; they are cached in plugins/NPCLife/verified-names.txt so the pool survives restarts. The checks run in the
 * background on the server, slowly enough to stay inside Mojang's rate limits. Soldiers spawned with a verified name also
 * get that account's skin.
 */
final class NameManager {
    record Pick(String name, boolean real) { }

    private static final Pattern VALID = Pattern.compile("^[A-Za-z0-9_]{3,16}$");
    private static final String[] LOOKUP = {
            "https://api.minecraftservices.com/minecraft/profile/lookup/bulk/byname",
            "https://api.mojang.com/profiles/minecraft"};

    // building blocks for candidates that look like real usernames (most of these combinations are taken accounts)
    private static final String[] FIRST = {"Alex", "Jake", "Ryan", "Liam", "Noah", "Ethan", "Lucas", "Mason", "Logan", "Owen", "Dylan", "Tyler", "Kyle",
            "Sam", "Max", "Ben", "Leo", "Finn", "Jack", "Luke", "Adam", "Nate", "Cole", "Evan", "Josh", "Zach", "Matt", "Nick", "Chris", "Dan",
            "Emma", "Mia", "Lily", "Ava", "Zoe", "Ella", "Ruby", "Luna", "Nora", "Sara", "Kate", "Amy", "Jade", "Ivy", "Eva", "Anna", "Maya", "Leah"};
    private static final String[] WORD = {"Shadow", "Blaze", "Frost", "Pixel", "Nova", "Toxic", "Ghost", "Raven", "Viper", "Storm", "Ender", "Cobalt",
            "Ember", "Rogue", "Hunter", "Nitro", "Zephyr", "Onyx", "Cipher", "Falcon", "Titan", "Lunar", "Rapid", "Silent", "Crimson", "Arctic", "Vortex",
            "Echo", "Delta", "Atlas", "Mystic", "Savage", "Turbo", "Void", "Dark", "Fire", "Ice", "Night", "Sky", "Sun", "Moon", "Star", "Iron", "Gold",
            "Cyber", "Neo", "Hyper", "Ultra", "Mega", "Epic", "Crazy", "Lazy", "Happy", "Angry", "Silly", "Cool", "Red", "Blue", "Green", "Black", "White"};
    private static final String[] NOUN = {"Slayer", "Wolf", "Knight", "Fox", "Blade", "Ninja", "Spark", "Hawk", "King", "Pro", "Gamer", "Bolt", "Rider",
            "Strike", "Craft", "Bear", "Drift", "Dash", "Fang", "Lord", "Zero", "Prime", "Rex", "Dragon", "Tiger", "Lion", "Cat", "Dog", "Panda",
            "Creeper", "Miner", "Builder", "Player", "Boy", "Girl", "Man", "Master", "Warrior", "Sniper", "Legend", "Hero", "Beast", "Storm"};

    private final NPCLifePlugin plugin;
    private final List<String> fileNames = new ArrayList<>();         // names.txt (not checked yet)
    private final List<String> verified = Collections.synchronizedList(new ArrayList<>());
    private final Set<String> verifiedLower = Collections.synchronizedSet(new HashSet<>());
    private final Set<String> checked = Collections.synchronizedSet(new HashSet<>());   // already asked Mojang about (taken or not)
    private final Random rng = new Random();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();
    private BukkitTask task;
    private volatile long backoffUntil;
    private volatile boolean busy;
    private volatile String lastError;

    NameManager(NPCLifePlugin plugin) { this.plugin = plugin; }

    private File verifiedFile() { return new File(plugin.getDataFolder(), "verified-names.txt"); }

    void load() {
        fileNames.clear();
        verified.clear();
        verifiedLower.clear();
        File f = new File(plugin.getDataFolder(), "names.txt");
        try {
            plugin.getDataFolder().mkdirs();
            if (!f.exists()) Files.writeString(f.toPath(), "# Optional: Minecraft usernames to try first (one per line). Every name is checked against Mojang -\n"
                    + "# only names of real accounts are used. Verified names are cached in verified-names.txt.\n");
            Set<String> seen = new HashSet<>();
            for (String line : Files.readAllLines(f.toPath())) {
                String n = line.trim();
                if (!n.isEmpty() && !n.startsWith("#") && VALID.matcher(n).matches() && seen.add(n.toLowerCase(Locale.ROOT))) fileNames.add(n);
            }
            if (verifiedFile().exists())
                for (String line : Files.readAllLines(verifiedFile().toPath())) {
                    String n = line.trim();
                    if (VALID.matcher(n).matches() && verifiedLower.add(n.toLowerCase(Locale.ROOT))) { verified.add(n); checked.add(n.toLowerCase(Locale.ROOT)); }
                }
        } catch (IOException ex) { plugin.getLogger().warning("Could not read the name lists: " + ex); }
        if (task != null) task.cancel();
        // keep the pool topped up in the background: one lookup (10 names) every 2 seconds while it is below the target
        task = Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, this::refillStep, 60L, 40L);
    }

    void stop() { if (task != null) task.cancel(); }

    int fileCount() { return fileNames.size(); }
    int verifiedCount() { return verified.size(); }
    String lastError() { return lastError; }

    /** Count unique names (real accounts first), none of which appear (case-insensitively) in {@code used}. */
    List<Pick> take(int count, Set<String> used) {
        List<String> real;
        synchronized (verified) { real = new ArrayList<>(verified); }
        Collections.shuffle(real, rng);
        List<Pick> out = new ArrayList<>();
        for (String n : real) {
            if (out.size() >= count) break;
            if (used.add(n.toLowerCase(Locale.ROOT))) out.add(new Pick(n, true));
        }
        int guard = 0;
        while (out.size() < count && guard++ < 20000) {                           // pool too small: generated names (no skin) fill the rest
            String g = candidate();
            if (used.add(g.toLowerCase(Locale.ROOT))) out.add(new Pick(g, false));
        }
        Collections.shuffle(out, rng);
        return out;
    }

    /** Ask for a refill now (e.g. after spawning a big army). */
    void requestRefill() { backoffUntil = 0; }

    private void refillStep() {
        int target = plugin.getConfig().getInt("names-pool-target", 300);
        if (busy || verified.size() >= target || System.currentTimeMillis() < backoffUntil) return;
        if (!plugin.getConfig().getBoolean("verify-names-online", true)) return;
        busy = true;
        try {
            List<String> batch = new ArrayList<>();
            synchronized (fileNames) {
                for (String n : fileNames) {
                    if (batch.size() >= 10) break;
                    if (!checked.contains(n.toLowerCase(Locale.ROOT))) batch.add(n);
                }
            }
            int guard = 0;
            while (batch.size() < 10 && guard++ < 200) {
                String c = candidate();
                if (!checked.contains(c.toLowerCase(Locale.ROOT)) && !batch.contains(c)) batch.add(c);
            }
            List<String> found = lookup(batch);
            if (found == null) return;
            for (String b : batch) checked.add(b.toLowerCase(Locale.ROOT));
            List<String> added = new ArrayList<>();
            for (String n : found) if (VALID.matcher(n).matches() && verifiedLower.add(n.toLowerCase(Locale.ROOT))) { verified.add(n); added.add(n); }
            if (!added.isEmpty())
                Files.writeString(verifiedFile().toPath(), String.join("\n", added) + "\n", StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            lastError = null;
        } catch (Exception ex) {
            lastError = ex.getClass().getSimpleName() + ": " + ex.getMessage();
            backoffUntil = System.currentTimeMillis() + 60_000;
        } finally { busy = false; }
    }

    /** Mojang bulk lookup: returns the correctly-cased names of the accounts that exist, or null if the lookup failed. */
    private List<String> lookup(List<String> names) throws Exception {
        JsonArray body = new JsonArray();
        for (String n : names) body.add(n);
        for (String url : LOOKUP) {
            HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body.toString())).build();
            HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() == 429) { backoffUntil = System.currentTimeMillis() + 60_000; lastError = "rate limited by Mojang (waiting 60 s)"; return null; }
            if (res.statusCode() != 200) { lastError = "HTTP " + res.statusCode() + " from " + url; continue; }
            List<String> out = new ArrayList<>();
            JsonElement root = JsonParser.parseString(res.body());
            if (root.isJsonArray())
                for (JsonElement e : root.getAsJsonArray())
                    if (e.isJsonObject() && e.getAsJsonObject().has("name")) out.add(e.getAsJsonObject().get("name").getAsString());
            return out;
        }
        backoffUntil = System.currentTimeMillis() + 60_000;
        return null;
    }

    /** A username in the styles real players use. */
    private String candidate() {
        String s;
        switch (rng.nextInt(7)) {
            case 0 -> s = FIRST[rng.nextInt(FIRST.length)] + (rng.nextInt(90) + 10);
            case 1 -> s = FIRST[rng.nextInt(FIRST.length)] + (2000 + rng.nextInt(15));
            case 2 -> s = WORD[rng.nextInt(WORD.length)] + NOUN[rng.nextInt(NOUN.length)];
            case 3 -> s = WORD[rng.nextInt(WORD.length)] + "_" + NOUN[rng.nextInt(NOUN.length)];
            case 4 -> s = WORD[rng.nextInt(WORD.length)] + NOUN[rng.nextInt(NOUN.length)] + rng.nextInt(100);
            case 5 -> s = (WORD[rng.nextInt(WORD.length)] + NOUN[rng.nextInt(NOUN.length)]).toLowerCase(Locale.ROOT);
            default -> s = NOUN[rng.nextInt(NOUN.length)] + (rng.nextInt(900) + 100);
        }
        return s.length() > 16 ? s.substring(0, 16) : s;
    }

    /** Pool contents for the command. */
    Set<String> sample(int n) {
        Set<String> out = new LinkedHashSet<>();
        synchronized (verified) { for (String v : verified) { if (out.size() >= n) break; out.add(v); } }
        return out;
    }
}
