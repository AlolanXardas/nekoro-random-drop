package dev.xardas.nekororandomdrop;

import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.stream.JsonReader;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import dev.xardas.nekororandomdrop.compat.VersionCompat;

/**
 * Named pools in config/Nekoro/RandomDrop/pools/<name>.json. A rule with "pool": "<name>" gives one item picked
 * from its pool. "entries" are what can come out (an item id, a #tag, "modid:*" for every item of a mod, "*" for
 * every item in the game; * works anywhere in an id), each with a weight shared by the items it stands for and a count; "exclude" takes items
 * out again (same forms). random.json is written on first start: every item except the ones a player cannot get.
 */
public final class Pools {
    public static final String RANDOM = "random";

    /** One line of "entries" as written in the file. */
    record Entry(String match, double weight, int min, int max) { }

    record Pool(String name, List<Entry> entries, List<String> exclude) { }

    /** A pool turned into items: picked by weight. */
    public record Resolved(List<Item> items, double[] cumulative, int[] min, int[] max) {
        public boolean isEmpty() {
            return items.isEmpty();
        }

        public ItemStack pick(RandomSource random) {
            double r = random.nextDouble() * cumulative[cumulative.length - 1];
            int lo = 0, hi = cumulative.length - 1;
            while (lo < hi) {
                int mid = (lo + hi) >>> 1;
                if (cumulative[mid] > r) hi = mid; else lo = mid + 1;
            }
            int count = min[lo] + (max[lo] > min[lo] ? random.nextInt(max[lo] - min[lo] + 1) : 0);
            return new ItemStack(items.get(lo), Math.max(1, count));
        }
    }

    private static Map<String, Pool> pools = Map.of();
    private static final Map<String, Resolved> resolved = new HashMap<>();

    private Pools() { }

    public static boolean exists(String name) {
        return pools.containsKey(name);
    }

    public static Set<String> names() {
        return pools.keySet();
    }

    /** Reads every pool file; called before the rules are read. Returns how many files could not be read. */
    static int load(Path dir) {
        Map<String, Pool> out = new LinkedHashMap<>();
        int skipped = 0;
        try {
            boolean first = Files.notExists(dir);
            Files.createDirectories(dir);
            Path random = dir.resolve(RANDOM + ".json");
            if (Files.notExists(random)) Files.writeString(random, bundled("default_pool_random.json"), StandardCharsets.UTF_8);
            // an example pool, only when the folder is new (a deleted example stays deleted)
            if (first) Files.writeString(dir.resolve("treasure.json"), bundled("default_pool_treasure.json"), StandardCharsets.UTF_8);
            try (Stream<Path> files = Files.list(dir)) {
                for (Path file : files.filter(p -> p.getFileName().toString().endsWith(".json")).sorted().toList()) {
                    String name = file.getFileName().toString();
                    name = name.substring(0, name.length() - 5).toLowerCase(Locale.ROOT);
                    try {
                        out.put(name, parse(name, read(file)));
                    } catch (RuntimeException | IOException e) {
                        skipped++;
                        RandomDrop.LOGGER.warn("Skipping pool {}: {}", file.getFileName(), e.getMessage());
                    }
                }
            }
        } catch (IOException e) {
            RandomDrop.LOGGER.error("Could not read the pools in {}", dir, e);
        }
        pools = out;
        synchronized (resolved) {
            resolved.clear();
        }
        return skipped;
    }

