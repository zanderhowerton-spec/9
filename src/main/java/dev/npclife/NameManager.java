package dev.npclife;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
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
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Names (and skins) for soldiers, taken from REAL Minecraft accounts that have a REAL skin.
 *
 * Candidate usernames (names.txt first, then generated in the style real players use) are checked against Mojang's own
 * account database (the official bulk profile lookup, 10 names per request). Every account that exists is then looked up on
 * Mojang's session server (the same skin data NameMC shows): accounts still wearing a default skin (Steve, Alex and the other
 * built-in ones) are skipped, and the search goes on until an account with a real, custom skin turns up. Accepted accounts
 * are cached with their signed skin in plugins/NPCLife/verified-skins.txt, so soldiers get the right skin straight away,
 * without Citizens having to fetch it. All checks run in the background, slowly enough to stay inside Mojang's rate limits.
 */
final class NameManager {
    record Pick(String name, boolean real, String skinValue, String skinSignature) {
        boolean hasSkin() { return skinValue != null && skinSignature != null; }
    }
    private record Skin(String name, String value, String signature) {
        String hash() { return skinHash(value); }
    }

    /** The texture id of a skin (end of its textures.minecraft.net URL), or null. Two accounts can upload the exact same skin. */
    static String skinHash(String b64) {
        if (b64 == null) return null;
        try {
            JsonObject tex = JsonParser.parseString(new String(Base64.getDecoder().decode(b64), StandardCharsets.UTF_8)).getAsJsonObject();
            String url = tex.getAsJsonObject("textures").getAsJsonObject("SKIN").get("url").getAsString();
            return url.substring(url.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
        } catch (Exception ex) { return null; }
    }
    private record Profile(String name, String id) { }

    private static final Pattern VALID = Pattern.compile("^[A-Za-z0-9_]{3,16}$");
    private static final String[] LOOKUP = {
            "https://api.minecraftservices.com/minecraft/profile/lookup/bulk/byname",
            "https://api.mojang.com/profiles/minecraft"};
    private static final String SESSION = "https://sessionserver.mojang.com/session/minecraft/profile/";
    /** Texture hashes of Minecraft's built-in default skins (more can be added in config: default-skin-hashes). */
    private static final Set<String> DEFAULT_HASHES = Set.of(
            "1a4af718455d4aab528e7a61f86fa25e6a369d1768dcb13f7df319a713eb810b",   // Steve (classic)
            "3b60a1f6d562f52aaebbf1434f1de147933a3affe0e764fa49ea057536623cd3");  // Alex (slim)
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
    private final List<String> seedNames = Collections.synchronizedList(new ArrayList<>());   // real Java usernames shipped with the plugin
    private int seedIdx;
    private final Set<String> skinHashes = ConcurrentHashMap.newKeySet();   // every verified skin is a different skin
    private final Map<String, Boolean> verdicts = new ConcurrentHashMap<>(); // texture id -> true = a real custom skin, false = a built-in default (or invisible)
    private final List<int[]> defaultSkins = new ArrayList<>();               // Mojang's default skins, pixel by pixel (64x64 ARGB)
    private volatile boolean skinFileDirty;
    private volatile int dupSkipped;
    private final List<String> recheck = Collections.synchronizedList(new ArrayList<>());   // names to check (old cache, soldiers already in the world)
    private final List<Skin> verified = Collections.synchronizedList(new ArrayList<>());
    private final Map<String, Skin> byName = new ConcurrentHashMap<>();
    private final Set<String> checked = ConcurrentHashMap.newKeySet();      // already asked Mojang about (taken or not)
    private final Set<String> rejected = ConcurrentHashMap.newKeySet();     // no such account, or it wears a default skin
    private final ConcurrentLinkedQueue<Profile> pending = new ConcurrentLinkedQueue<>();   // real accounts waiting for their skin check
    private final Random rng = new Random();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();
    private BukkitTask task, skinTask;
    private volatile long backoffUntil, skinBackoffUntil;
    private volatile boolean busy, skinBusy;
    private volatile String lastError;
    private volatile int defaultSkipped;

    NameManager(NPCLifePlugin plugin) { this.plugin = plugin; }

    private File skinFile() { return new File(plugin.getDataFolder(), "verified-skins.txt"); }
    private File oldFile() { return new File(plugin.getDataFolder(), "verified-names.txt"); }

    void load() {
        loadDefaultSkins();
        loadVerdicts();
        fileNames.clear();
        seedNames.clear();
        skinHashes.clear();
        seedIdx = 0;
        try (java.io.InputStream in = plugin.getResource("seed-names.txt")) {
            if (in != null) {
                for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\n")) {
                    String n = line.trim();
                    if (VALID.matcher(n).matches()) seedNames.add(n);
                }
                Collections.shuffle(seedNames, rng);
            }
        } catch (IOException ex) { plugin.getLogger().warning("Could not read the built-in name list: " + ex); }
        verified.clear();
        byName.clear();
        recheck.clear();
        pending.clear();
        File f = new File(plugin.getDataFolder(), "names.txt");
        try {
            plugin.getDataFolder().mkdirs();
            if (!f.exists()) Files.writeString(f.toPath(), "# Optional: Minecraft usernames to try first (one per line). Every name is checked against Mojang -\n"
                    + "# only real accounts with a real (non-default) skin are used. They are cached in verified-skins.txt.\n");
            Set<String> seen = new HashSet<>();
            for (String line : Files.readAllLines(f.toPath())) {
                String n = line.trim();
                if (!n.isEmpty() && !n.startsWith("#") && VALID.matcher(n).matches() && seen.add(n.toLowerCase(Locale.ROOT))) fileNames.add(n);
            }
            if (skinFile().exists())
                for (String line : Files.readAllLines(skinFile().toPath())) {
                    String[] p = line.split("\t");
                    if (p.length != 3 || !VALID.matcher(p[0]).matches()) continue;
                    Skin sk = new Skin(p[0], p[1], p[2]);
                    String hh = sk.hash();
                    if (hh != null && !skinHashes.add(hh)) continue;            // same skin as one we already have
                    if (byName.putIfAbsent(p[0].toLowerCase(Locale.ROOT), sk) == null) { verified.add(sk); checked.add(p[0].toLowerCase(Locale.ROOT)); }
                }
            if (oldFile().exists())                                            // names from older versions: re-check them for a real skin
                for (String line : Files.readAllLines(oldFile().toPath())) {
                    String n = line.trim();
                    if (VALID.matcher(n).matches() && !byName.containsKey(n.toLowerCase(Locale.ROOT)) && !checked.contains(n.toLowerCase(Locale.ROOT))) recheck.add(n);
                }
        } catch (IOException ex) { plugin.getLogger().warning("Could not read the name lists: " + ex); }
        if (task != null) task.cancel();
        if (skinTask != null) skinTask.cancel();
        // keep the pool topped up in the background: one account lookup (10 names) every 2 s, one skin check every skin-check-ticks
        task = Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, this::refillStep, 60L, 40L);
        long every = Math.max(5, plugin.getConfig().getLong("skin-check-ticks", 15));
        skinTask = Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, this::skinStep, 80L, every);
        startAutoFix();
    }

    void stop() { if (task != null) task.cancel(); if (skinTask != null) skinTask.cancel(); if (fixTask != null) fixTask.cancel(); }

    int fileCount() { return fileNames.size(); }
    int seedCount() { return seedNames.size(); }
    int seedLeft() { return Math.max(0, seedNames.size() - seedIdx); }
    int dupSkipped() { return dupSkipped; }
    int verifiedCount() { return verified.size(); }
    int pendingCount() { return pending.size() + recheck.size(); }
    int defaultSkipped() { return defaultSkipped; }
    String lastError() { return lastError; }

    /** OK = real account with a real skin; BAD = no such account / default skin; UNKNOWN = not checked yet (queued now). */
    enum Status { OK, BAD, UNKNOWN }

    Status status(String name) {
        String l = name.toLowerCase(Locale.ROOT);
        if (byName.containsKey(l)) return Status.OK;
        if (rejected.contains(l)) return Status.BAD;
        if (!checked.contains(l) && VALID.matcher(name).matches() && !recheck.contains(name)) recheck.add(name);
        if (!VALID.matcher(name).matches()) return Status.BAD;
        return Status.UNKNOWN;
    }

    /** Count unique names (real accounts with real skins first), none of which appear (case-insensitively) in {@code used}. */
    List<Pick> take(int count, Set<String> used) { return take(count, used, true); }

    List<Pick> take(int count, Set<String> used, boolean fillWithGenerated) {
        List<Skin> real;
        synchronized (verified) { real = new ArrayList<>(verified); }
        Collections.shuffle(real, rng);
        real.sort((x, y) -> Boolean.compare(!Boolean.TRUE.equals(verdicts.get(String.valueOf(x.hash()))), !Boolean.TRUE.equals(verdicts.get(String.valueOf(y.hash())))));   // pixel-checked first
        Set<String> worn = skinsInUse();                                        // no two soldiers in the world wear the same skin
        List<Pick> out = new ArrayList<>();
        List<Skin> spare = new ArrayList<>();
        for (Skin sk : real) {
            String hh = sk.hash();
            if (hh != null && worn.contains(hh)) continue;
            if (out.size() < count && used.add(sk.name().toLowerCase(Locale.ROOT))) { out.add(new Pick(sk.name(), true, sk.value(), sk.signature())); if (hh != null) worn.add(hh); }
            else if (!used.contains(sk.name().toLowerCase(Locale.ROOT))) spare.add(sk);
        }
        int guard = 0;
        while (fillWithGenerated && out.size() < count && guard++ < 20000) {      // pool too small: generated names fill the rest,
            String g = candidate();                                                // wearing an unused real skin when there is one left
            if (!used.add(g.toLowerCase(Locale.ROOT))) continue;
            Skin borrow = null;
            while (!spare.isEmpty() && borrow == null) {
                Skin c = spare.remove(spare.size() - 1);
                String hh = c.hash();
                if (hh == null || worn.add(hh)) borrow = c;
            }
            out.add(new Pick(g, false, borrow == null ? null : borrow.value(), borrow == null ? null : borrow.signature()));
        }
        Collections.shuffle(out, rng);
        return out;
    }

    /** Ask for a refill now (e.g. after spawning a big army). */
    void requestRefill() { backoffUntil = 0; skinBackoffUntil = 0; }

    private void refillStep() {
        int target = plugin.getConfig().getInt("names-pool-target", 1000);
        if (busy || System.currentTimeMillis() < backoffUntil || !plugin.getConfig().getBoolean("verify-names-online", true)) return;
        if (recheck.isEmpty() && (verified.size() >= target || pending.size() >= 20)) return;
        busy = true;
        try {
            List<String> batch = new ArrayList<>();
            synchronized (recheck) {
                for (java.util.Iterator<String> it = recheck.iterator(); it.hasNext() && batch.size() < 10;) {
                    String n = it.next();
                    it.remove();
                    if (!checked.contains(n.toLowerCase(Locale.ROOT)) && !batch.contains(n)) batch.add(n);
                }
            }
            if (verified.size() < target) {
                synchronized (fileNames) {
                    for (String n : fileNames) {
                        if (batch.size() >= 10) break;
                        if (!checked.contains(n.toLowerCase(Locale.ROOT)) && !batch.contains(n)) batch.add(n);
                    }
                }
                synchronized (seedNames) {                                       // real usernames first: almost all of them still exist
                    while (batch.size() < 10 && seedIdx < seedNames.size()) {
                        String n = seedNames.get(seedIdx++);
                        if (!checked.contains(n.toLowerCase(Locale.ROOT)) && !batch.contains(n)) batch.add(n);
                    }
                }
                int guard = 0;
                while (batch.size() < 10 && guard++ < 200) {
                    String c = candidate();
                    if (!checked.contains(c.toLowerCase(Locale.ROOT)) && !batch.contains(c)) batch.add(c);
                }
            }
            if (batch.isEmpty()) return;
            List<Profile> found = lookup(batch);
            if (found == null) { synchronized (recheck) { for (String b : batch) if (!recheck.contains(b)) recheck.add(b); } return; }
            Set<String> exists = new HashSet<>();
            for (Profile pr : found) {
                if (!VALID.matcher(pr.name()).matches()) continue;
                exists.add(pr.name().toLowerCase(Locale.ROOT));
                if (!byName.containsKey(pr.name().toLowerCase(Locale.ROOT))) pending.add(pr);
            }
            for (String b : batch) {
                String l = b.toLowerCase(Locale.ROOT);
                checked.add(l);
                if (!exists.contains(l)) rejected.add(l);                       // no such account
            }
            lastError = null;
        } catch (Exception ex) {
            lastError = ex.getClass().getSimpleName() + ": " + ex.getMessage();
            backoffUntil = System.currentTimeMillis() + 60_000;
        } finally { busy = false; }
    }

    /** One account at a time: fetch its signed skin from Mojang's session server; default skins are skipped. */
    private void skinStep() {
        if (skinBusy || System.currentTimeMillis() < skinBackoffUntil) return;
        skinBusy = true;
        Profile pr = null;
        try {
            if (recheckOne()) return;                                            // first clean old entries of default skins
            pr = pending.poll();
            if (pr == null) return;
            HttpRequest req = HttpRequest.newBuilder(URI.create(SESSION + pr.id() + "?unsigned=false")).timeout(Duration.ofSeconds(10)).GET().build();
            HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() == 429) { pending.add(pr); skinBackoffUntil = System.currentTimeMillis() + 60_000; lastError = "skin checks rate limited by Mojang (waiting 60 s)"; return; }
            if (res.statusCode() == 204 || res.statusCode() == 404) { rejected.add(pr.name().toLowerCase(Locale.ROOT)); return; }
            if (res.statusCode() != 200) { pending.add(pr); skinBackoffUntil = System.currentTimeMillis() + 20_000; lastError = "HTTP " + res.statusCode() + " from the session server"; return; }
            JsonObject root = JsonParser.parseString(res.body()).getAsJsonObject();
            String value = null, sig = null;
            if (root.has("properties"))
                for (JsonElement e : root.getAsJsonArray("properties")) {
                    JsonObject o = e.getAsJsonObject();
                    if ("textures".equals(o.get("name").getAsString())) { value = o.get("value").getAsString(); sig = o.has("signature") ? o.get("signature").getAsString() : null; }
                }
            String name = root.has("name") ? root.get("name").getAsString() : pr.name();
            String l = name.toLowerCase(Locale.ROOT);
            if (value == null || sig == null || !customSkin(value)) {             // default skin: skip it and keep looking
                rejected.add(l);
                rejected.add(pr.name().toLowerCase(Locale.ROOT));
                defaultSkipped++;
                return;
            }
            Boolean real = judge(value);                                         // a built-in default picked in the launcher looks just like an upload
            if (real == null) { pending.add(pr); skinBackoffUntil = System.currentTimeMillis() + 10_000; return; }
            if (!real) { rejected.add(l); rejected.add(pr.name().toLowerCase(Locale.ROOT)); defaultSkipped++; return; }
            Skin sk = new Skin(name, value, sig);
            String hh = sk.hash();
            if (hh != null && !skinHashes.add(hh)) { rejected.add(l); dupSkipped++; return; }   // someone else already wears this exact skin
            if (byName.putIfAbsent(l, sk) == null) {
                verified.add(sk);
                Files.writeString(skinFile().toPath(), name + "\t" + value + "\t" + sig + "\n", StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            }
        } catch (Exception ex) {
            if (pr != null) pending.add(pr);
            lastError = "skin check: " + ex.getClass().getSimpleName() + ": " + ex.getMessage();
            skinBackoffUntil = System.currentTimeMillis() + 30_000;
        } finally { skinBusy = false; }
    }

    // ------------------------------------------------------------------ built-in default skins, compared pixel by pixel
    // Since 2022 there are 9 default skins (Steve, Alex, Ari, Efe, Kai, Makena, Noor, Sunny, Zuri) x wide/slim, plus the old Steve/Alex.
    // Players who pick one in the launcher get it as a normal uploaded texture - so the texture is downloaded and compared.
    private static final String[] DEFAULT_FILES = {"wide_steve", "wide_alex", "wide_ari", "wide_efe", "wide_kai", "wide_makena", "wide_noor", "wide_sunny", "wide_zuri",
            "slim_steve", "slim_alex", "slim_ari", "slim_efe", "slim_kai", "slim_makena", "slim_noor", "slim_sunny", "slim_zuri", "old_steve", "old_alex", "old_steve_legacy"};

    private void loadDefaultSkins() {
        defaultSkins.clear();
        for (String f : DEFAULT_FILES) {
            try (java.io.InputStream in = plugin.getResource("default-skins/" + f + ".png")) {
                if (in == null) continue;
                int[] px = pixels(javax.imageio.ImageIO.read(in));
                if (px != null) defaultSkins.add(px);
            } catch (Exception ex) { plugin.getLogger().warning("Could not read default skin " + f + ": " + ex); }
        }
    }

    private File verdictFile() { return new File(plugin.getDataFolder(), "skin-verdicts.txt"); }

    private void loadVerdicts() {
        verdicts.clear();
        try {
            if (verdictFile().exists())
                for (String line : Files.readAllLines(verdictFile().toPath())) {
                    String[] p = line.trim().split(" ");
                    if (p.length == 2) verdicts.put(p[0], p[1].equals("custom"));
                }
        } catch (IOException ignored) { }
    }

    /** 64x64 ARGB (a legacy 64x32 skin fills the top half), or null. */
    private static int[] pixels(java.awt.image.BufferedImage img) {
        if (img == null || img.getWidth() != 64 || (img.getHeight() != 64 && img.getHeight() != 32)) return null;
        int[] out = new int[64 * 64];
        for (int y = 0; y < img.getHeight(); y++) for (int x = 0; x < 64; x++) out[y * 64 + x] = img.getRGB(x, y);
        return out;
    }

    /** True for a built-in default skin (or a near-copy), or a skin that's (almost) invisible. */
    private boolean looksDefault(int[] a) {
        int opaque = 0;
        for (int v : a) if ((v >>> 24) != 0) opaque++;
        if (opaque < 300) return true;                                           // invisible / nearly empty
        for (int[] d : defaultSkins) {
            int n = 0, diff = 0;
            for (int i = 0; i < a.length; i++) {
                int p = a[i], q = d[i], pa = p >>> 24, qa = q >>> 24;
                if (pa == 0 && qa == 0) continue;
                n++;
                if ((pa == 0) != (qa == 0) || Math.abs(((p >> 16) & 255) - ((q >> 16) & 255)) > 24 || Math.abs(((p >> 8) & 255) - ((q >> 8) & 255)) > 24
                        || Math.abs((p & 255) - (q & 255)) > 24) diff++;
            }
            if (n > 0 && diff <= n * 0.08) return true;
        }
        return false;
    }

    /** Downloads the skin texture (once per texture id) and decides: real custom skin or not. Null if it couldn't be fetched. */
    private Boolean judge(String b64) throws Exception {
        String url;
        try {
            JsonObject tex = JsonParser.parseString(new String(Base64.getDecoder().decode(b64), StandardCharsets.UTF_8)).getAsJsonObject();
            url = tex.getAsJsonObject("textures").getAsJsonObject("SKIN").get("url").getAsString();
        } catch (Exception ex) { return false; }
        String id = url.substring(url.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
        Boolean known = verdicts.get(id);
        if (known != null) return known;
        HttpResponse<byte[]> res = http.send(HttpRequest.newBuilder(URI.create(url.replace("http://", "https://"))).timeout(Duration.ofSeconds(10)).GET().build(),
                HttpResponse.BodyHandlers.ofByteArray());
        if (res.statusCode() != 200) return null;
        int[] px = pixels(javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(res.body())));
        boolean custom = px != null && !looksDefault(px);
        verdicts.put(id, custom);
        Files.writeString(verdictFile().toPath(), id + " " + (custom ? "custom" : "default") + "\n", StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        return custom;
    }

    /** Skins saved before this check existed: look at one, and drop it from the pool if it's really a default skin. */
    private boolean recheckOne() throws Exception {
        Skin todo = null;
        synchronized (verified) {
            for (Skin sk : verified) { String h = sk.hash(); if (h == null || !verdicts.containsKey(h)) { todo = sk; break; } }
        }
        if (todo == null) {
            if (skinFileDirty) rewriteSkinFile();
            return false;
        }
        Boolean ok = judge(todo.value());
        if (ok == null) return true;
        if (!ok) {
            verified.remove(todo);
            byName.remove(todo.name().toLowerCase(Locale.ROOT));
            rejected.add(todo.name().toLowerCase(Locale.ROOT));
            defaultSkipped++;
            skinFileDirty = true;
        }
        return true;
    }

    private void rewriteSkinFile() {
        StringBuilder b = new StringBuilder();
        synchronized (verified) { for (Skin sk : verified) b.append(sk.name()).append('\t').append(sk.value()).append('\t').append(sk.signature()).append('\n'); }
        try { Files.writeString(skinFile().toPath(), b.toString(), StandardCharsets.UTF_8); skinFileDirty = false; }
        catch (IOException ex) { lastError = "could not rewrite verified-skins.txt: " + ex.getMessage(); }
    }

    /** True if the textures property holds a custom skin (not missing, not one of Minecraft's built-in default skins). */
    private boolean customSkin(String b64) {
        try {
            JsonObject tex = JsonParser.parseString(new String(Base64.getDecoder().decode(b64), StandardCharsets.UTF_8)).getAsJsonObject();
            if (!tex.has("textures")) return false;
            JsonObject t = tex.getAsJsonObject("textures");
            if (!t.has("SKIN")) return false;                                    // no skin set = Steve/Alex/... picked by UUID
            String url = t.getAsJsonObject("SKIN").get("url").getAsString();
            String hash = url.substring(url.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
            if (DEFAULT_HASHES.contains(hash)) return false;
            for (String h : plugin.getConfig().getStringList("default-skin-hashes")) if (hash.equalsIgnoreCase(h.trim())) return false;
            return true;
        } catch (Exception ex) { return false; }
    }

    /** Mojang bulk lookup: returns the accounts that exist (correctly-cased name + id), or null if the lookup failed. */
    private List<Profile> lookup(List<String> names) throws Exception {
        JsonArray body = new JsonArray();
        for (String n : names) body.add(n);
        for (String url : LOOKUP) {
            HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body.toString())).build();
            HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() == 429) { backoffUntil = System.currentTimeMillis() + 60_000; lastError = "rate limited by Mojang (waiting 60 s)"; return null; }
            if (res.statusCode() != 200) { lastError = "HTTP " + res.statusCode() + " from " + url; continue; }
            List<Profile> out = new ArrayList<>();
            JsonElement root = JsonParser.parseString(res.body());
            if (root.isJsonArray())
                for (JsonElement e : root.getAsJsonArray())
                    if (e.isJsonObject() && e.getAsJsonObject().has("name") && e.getAsJsonObject().has("id"))
                        out.add(new Profile(e.getAsJsonObject().get("name").getAsString(), e.getAsJsonObject().get("id").getAsString()));
            return out;
        }
        backoffUntil = System.currentTimeMillis() + 60_000;
        return null;
    }

    /** Texture ids of the skins every NPC in the world is wearing right now. */
    private static Set<String> skinsInUse() {
        Set<String> out = new HashSet<>();
        try {
            for (net.citizensnpcs.api.npc.NPC n : net.citizensnpcs.api.CitizensAPI.getNPCRegistry()) {
                if (!n.hasTrait(net.citizensnpcs.trait.SkinTrait.class)) continue;
                String hh = skinHash(n.getOrAddTrait(net.citizensnpcs.trait.SkinTrait.class).getTexture());
                if (hh != null) out.add(hh);
            }
        } catch (Throwable ex) { /* fine: just less strict */ }
        return out;
    }

    // building blocks seen in real Java usernames: lowercase words, joined words, digit tails, underscores, "MC"/"YT"/"TTV" tags
    private static final String[] LOWER = {"toast", "pickle", "noodle", "waffle", "potato", "mango", "peach", "cookie", "taco", "bean", "frog", "duck",
            "goose", "otter", "panda", "bunny", "kitty", "sloth", "llama", "bread", "cheese", "salty", "sleepy", "spicy", "soggy", "fluffy", "tiny", "big",
            "lil", "its", "not", "the", "just", "only", "real", "itz", "xo", "zz", "ok", "yeah", "nope", "mr", "ms", "sir", "lord", "captain", "dj"};
    private static final String[] TAG = {"MC", "YT", "TTV", "PvP", "Gaming", "Plays", "HD", "LOL", "XD", "TV", "Live", "OG", "GG", "x", "xd"};

    /** A username in the styles real players use. */
    private String candidate() {
        if (rng.nextInt(3) == 0) {
            String s;
            switch (rng.nextInt(9)) {
                case 0 -> s = LOWER[rng.nextInt(LOWER.length)] + LOWER[rng.nextInt(LOWER.length)] + (rng.nextBoolean() ? "" : String.valueOf(rng.nextInt(1000)));
                case 1 -> s = FIRST[rng.nextInt(FIRST.length)].toLowerCase(Locale.ROOT) + (rng.nextInt(9000) + 1000);
                case 2 -> s = FIRST[rng.nextInt(FIRST.length)] + "_" + NOUN[rng.nextInt(NOUN.length)];
                case 3 -> s = WORD[rng.nextInt(WORD.length)] + NOUN[rng.nextInt(NOUN.length)] + TAG[rng.nextInt(TAG.length)];
                case 4 -> s = "_" + LOWER[rng.nextInt(LOWER.length)] + NOUN[rng.nextInt(NOUN.length)].toLowerCase(Locale.ROOT) + "_";
                case 5 -> s = leet(WORD[rng.nextInt(WORD.length)] + NOUN[rng.nextInt(NOUN.length)]);
                case 6 -> s = FIRST[rng.nextInt(FIRST.length)] + (char) ('A' + rng.nextInt(26)) + (rng.nextInt(90) + 10);
                case 7 -> s = "i" + WORD[rng.nextInt(WORD.length)] + (rng.nextBoolean() ? "" : "_");
                default -> s = LOWER[rng.nextInt(LOWER.length)] + "_" + LOWER[rng.nextInt(LOWER.length)] + (rng.nextInt(99) + 1);
            }
            s = s.replaceAll("[^A-Za-z0-9_]", "");
            if (s.length() >= 3) return s.length() > 16 ? s.substring(0, 16) : s;
        }
        return oldCandidate();
    }

    private String leet(String s) {
        StringBuilder b = new StringBuilder();
        for (char ch : s.toCharArray()) {
            char low = Character.toLowerCase(ch);
            if (rng.nextInt(3) == 0 && (low == 'o' || low == 'e' || low == 'a' || low == 'i')) b.append(low == 'o' ? '0' : low == 'e' ? '3' : low == 'a' ? '4' : '1');
            else b.append(ch);
        }
        return b.toString();
    }

    private String oldCandidate() {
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

    // ------------------------------------------------------------------ soldiers already in the world
    static void applySkin(net.citizensnpcs.api.npc.NPC npc, Pick pk) {
        try {
            net.citizensnpcs.trait.SkinTrait st = npc.getOrAddTrait(net.citizensnpcs.trait.SkinTrait.class);
            if (pk.hasSkin()) st.setSkinPersistent(pk.name(), pk.skinSignature(), pk.skinValue());   // the checked skin itself: never a default one
            else st.setSkinName(pk.name());
        } catch (Throwable ex) { /* skins are optional */ }
    }

    /**
     * Gives army soldiers whose name turned out NOT to be a real account with a real skin (default skin, no such account,
     * a generated filler name) a new verified name and skin. Soldiers in a fight or on a job are left alone unless includeBusy.
     */
    int fixSoldiers(int max, boolean includeBusy) {
        Set<String> used = new HashSet<>();
        for (net.citizensnpcs.api.npc.NPC n : net.citizensnpcs.api.CitizensAPI.getNPCRegistry()) used.add(org.bukkit.ChatColor.stripColor(n.getName()).toLowerCase(Locale.ROOT));
        int fixed = 0;
        for (net.citizensnpcs.api.npc.NPC n : net.citizensnpcs.api.CitizensAPI.getNPCRegistry()) {
            if (fixed >= max) break;
            if (!n.hasTrait(LifeTrait.class) || !n.isSpawned()) continue;
            LifeTrait t = n.getOrAddTrait(LifeTrait.class);
            if (!t.isArmy()) continue;
            if (!includeBusy && (t.brain().combat().engaged() || t.brain().scripted || t.brain().escaping())) continue;
            if (status(org.bukkit.ChatColor.stripColor(n.getName())) != Status.BAD) continue;
            List<Pick> p = take(1, used, false);
            if (p.isEmpty()) break;                                              // nothing verified to hand out yet
            org.bukkit.Location at = n.getEntity().getLocation();
            n.despawn(net.citizensnpcs.api.event.DespawnReason.PENDING_RESPAWN);
            n.setName(p.get(0).name());
            applySkin(n, p.get(0));
            n.spawn(at);
            fixed++;
        }
        return fixed;
    }

    /**
     * Gives soldiers new checked names + unique real skins.
     * mode "all": every one of them; "fix": only those with a fake/default-skin name or a skin another NPC also wears.
     * Returns {renamed, left without a new name because none were ready}.
     */
    int[] renameSoldiers(List<LifeTrait> ts, boolean all) {
        Set<String> used = new HashSet<>();
        for (net.citizensnpcs.api.npc.NPC n : net.citizensnpcs.api.CitizensAPI.getNPCRegistry()) used.add(org.bukkit.ChatColor.stripColor(n.getName()).toLowerCase(Locale.ROOT));
        Map<String, Integer> wearers = new java.util.HashMap<>();
        for (net.citizensnpcs.api.npc.NPC n : net.citizensnpcs.api.CitizensAPI.getNPCRegistry()) {
            String hh = skinOf(n);
            if (hh != null) wearers.merge(hh, 1, Integer::sum);
        }
        Set<String> keptOnce = new HashSet<>();
        int done = 0, short_ = 0;
        for (LifeTrait t : ts) {
            net.citizensnpcs.api.npc.NPC n = t.getNPC();
            boolean go = all;
            if (!go) {
                String hh = skinOf(n);
                boolean dup = hh != null && wearers.getOrDefault(hh, 0) > 1 && !keptOnce.add(hh);   // the first wearer keeps it
                go = dup || status(org.bukkit.ChatColor.stripColor(n.getName())) == Status.BAD;
            }
            if (!go) continue;
            List<Pick> p = take(1, used, false);
            if (p.isEmpty()) { short_++; continue; }
            rename(n, p.get(0));
            done++;
        }
        return new int[]{done, short_};
    }

    private static String skinOf(net.citizensnpcs.api.npc.NPC n) {
        try { return n.hasTrait(net.citizensnpcs.trait.SkinTrait.class) ? skinHash(n.getOrAddTrait(net.citizensnpcs.trait.SkinTrait.class).getTexture()) : null; }
        catch (Throwable ex) { return null; }
    }

    private static void rename(net.citizensnpcs.api.npc.NPC n, Pick pk) {
        if (n.isSpawned()) {
            org.bukkit.Location at = n.getEntity().getLocation();
            n.despawn(net.citizensnpcs.api.event.DespawnReason.PENDING_RESPAWN);
            n.setName(pk.name());
            applySkin(n, pk);
            n.spawn(at);
        } else { n.setName(pk.name()); applySkin(n, pk); }
    }

    private BukkitTask fixTask;

    void startAutoFix() {
        if (fixTask != null) fixTask.cancel();
        fixTask = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            if (plugin.getConfig().getBoolean("auto-fix-soldier-names", true)) fixSoldiers(4, false);
        }, 400L, 600L);
    }

    /** Pool contents for the command. */
    Set<String> sample(int n) {
        Set<String> out = new LinkedHashSet<>();
        synchronized (verified) { for (Skin v : verified) { if (out.size() >= n) break; out.add(v.name()); } }
        return out;
    }
}
