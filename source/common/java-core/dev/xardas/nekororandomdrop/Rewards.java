package dev.xardas.nekororandomdrop;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

import dev.xardas.nekororandomdrop.compat.VersionCompat;

/** Rolls a rule and hands out the items and xp. */
public final class Rewards {
    private static final Map<UUID, Map<Integer, Integer>> lastReward = new HashMap<>();

    private Rewards() { }

    static void clearCooldowns() {
        lastReward.clear();
    }

    public static void roll(Rule rule, ServerLevel level, Vec3 pos, ServerPlayer player, int bonusLevel,
                            Consumer<ItemEntity> drops) {
        roll(rule, level, pos, player, bonusLevel, 1, drops);
    }

    /**
     * @param bonusLevel   Fortune or Looting level, 0 when it does not apply
     * @param chanceFactor the rule's chance is multiplied by this (Silk Touch "bonus")
     * @param drops        where dropped items go (an event's drop list), or null to spawn them in the world
     */
    public static void roll(Rule rule, ServerLevel level, Vec3 pos, ServerPlayer player, int bonusLevel,
                            double chanceFactor, Consumer<ItemEntity> drops) {
        if (rule.playerOnly() && player == null) return;
        int now = level.getServer().getTickCount();
        if (rule.cooldown() > 0 && player != null) {
            Integer last = lastReward.computeIfAbsent(player.getUUID(), u -> new HashMap<>()).get(rule.index());
            if (last != null && now - last < rule.cooldown()) return;
        }
        RandomSource random = level.getRandom();
        double skill = RpgLink.factor(rule, player);
        if (skill <= 0) return;
        double chance = rule.chance() * chanceFactor * skill;
        if (rule.bonus() == Rule.Bonus.CHANCE) chance *= bonusLevel + 1;
        if (random.nextDouble() >= chance) return;
        if (rule.cooldown() > 0 && player != null) lastReward.get(player.getUUID()).put(rule.index(), now);

        // same formula as vanilla ore drops, so any level works (modded enchantments go up to 255)
        int multiplier = rule.bonus() == Rule.Bonus.MULTIPLY && bonusLevel > 0
                ? Math.max(0, random.nextInt(bonusLevel + 2) - 1) + 1 : 1;
        if (rule.item() != null) {
            give(rule, level, pos, player, new ItemStack(rule.item()), (long) rule.count() * multiplier, drops);
        } else if (rule.pool() != null) {
            Pools.Resolved pool = Pools.resolve(rule.pool());
            if (!pool.isEmpty()) {
                for (int i = 0; i < rule.count(); i++) {
                    ItemStack stack = pool.pick(random);
                    give(rule, level, pos, player, stack, (long) stack.getCount() * multiplier, drops);
                }
            }
        } else if (rule.pokemon() != null) {
            for (int i = 0; i < rule.count(); i++) PokemonSpawner.spawn(rule.pokemon(), level, pos, player, random);
        } else if (!rule.mobs().isEmpty()) {
            net.minecraft.core.BlockPos at = net.minecraft.core.BlockPos.containing(pos.x, pos.y - 0.5, pos.z);
            for (int i = 0; i < rule.count(); i++) {
                rule.mobs().get(random.nextInt(rule.mobs().size())).spawn(level, at, net.minecraft.world.entity.MobSpawnType.EVENT);
            }
        } else if (rule.lootTable() != null) {
            for (int i = 0; i < rule.count(); i++) {
                for (ItemStack stack : VersionCompat.lootTable(level, rule.lootTable(), pos, player)) {
                    give(rule, level, pos, player, stack, (long) stack.getCount() * multiplier, drops);
                }
            }
        }
        if (rule.xp() > 0) {
            // always as orbs: xp given directly would skip Mending
            ExperienceOrb.award(level, rule.toInventory() && player != null ? player.position() : pos, rule.xp());
        }
    }

    /** Hands out {@code count} of {@code stack} (its components kept), in stacks of the allowed size. */
    private static void give(Rule rule, ServerLevel level, Vec3 pos, ServerPlayer player, ItemStack stack, long count,
                             Consumer<ItemEntity> drops) {
        if (stack.isEmpty()) return;
        int max = stack.getMaxStackSize();
        while (count > 0) {
            ItemStack part = stack.copyWithCount((int) Math.min(count, max));
            count -= part.getCount();
            if (rule.toInventory() && player != null) {
                // whatever does not fit is dropped at the player's feet
                player.getInventory().placeItemBackInInventory(part);
            } else {
                ItemEntity entity = new ItemEntity(level, pos.x, pos.y, pos.z, part);
                entity.setDefaultPickUpDelay();
                if (drops != null) drops.accept(entity);
                else level.addFreshEntity(entity);
            }
        }
    }
}
