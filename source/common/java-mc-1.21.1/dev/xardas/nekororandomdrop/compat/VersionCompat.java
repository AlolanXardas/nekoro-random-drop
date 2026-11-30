package dev.xardas.nekororandomdrop.compat;

import java.util.HashMap;
import java.util.Map;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.SpawnEggItem;
import net.minecraft.world.item.Tier;
import net.minecraft.world.item.TieredItem;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;

/** Minecraft 1.21.1: enchantments are data-driven, resource locations are parsed with ResourceLocation.parse. */
public final class VersionCompat {
    private static Map<EntityType<?>, Item> spawnEggs;

    private VersionCompat() { }

    public static ResourceLocation id(String text) {
        return ResourceLocation.parse(text);
    }

    public static int fortune(ServerLevel level, ItemStack tool) {
        return enchantment(level, Enchantments.FORTUNE, tool);
    }

    public static int silkTouch(ServerLevel level, ItemStack tool) {
        return enchantment(level, Enchantments.SILK_TOUCH, tool);
    }

    public static int looting(ServerLevel level, DamageSource source) {
        return enchantment(level, Enchantments.LOOTING, source.getWeaponItem());
    }

    private static int enchantment(ServerLevel level, ResourceKey<Enchantment> key, ItemStack stack) {
        if (stack == null || stack.isEmpty()) return 0;
        return level.registryAccess().registryOrThrow(Registries.ENCHANTMENT).getHolder(key)
                .map(holder -> EnchantmentHelper.getItemEnchantmentLevel(holder, stack))
                .orElse(0);
    }

    /** The weapon that killed, or an empty stack. */
    public static ItemStack weapon(DamageSource source) {
        ItemStack weapon = source.getWeaponItem();
        return weapon == null ? ItemStack.EMPTY : weapon;
    }

    /**
     * Whether the item is at least this tier. Tiered items (tools and weapons, modded ones too) are compared
     * through the blocks their tier cannot mine: iron means it can mine diamond ore, diamond means obsidian.
     * Other items count only if they are the right tool for that block.
     */
    public static boolean meetsTool(ItemStack stack, String tier) {
        if (stack == null || stack.isEmpty()) return false;
        BlockState reference = switch (tier) {
            case "stone" -> Blocks.IRON_ORE.defaultBlockState();
            case "iron" -> Blocks.DIAMOND_ORE.defaultBlockState();
            case "diamond", "netherite" -> Blocks.OBSIDIAN.defaultBlockState();
            default -> Blocks.STONE.defaultBlockState();
        };
        if (stack.getItem() instanceof TieredItem tiered) {
            Tier itemTier = tiered.getTier();
            if (tier.equals("netherite")) return itemTier.getIncorrectBlocksForDrops().equals(BlockTags.INCORRECT_FOR_NETHERITE_TOOL);
            return !reference.is(itemTier.getIncorrectBlocksForDrops());
        }
        return stack.isCorrectToolForDrops(reference);
    }

    /** Any spawn egg item for this entity, modded ones included. */
    public static Item spawnEgg(EntityType<?> type) {
        if (spawnEggs == null) {
            Map<EntityType<?>, Item> eggs = new HashMap<>();
            for (Item item : BuiltInRegistries.ITEM) {
                if (item instanceof SpawnEggItem egg) eggs.putIfAbsent(egg.getType(new ItemStack(item)), item);
            }
            spawnEggs = eggs;
        }
        return spawnEggs.get(type);
    }

    private static final java.util.Set<ResourceLocation> BROKEN_TABLES = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * One roll of a loot table, as if a chest were opened at {@code pos} by the player. Unknown tables give nothing;
     * tables that need more than a chest (a block or a killed mob) give nothing and are named once in the log.
     */
    public static java.util.List<ItemStack> lootTable(ServerLevel level, ResourceLocation id, net.minecraft.world.phys.Vec3 pos,
                                                      net.minecraft.server.level.ServerPlayer player) {
        net.minecraft.world.level.storage.loot.LootTable table = level.getServer().reloadableRegistries()
                .getLootTable(ResourceKey.create(Registries.LOOT_TABLE, id));
        if (table == net.minecraft.world.level.storage.loot.LootTable.EMPTY) return java.util.List.of();
        try {
            net.minecraft.world.level.storage.loot.LootParams.Builder params = new net.minecraft.world.level.storage.loot.LootParams.Builder(level)
                    .withParameter(net.minecraft.world.level.storage.loot.parameters.LootContextParams.ORIGIN, pos);
            if (player != null) {
                params.withParameter(net.minecraft.world.level.storage.loot.parameters.LootContextParams.THIS_ENTITY, player)
                        .withLuck(player.getLuck());
            }
            return table.getRandomItems(params.create(net.minecraft.world.level.storage.loot.parameters.LootContextParamSets.CHEST));
        } catch (RuntimeException e) {
            if (BROKEN_TABLES.add(id)) {
                dev.xardas.nekororandomdrop.RandomDrop.LOGGER.warn("Loot table {} cannot be used like a chest: {}", id, e.getMessage());
            }
            return java.util.List.of();
        }
    }
}
