package dev.xardas.nekororandomdrop;

import java.lang.reflect.Method;
import java.util.Map;

import net.minecraft.server.level.ServerPlayer;

/**
 * Skill levels of Nekoro RPG for "skill_level" and "skill_bonus" rules, read through its RpgApi by reflection, so
 * Random Drop does not need RPG. Without RPG both fields are ignored.
 */
public final class RpgLink {
    private static boolean looked;
    private static Method xp, level;

    private RpgLink() { }

    public static boolean present() {
        if (!looked) {
            looked = true;
            try {
                Class<?> api = Class.forName("dev.xardas.nekororpg.api.RpgApi");
                xp = api.getMethod("xp", ServerPlayer.class, String.class);
                level = api.getMethod("level", double.class);
            } catch (ReflectiveOperationException | LinkageError e) {
                xp = null;
                level = null;
            }
        }
        return xp != null;
    }

    /** The player's level in a skill (mining, woodcutting...), 0 when it cannot be read. */
    public static int level(ServerPlayer player, String skill) {
        if (!present() || player == null) return 0;
        try {
            return (int) level.invoke(null, (double) xp.invoke(null, player, skill));
        } catch (ReflectiveOperationException | RuntimeException e) {
            return 0;
        }
    }

    /**
     * What the rule's skill fields do to its chance: 0 when a "skill_level" is not reached (or there is no player to
     * check), otherwise 1 + every "skill_bonus" x the player's level in that skill.
     */
    public static double factor(Rule rule, ServerPlayer player) {
        if ((rule.skillLevels().isEmpty() && rule.skillBonus().isEmpty()) || !present()) return 1;
        if (player == null) return rule.skillLevels().isEmpty() ? 1 : 0;
        for (Map.Entry<String, Integer> e : rule.skillLevels().entrySet()) {
            if (level(player, e.getKey()) < e.getValue()) return 0;
        }
        double factor = 1;
        for (Map.Entry<String, Double> e : rule.skillBonus().entrySet()) {
            factor += e.getValue() * level(player, e.getKey());
        }
        return Math.max(0, factor);
    }
}
