package dev.xardas.nekororandomdrop;

import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.stream.JsonReader;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;

import dev.xardas.nekororandomdrop.compat.VersionCompat;

/**
 * Reads config/Nekoro/RandomDrop/rules.json and the pools in config/Nekoro/RandomDrop/pools (config/Nekoro holds the
 * configs of all Nekoro mods). Comments are allowed.
 */
public final class RuleConfig {
    public static final String FILE_NAME = "rules.json";

    private static Path configDir = Path.of("config");

    private static List<Rule> all = List.of();
    private static Map<Rule.Source, List<Rule>> bySource = new EnumMap<>(Rule.Source.class);
    private static double silkTouchBonusPerLevel = 1;

    public record Result(int loaded, int skipped, int pools) { }

    private record Read(int skipped, double silkTouchBonusPerLevel) { }

    private RuleConfig() { }

    /** Called by the loader entry point with its config folder. */
    public static void init(Path dir) {
        configDir = dir;
    }

    public static List<Rule> all() {
        return all;
    }

    public static List<Rule> rules(Rule.Source source) {
        return bySource.getOrDefault(source, List.of());
    }

    /** Chance factor of a "silk_touch": "bonus" rule: level I is 1, every level above adds silk_touch_bonus_per_level. */
    public static double silkTouchFactor(int level) {
        return level <= 1 ? 1 : 1 + silkTouchBonusPerLevel * (level - 1);
    }

    /** Reads the file and makes its rules active. */
    public static Result load() {
        List<Rule> loaded = new ArrayList<>();
        Read read = read(loaded);
        int skipped = read.skipped();
        Map<Rule.Source, List<Rule>> grouped = new EnumMap<>(Rule.Source.class);
        for (Rule rule : loaded) grouped.computeIfAbsent(rule.source(), s -> new ArrayList<>()).add(rule);
        all = List.copyOf(loaded);
        bySource = grouped;
        silkTouchBonusPerLevel = read.silkTouchBonusPerLevel();
        Rewards.clearCooldowns();
        RandomDrop.LOGGER.info("Loaded {} random drop rules ({} skipped) and {} pools", loaded.size(), skipped, Pools.names().size());
        return new Result(loaded.size(), skipped, Pools.names().size());
    }

    /** Reads the file without touching the active rules (used by the JEI tab). */
    public static List<Rule> readOnly() {
        List<Rule> rules = new ArrayList<>();
        read(rules);
        return rules;
    }

