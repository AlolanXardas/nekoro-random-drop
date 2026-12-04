package dev.xardas.nekororandomdrop;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * "spawn_pokemon" rules (user, 2026-12-03: Rock, Ground and Steel Pokemon from mined stone): a wild Pokemon of one of
 * the given types appears at the block. Only basic species (no pre-evolution), never legendary, mythical, ultra beast
 * or paradox Pokemon. Cobblemon is reached by reflection, so Random Drop works without it.
 */
final class PokemonSpawner {
    private static final Set<String> EXCLUDED_LABELS = Set.of("legendary", "mythical", "ultra_beast", "paradox");

    private static boolean tried;
    private static Method implemented, typesOf, labelsOf, preEvolution, idOf, typeName, parse, createEntity;
    private static Object companion;

    private PokemonSpawner() { }

    private static synchronized boolean init() {
        if (tried) return parse != null;
        tried = true;
        try {
            ClassLoader loader = PokemonSpawner.class.getClassLoader();
            Class<?> speciesList = Class.forName("com.cobblemon.mod.common.api.pokemon.PokemonSpecies", true, loader);
            Class<?> species = Class.forName("com.cobblemon.mod.common.pokemon.Species", true, loader);
            Class<?> type = Class.forName("com.cobblemon.mod.common.api.types.ElementalType", true, loader);
            Class<?> properties = Class.forName("com.cobblemon.mod.common.api.pokemon.PokemonProperties", true, loader);
            implemented = speciesList.getMethod("getImplemented");
            typesOf = species.getMethod("getTypes");
            labelsOf = species.getMethod("getLabels");
            preEvolution = species.getMethod("getPreEvolution");
            idOf = species.getMethod("getResourceIdentifier");
            typeName = type.getMethod("getName");
            companion = properties.getField("Companion").get(null);
            createEntity = properties.getMethod("createEntity", Level.class);
            parse = companion.getClass().getMethod("parse", String.class);
        } catch (Throwable t) {
            RandomDrop.LOGGER.warn("Cobblemon found, but Random Drop cannot spawn Pokemon", t);
            parse = null;
        }
        return parse != null;
    }

    /** The species ids a rule can spawn. */
    static List<String> species(Set<String> types) {
        List<String> out = new ArrayList<>();
        if (!init()) return out;
        try {
            for (Object s : (Iterable<?>) implemented.invoke(null)) {
                if (preEvolution.invoke(s) != null) continue;
                boolean excluded = false;
                for (Object label : (Iterable<?>) labelsOf.invoke(s)) {
                    if (EXCLUDED_LABELS.contains(label.toString().toLowerCase(Locale.ROOT))) excluded = true;
                }
                if (excluded) continue;
                for (Object t : (Iterable<?>) typesOf.invoke(s)) {
                    if (types.contains(((String) typeName.invoke(t)).toLowerCase(Locale.ROOT))) {
                        out.add(idOf.invoke(s).toString());
                        break;
                    }
                }
            }
        } catch (Throwable t) {
            RandomDrop.LOGGER.warn("Could not list Cobblemon species", t);
        }
        return out;
    }

    static void spawn(Rule.PokemonSpawn spawn, ServerLevel level, Vec3 pos, ServerPlayer player, RandomSource random) {
        List<String> species = species(spawn.types());
        if (species.isEmpty()) return;
        String id = species.get(random.nextInt(species.size()));
        int pokemonLevel = spawn.minLevel() + random.nextInt(spawn.maxLevel() - spawn.minLevel() + 1);
        try {
            Object properties = parse.invoke(companion, "species=" + id + " level=" + pokemonLevel);
            Entity entity = (Entity) createEntity.invoke(properties, level);
            entity.moveTo(pos.x, pos.y - 0.5, pos.z, random.nextFloat() * 360, 0);
            level.addFreshEntity(entity);
        } catch (Throwable t) {
            RandomDrop.LOGGER.warn("Could not spawn {}", id, t);
        }
    }
}
