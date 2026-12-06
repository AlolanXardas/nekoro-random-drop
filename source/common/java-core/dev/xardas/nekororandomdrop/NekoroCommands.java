package dev.xardas.nekororandomdrop;

import java.util.Map;
import java.util.function.Function;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.tree.CommandNode;
import com.mojang.logging.LogUtils;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

/**
 * The shared command layout of the Nekoro mods (user, 2026-12-05). Every command exists as
 * /n <command> and /nekoro <mod> <command>; player commands also as a plain /<command> when no other mod has that
 * name. With the space, typing "/n " suggests only Nekoro commands (user: /n border sat among other mods' /n... ones). /nekoro, /n, /nekoro help and /n help list the commands of every Nekoro mod, /nekoro <mod> [help] those of
 * one mod, built from the command tree itself, so the mods need no shared library and each one carries this same
 * copy (keep the copies identical). Brigadier merges nodes of the same name, so all mods can add to /nekoro and /n;
 * permissions go on the commands, never on those shared nodes.
 */
public final class NekoroCommands {
    private NekoroCommands() { }

    /** tree builds the whole command under the given literal name (called once per form). */
    public static void register(CommandDispatcher<CommandSourceStack> dispatcher, String mod, String name, boolean plain,
                                Function<String, LiteralArgumentBuilder<CommandSourceStack>> tree) {
        dispatcher.register(Commands.literal("nekoro").executes(NekoroCommands::helpAll)
                .then(Commands.literal("help").executes(NekoroCommands::helpAll))
                .then(Commands.literal(mod).executes(c -> helpMod(c, mod))
                        .then(Commands.literal("help").executes(c -> helpMod(c, mod)))
                        .then(tree.apply(name))));
        dispatcher.register(Commands.literal("n").executes(NekoroCommands::helpAll)
                .then(Commands.literal("help").executes(NekoroCommands::helpAll))
                .then(tree.apply(name)));
        if (!plain) return;
        if (dispatcher.getRoot().getChild(name) == null) {
            dispatcher.register(tree.apply(name));
        } else {
            LogUtils.getLogger().warn("Another mod already has /{}; use /n {} or /nekoro {} {} instead", name, name, mod, name);
        }
    }

    private static int helpAll(CommandContext<CommandSourceStack> c) {
        CommandDispatcher<CommandSourceStack> dispatcher = c.getSource().getServer().getCommands().getDispatcher();
        CommandNode<CommandSourceStack> nekoro = dispatcher.getRoot().getChild("nekoro");
        MutableComponent out = Component.literal("Commands of the Nekoro mods:").withStyle(ChatFormatting.GOLD);
        int count = 0;
        for (CommandNode<CommandSourceStack> mod : nekoro.getChildren()) {
            if (!mod.getName().equals("help")) count += append(out, dispatcher, mod, c.getSource(), true);
        }
        if (count == 0) out.append(Component.literal("\nNone you can use.").withStyle(ChatFormatting.GRAY));
        c.getSource().sendSuccess(() -> out, false);
        return count;
    }

    private static int helpMod(CommandContext<CommandSourceStack> c, String mod) {
        CommandDispatcher<CommandSourceStack> dispatcher = c.getSource().getServer().getCommands().getDispatcher();
        MutableComponent out = Component.literal("Commands of Nekoro " + mod + ", also as /nekoro " + mod + " <command>:")
                .withStyle(ChatFormatting.GOLD);
        int count = append(out, dispatcher, dispatcher.getRoot().getChild("nekoro").getChild(mod), c.getSource(), false);
        if (count == 0) out.append(Component.literal("\nNone you can use.").withStyle(ChatFormatting.GRAY));
        c.getSource().sendSuccess(() -> out, false);
        return count;
    }

    /** One line per command of a mod: "/n skills [<player>|xp]", with the plain name and the long form. */
    private static int append(MutableComponent out, CommandDispatcher<CommandSourceStack> dispatcher,
                              CommandNode<CommandSourceStack> mod, CommandSourceStack source, boolean header) {
        Map<CommandNode<CommandSourceStack>, String> usage = dispatcher.getSmartUsage(mod, source);
        int count = 0;
        for (Map.Entry<CommandNode<CommandSourceStack>, String> e : usage.entrySet()) {
            String name = e.getKey().getName();
            if (name.equals("help")) continue;
            if (count++ == 0 && header) {
                out.append(Component.literal("\n" + mod.getName() + ", also as /nekoro " + mod.getName() + " <command>:")
                        .withStyle(ChatFormatting.YELLOW));
            }
            // the mod node runs its help, so Brigadier writes every command under it as optional: "[skills] ..."
            String line = e.getValue();
            if (line.startsWith("[" + name + "]")) line = name + line.substring(name.length() + 2);
            out.append(Component.literal("\n  /n " + line).withStyle(ChatFormatting.WHITE));
            CommandNode<CommandSourceStack> plain = dispatcher.getRoot().getChild(name);
            if (plain != null && plain.canUse(source)) {
                out.append(Component.literal("  or /" + name).withStyle(ChatFormatting.GRAY));
            }
        }
        return count;
    }
}