    /** Fills {@code loaded} from the file, creating it first if missing. */
    private static Read read(List<Rule> loaded) {
        Path folder = configDir.resolve("Nekoro").resolve("RandomDrop");
        Path path = folder.resolve(FILE_NAME);
        Pools.load(folder.resolve("pools"));
        int skipped = 0;
        double silkBonus = 1;
        try {
            if (Files.notExists(path)) {
                Files.createDirectories(path.getParent());
                Files.writeString(path, defaultConfig(), StandardCharsets.UTF_8);
            }
            JsonObject root;
            try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                JsonReader json = new JsonReader(reader);
                json.setLenient(true);
                root = JsonParser.parseReader(json).getAsJsonObject();
            }
            if (root.has("silk_touch_bonus_per_level")) silkBonus = Math.max(0, root.get("silk_touch_bonus_per_level").getAsDouble());
            JsonArray rules = root.getAsJsonArray("rules");
            if (rules != null) {
                for (JsonElement element : rules) {
                    if (element.isJsonNull()) continue; // a comma after the last rule
                    try {
                        loaded.add(parse(loaded.size(), element.getAsJsonObject()));
                    } catch (MissingMod e) {
                        // a rule for a mod that is not installed (e.g. Nekoro Gear ores): left out without a warning
                    } catch (RuntimeException e) {
                        skipped++;
                        RandomDrop.LOGGER.warn("Skipping rule {} in {}: {}", loaded.size() + skipped, FILE_NAME, e.getMessage());
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            RandomDrop.LOGGER.error("Could not read {}, no random drops are active", FILE_NAME, e);
        }
        return new Read(skipped, silkBonus);
    }

    /** Thrown for a rule whose item belongs to a mod that is not installed. */
    private static final class MissingMod extends RuntimeException {
        MissingMod() {
            super(null, null, false, false);
        }
    }

    private static final Map<String, Boolean> NAMESPACES = new java.util.concurrent.ConcurrentHashMap<>();

    /** Whether any item of this namespace exists, i.e. whether that mod is installed (items do not change after start). */
    private static boolean hasNamespace(String namespace) {
        return NAMESPACES.computeIfAbsent(namespace,
                ns -> BuiltInRegistries.ITEM.keySet().stream().anyMatch(key -> key.getNamespace().equals(ns)));
    }

    /** The file written on first start, kept in the jar so it is easy to read and edit. */
    private static String defaultConfig() throws IOException {
        try (InputStream in = RuleConfig.class.getResourceAsStream("/" + RandomDrop.MOD_ID + "/default_config.json")) {
            if (in == null) throw new IOException("default_config.json is missing from the jar");
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static Rule parse(int index, JsonObject o) {
        Rule.Source source = Rule.Source.valueOf(string(o, "source", null).toUpperCase(Locale.ROOT));
        Set<ResourceLocation> ids = new HashSet<>();
        List<ResourceLocation> tags = new ArrayList<>();
        for (String m : strings(o, "match")) {
            if (m.startsWith("#")) tags.add(VersionCompat.id(m.substring(1)));
            else ids.add(VersionCompat.id(m));
        }
        boolean pokemon = source == Rule.Source.POKEMON_KILL || source == Rule.Source.POKEMON_CATCH;
        if (!pokemon && ids.isEmpty() && tags.isEmpty()) throw new IllegalArgumentException("\"match\" is required for " + source);
        if (pokemon && !tags.isEmpty()) throw new IllegalArgumentException("pokemon rules match species ids, not tags");
        Set<String> types = new HashSet<>();
        for (String t : strings(o, "type")) types.add(t.toLowerCase(Locale.ROOT));

        Item item = null;
        String itemId = string(o, "item", "");
        if (!itemId.isEmpty()) {
            ResourceLocation id = VersionCompat.id(itemId);
            if (!BuiltInRegistries.ITEM.containsKey(id) && !hasNamespace(id.getNamespace())) throw new MissingMod();
            item = BuiltInRegistries.ITEM.getOptional(id).orElseThrow(() -> new IllegalArgumentException("unknown item " + id));
        }
        String pool = o.has("pool") ? o.get("pool").getAsString().toLowerCase(Locale.ROOT) : null;
        if (pool != null && !Pools.exists(pool)) throw new IllegalArgumentException("no pool " + pool + " in RandomDrop/pools");
        ResourceLocation lootTable = o.has("loot_table") ? VersionCompat.id(o.get("loot_table").getAsString()) : null;
        Rule.PokemonSpawn spawnPokemon = null;
        if (o.has("spawn_pokemon")) {
            // a rule for Cobblemon is skipped quietly without it, like items of missing mods
            if (!hasNamespace("cobblemon")) throw new MissingMod();
            JsonObject p = o.getAsJsonObject("spawn_pokemon");
            Set<String> pokemonTypes = new HashSet<>();
            for (String t : strings(p, "types")) pokemonTypes.add(t.toLowerCase(Locale.ROOT));
            if (pokemonTypes.isEmpty()) throw new IllegalArgumentException("\"spawn_pokemon\" needs \"types\"");
            int min = 5, max = 20;
            if (p.has("level")) {
                JsonElement l = p.get("level");
                if (l.isJsonArray()) {
                    min = l.getAsJsonArray().get(0).getAsInt();
                    max = l.getAsJsonArray().get(l.getAsJsonArray().size() - 1).getAsInt();
                } else {
                    min = max = l.getAsInt();
                }
            }
            min = Math.max(1, Math.min(100, min));
            max = Math.max(min, Math.min(100, max));
            spawnPokemon = new Rule.PokemonSpawn(Set.copyOf(pokemonTypes), min, max);
        }
        // "spawn_mob": one mob of the list appears (user, 2026-12-03)
        List<net.minecraft.world.entity.EntityType<?>> mobs = new ArrayList<>();
        for (String m : strings(o, "spawn_mob")) {
            ResourceLocation id = VersionCompat.id(m);
            if (!BuiltInRegistries.ENTITY_TYPE.containsKey(id)) {
                if (!hasNamespace(id.getNamespace())) throw new MissingMod();
                throw new IllegalArgumentException("unknown mob " + id);
            }
            mobs.add(BuiltInRegistries.ENTITY_TYPE.get(id));
        }
        int gives = (item != null ? 1 : 0) + (pool != null ? 1 : 0) + (lootTable != null ? 1 : 0) + (spawnPokemon != null ? 1 : 0)
                + (mobs.isEmpty() ? 0 : 1);
        if (gives > 1) throw new IllegalArgumentException("use only one of \"item\", \"pool\", \"loot_table\", \"spawn_pokemon\" and \"spawn_mob\"");
        int xp = o.has("xp") ? o.get("xp").getAsInt() : 0;
        if (gives == 0 && xp <= 0) throw new IllegalArgumentException("rule gives nothing: set \"item\", \"pool\", \"loot_table\", \"spawn_pokemon\", \"spawn_mob\" or \"xp\"");

        int minY = o.has("min_y") ? o.get("min_y").getAsInt() : Integer.MIN_VALUE;
        int maxY = o.has("max_y") ? o.get("max_y").getAsInt() : Integer.MAX_VALUE;
        if (minY > maxY) throw new IllegalArgumentException("\"min_y\" is higher than \"max_y\"");
        Set<ResourceLocation> dimensions = new HashSet<>();
        for (String d : strings(o, "dimension")) dimensions.add(VersionCompat.id(d));
        Set<ResourceLocation> biomeIds = new HashSet<>();
        List<ResourceLocation> biomeTags = new ArrayList<>();
        for (String b : strings(o, "biome")) {
            if (b.startsWith("#")) biomeTags.add(VersionCompat.id(b.substring(1)));
            else biomeIds.add(VersionCompat.id(b));
        }

        String minTool = o.has("min_tool") ? o.get("min_tool").getAsString().toLowerCase(Locale.ROOT) : null;
        if ("gold".equals(minTool)) minTool = "wood";
        if (minTool != null && !Rule.TOOL_TIERS.contains(minTool)) throw new IllegalArgumentException("unknown min_tool " + minTool);

        List<Rule.ToolBonus> toolBonus = new ArrayList<>();
        if (o.has("tool_bonus")) {
            for (Map.Entry<String, JsonElement> e : o.getAsJsonObject("tool_bonus").entrySet()) {
                boolean tag = e.getKey().startsWith("#");
                toolBonus.add(new Rule.ToolBonus(VersionCompat.id(tag ? e.getKey().substring(1) : e.getKey()), tag,
                        Math.max(0, e.getValue().getAsDouble())));
            }
        }

        Map<String, Integer> skillLevels = new java.util.LinkedHashMap<>();
        if (o.has("skill_level")) {
            for (Map.Entry<String, JsonElement> e : o.getAsJsonObject("skill_level").entrySet()) {
                skillLevels.put(e.getKey().toLowerCase(Locale.ROOT), Math.max(0, e.getValue().getAsInt()));
            }
        }
        Map<String, Double> skillBonus = new java.util.LinkedHashMap<>();
        if (o.has("skill_bonus")) {
            for (Map.Entry<String, JsonElement> e : o.getAsJsonObject("skill_bonus").entrySet()) {
                skillBonus.put(e.getKey().toLowerCase(Locale.ROOT), e.getValue().getAsDouble());
            }
        }

        return new Rule(index, source, ids, tags, types, item, pool, lootTable,
                o.has("count") ? Math.max(1, o.get("count").getAsInt()) : 1,
                o.has("chance") ? o.get("chance").getAsDouble() : 1.0,
                xp,
                Rule.Bonus.valueOf(string(o, "bonus", "multiply").toUpperCase(Locale.ROOT)),
                silkTouch(o),
                !o.has("player_only") || o.get("player_only").getAsBoolean(),
                o.has("to_inventory") && o.get("to_inventory").getAsBoolean(),
                o.has("cooldown") ? Math.max(0, o.get("cooldown").getAsInt()) : 0,
                minY, maxY, dimensions, biomeIds, biomeTags, minTool, List.copyOf(toolBonus),
                Map.copyOf(skillLevels), Map.copyOf(skillBonus), spawnPokemon, List.copyOf(mobs));
    }

    /** true, false or "bonus". */
    private static Rule.SilkTouch silkTouch(JsonObject o) {
        if (!o.has("silk_touch")) return Rule.SilkTouch.NO;
        String value = o.get("silk_touch").getAsString().toLowerCase(Locale.ROOT);
        return switch (value) {
            case "true" -> Rule.SilkTouch.YES;
            case "false" -> Rule.SilkTouch.NO;
            case "bonus" -> Rule.SilkTouch.BONUS;
            default -> throw new IllegalArgumentException("\"silk_touch\" must be true, false or \"bonus\", not " + value);
        };
    }

    private static String string(JsonObject o, String key, String fallback) {
        if (!o.has(key)) {
            if (fallback == null) throw new IllegalArgumentException("\"" + key + "\" is required");
            return fallback;
        }
        return o.get(key).getAsString();
    }

    /** A single string or a list of strings. */
    private static List<String> strings(JsonObject o, String key) {
        List<String> out = new ArrayList<>();
        if (!o.has(key)) return out;
        JsonElement e = o.get(key);
        if (e.isJsonArray()) e.getAsJsonArray().forEach(x -> out.add(x.getAsString()));
        else out.add(e.getAsString());
        return out;
    }
}