    private static JsonObject read(Path file) throws IOException {
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            JsonReader json = new JsonReader(reader);
            json.setLenient(true);
            return JsonParser.parseReader(json).getAsJsonObject();
        }
    }

    private static Pool parse(String name, JsonObject o) {
        List<Entry> entries = new ArrayList<>();
        if (o.has("entries")) {
            for (JsonElement e : o.getAsJsonArray("entries")) {
                if (e.isJsonNull()) continue;
                if (e.isJsonPrimitive()) {
                    entries.add(new Entry(e.getAsString(), 1, 1, 1));
                    continue;
                }
                JsonObject entry = e.getAsJsonObject();
                if (!entry.has("item")) throw new IllegalArgumentException("an entry needs \"item\"");
                int min = 1, max = 1;
                if (entry.has("count")) {
                    JsonElement c = entry.get("count");
                    if (c.isJsonArray()) {
                        min = c.getAsJsonArray().get(0).getAsInt();
                        max = c.getAsJsonArray().get(1).getAsInt();
                    } else {
                        min = max = c.getAsInt();
                    }
                }
                double weight = entry.has("weight") ? entry.get("weight").getAsDouble() : 1;
                entries.add(new Entry(entry.get("item").getAsString(), Math.max(0, weight), Math.max(1, min), Math.max(Math.max(1, min), max)));
            }
        }
        List<String> exclude = new ArrayList<>();
        if (o.has("exclude")) o.getAsJsonArray("exclude").forEach(e -> { if (!e.isJsonNull()) exclude.add(e.getAsString()); });
        if (entries.isEmpty()) throw new IllegalArgumentException("\"entries\" is empty");
        return new Pool(name, entries, exclude);
    }

    /** The items of a pool, worked out once (tags are known by then) and kept until the next reload. */
    public static Resolved resolve(String name) {
        synchronized (resolved) {
            Resolved r = resolved.get(name);
            if (r != null) return r;
            Pool pool = pools.get(name);
            r = pool == null ? new Resolved(List.of(), new double[0], new int[0], new int[0]) : build(pool);
            resolved.put(name, r);
            return r;
        }
    }

    private static Resolved build(Pool pool) {
        Set<Item> excluded = new LinkedHashSet<>();
        for (String m : pool.exclude()) excluded.addAll(expand(m));
        List<Item> items = new ArrayList<>();
        List<Double> weights = new ArrayList<>();
        List<int[]> counts = new ArrayList<>();
        for (Entry e : pool.entries()) {
            List<Item> matched = new ArrayList<>(expand(e.match()));
            matched.removeIf(excluded::contains);
            if (matched.isEmpty() || e.weight() <= 0) continue;
            double each = e.weight() / matched.size();
            for (Item item : matched) {
                items.add(item);
                weights.add(each);
                counts.add(new int[]{e.min(), e.max()});
            }
        }
        double[] cumulative = new double[items.size()];
        int[] min = new int[items.size()], max = new int[items.size()];
        double sum = 0;
        for (int i = 0; i < items.size(); i++) {
            sum += weights.get(i);
            cumulative[i] = sum;
            min[i] = counts.get(i)[0];
            max[i] = Math.min(counts.get(i)[1], new ItemStack(items.get(i)).getMaxStackSize() * 64);
        }
        return new Resolved(List.copyOf(items), cumulative, min, max);
    }

    /** "*", "modid:*" (* anywhere stands for any text), "#tag" or an item id; unknown ones give nothing. */
    static Set<Item> expand(String match) {
        Set<Item> out = new LinkedHashSet<>();
        String m = match.trim();
        if (m.equals("*")) {
            for (Item item : BuiltInRegistries.ITEM) if (item != Items.AIR) out.add(item);
        } else if (m.startsWith("#")) {
            BuiltInRegistries.ITEM.getTag(TagKey.create(Registries.ITEM, VersionCompat.id(m.substring(1))))
                    .ifPresent(set -> set.forEach(holder -> out.add(holder.value())));
        } else if (m.contains("*")) {
            // "modid:*", "*:*_spawn_egg", "minecraft:*_wool": * stands for any text
            java.util.regex.Pattern pattern = java.util.regex.Pattern.compile(java.util.Arrays.stream(m.split("\\*", -1))
                    .map(java.util.regex.Pattern::quote).collect(java.util.stream.Collectors.joining(".*")));
            for (ResourceLocation id : BuiltInRegistries.ITEM.keySet()) {
                if (pattern.matcher(id.toString()).matches()) out.add(BuiltInRegistries.ITEM.get(id));
            }
        } else {
            BuiltInRegistries.ITEM.getOptional(VersionCompat.id(m)).ifPresent(out::add);
        }
        out.remove(Items.AIR);
        return out;
    }

    private static String bundled(String file) throws IOException {
        try (InputStream in = Pools.class.getResourceAsStream("/" + RandomDrop.MOD_ID + "/" + file)) {
            if (in == null) throw new IOException(file + " is missing from the jar");
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
