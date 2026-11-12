package com.mimic.nav;

import com.mimic.motion.HumanLook;
import com.mimic.motion.HumanModel;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.IdentifierArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.Vec3;

import java.util.function.Consumer;

/**
 * Client commands:
 * <pre>
 *   /mimic goto &lt;x&gt; &lt;y&gt; &lt;z&gt; [walk|sprint] [safe|normal|bold]
 *   /mimic goto block &lt;id&gt; [walk|sprint] [safe|normal|bold]   nearest one, then look at it
 *   /mimic route &lt;x&gt; &lt;y&gt; &lt;z&gt; [safe|normal|bold]               plan only: summary + particles
 *   /mimic risk                                              assess where you stand
 *   /mimic profile [safe|normal|bold]                        default risk profile
 *   /mimic showpath                                          toggle route particles while walking
 *   /mimic look &lt;x&gt; &lt;y&gt; &lt;z&gt;   /mimic stop   /mimic reloadmodel
 * </pre>
 * Coordinates accept ~ and ~n.
 */
public final class NavCommands {

    private static final SimpleCommandExceptionType BAD_COORD =
            new SimpleCommandExceptionType(Component.literal("Coordinates must be numbers, ~ or ~n"));

    private NavCommands() {}

    @FunctionalInterface
    interface Run {
        int run(CommandContext<FabricClientCommandSource> c, Navigator.Speed s, RiskProfile p) throws CommandSyntaxException;
    }

    public static void register() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> dispatcher.register(
                ClientCommands.literal("mimic")
                        .then(ClientCommands.literal("goto")
                                .then(ClientCommands.literal("block").then(withOpts(
                                        ClientCommands.argument("block", IdentifierArgument.id())
                                                .suggests((c, b) -> SharedSuggestionProvider.suggestResource(BuiltInRegistries.BLOCK.keySet(), b)),
                                        NavCommands::runGotoBlock)))
                                .then(xyz(withOpts(ClientCommands.argument("z", StringArgumentType.word()), NavCommands::runGoto))))
                        .then(ClientCommands.literal("route")
                                .then(xyz(withOpts(ClientCommands.argument("z", StringArgumentType.word()), NavCommands::runRoute))))
                        .then(ClientCommands.literal("risk").executes(NavCommands::runRisk))
                        .then(profileCmd())
                        .then(ClientCommands.literal("showpath").executes(c -> {
                            boolean on = Navigator.toggleShowPath();
                            say("Route particles " + (on ? "on" : "off"));
                            return 1;
                        }))
                        .then(ClientCommands.literal("look").then(xyz(
                                ClientCommands.argument("z", StringArgumentType.word()).executes(NavCommands::runLook))))
                        .then(ClientCommands.literal("stop").executes(c -> {
                            Navigator.stop(null);
                            HumanLook.cancel();
                            say("stopped");
                            return 1;
                        }))
                        .then(ClientCommands.literal("reloadmodel").executes(c -> {
                            HumanModel.reload();
                            say("model reloaded: " + HumanModel.get().templates.size() + " look templates");
                            return 1;
                        }))));
    }

    private static LiteralArgumentBuilder<FabricClientCommandSource> profileCmd() {
        LiteralArgumentBuilder<FabricClientCommandSource> n = ClientCommands.literal("profile").executes(c -> {
            say("Risk profile: " + Navigator.defaultProfile().name().toLowerCase() + "  (safe | normal | bold)");
            return 1;
        });
        for (RiskProfile p : RiskProfile.values()) {
            n.then(ClientCommands.literal(p.name().toLowerCase()).executes(c -> {
                Navigator.setDefaultProfile(p);
                say("Risk profile set to " + p.name().toLowerCase());
                return 1;
            }));
        }
        return n;
    }

    /** node [walk|sprint] [safe|normal|bold], in any of those combinations. */
    private static <T extends ArgumentBuilder<FabricClientCommandSource, T>> T withOpts(T node, Run r) {
        node.executes(c -> r.run(c, Navigator.Speed.WALK, null));
        for (Navigator.Speed s : Navigator.Speed.values()) {
            LiteralArgumentBuilder<FabricClientCommandSource> lit = ClientCommands.literal(s.name().toLowerCase()).executes(c -> r.run(c, s, null));
            for (RiskProfile p : RiskProfile.values())
                lit.then(ClientCommands.literal(p.name().toLowerCase()).executes(c -> r.run(c, s, p)));
            node.then(lit);
        }
        for (RiskProfile p : RiskProfile.values())
            node.then(ClientCommands.literal(p.name().toLowerCase()).executes(c -> r.run(c, Navigator.Speed.WALK, p)));
        return node;
    }

    private static RequiredArgumentBuilder<FabricClientCommandSource, String> xyz(RequiredArgumentBuilder<FabricClientCommandSource, String> z) {
        return ClientCommands.argument("x", StringArgumentType.word())
                .then(ClientCommands.argument("y", StringArgumentType.word()).then(z));
    }

    // ------------------------------------------------------------------ handlers

    private static int runGoto(CommandContext<FabricClientCommandSource> c, Navigator.Speed s, RiskProfile p) throws CommandSyntaxException {
        BlockPos target = BlockPos.containing(parse(c));
        HumanLook.cancel();
        Navigator.start(Goal.block(target), s, p, feedback());
        return 1;
    }

    private static int runGotoBlock(CommandContext<FabricClientCommandSource> c, Navigator.Speed s, RiskProfile p) {
        Identifier id = c.getArgument("block", Identifier.class);
        if (!BuiltInRegistries.BLOCK.containsKey(id)) {
            say("Unknown block " + id);
            return 0;
        }
        Block block = BuiltInRegistries.BLOCK.getValue(id);
        LocalPlayer pl = Minecraft.getInstance().player;
        BlockPos found = nearest(pl.level(), pl.blockPosition(), block, 48, 24);
        if (found == null) {
            say("No " + id.getPath() + " within 48 blocks");
            return 0;
        }
        HumanLook.cancel();
        Navigator.start(Goal.reachBlock(found, 4.0, id.getPath()), s, p, feedback());
        return 1;
    }

    private static int runRoute(CommandContext<FabricClientCommandSource> c, Navigator.Speed s, RiskProfile p) throws CommandSyntaxException {
        BlockPos target = BlockPos.containing(parse(c));
        RiskProfile prof = p == null ? Navigator.defaultProfile() : p;
        Path path = Navigator.preview(Goal.block(target), prof);
        if (path.steps.size() < 2) {
            say("No route to " + target.toShortString() + " (" + prof.name().toLowerCase() + ")");
            return 0;
        }
        say(String.format("Route to %s (%s): %.0f m, %d steps, %s; planned in %d ms over %d nodes",
                target.toShortString(), prof.name().toLowerCase(), path.length(), path.steps.size(),
                path.complete ? "complete" : "partial (closest reachable point)", path.planMs, path.expanded));
        say(String.format("Moves: %d drops, %d jumps up, %d gap jumps, %d doors, %d ladder, %d swimming",
                path.count(Path.Move.DROP), path.count(Path.Move.ASCEND), path.count(Path.Move.PARKOUR), path.count(Path.Move.DOOR),
                path.count(Path.Move.CLIMB_UP) + path.count(Path.Move.CLIMB_DOWN),
                path.count(Path.Move.SWIM) + path.count(Path.Move.SWIM_UP) + path.count(Path.Move.SWIM_DOWN)));
        Path.Step worst = path.riskiest();
        if (worst != null) say(String.format("Riskiest point: %s at %s (%.1f)", worst.why(), worst.cell().toShortString(), worst.risk()));
        Navigator.showPreview(path);
        return 1;
    }

    private static int runRisk(CommandContext<FabricClientCommandSource> c) {
        LocalPlayer p = Minecraft.getInstance().player;
        Threats th = Threats.scan(p, 24, Navigator.defaultProfile().threatRadius);
        Risk.Report r = Risk.assess(p, th, new Terrain(p.level()));
        say("Risk here: " + r.label() + String.format(" (%.1f)", r.level()) + (r.reasons().isEmpty() ? "" : " - " + String.join(", ", r.reasons())));
        if (!th.isEmpty()) {
            StringBuilder sb = new StringBuilder("Hostiles: ");
            for (int i = 0; i < Math.min(5, th.list.size()); i++) {
                Threats.Threat t = th.list.get(i);
                if (i > 0) sb.append(", ");
                sb.append(t.type).append(' ').append(Math.round(t.pos.distanceTo(p.position()))).append('m');
            }
            say(sb.toString());
        }
        return 1;
    }

    private static int runLook(CommandContext<FabricClientCommandSource> c) throws CommandSyntaxException {
        BlockPos b = BlockPos.containing(parse(c));
        Vec3 center = Vec3.atCenterOf(b);
        LocalPlayer p = Minecraft.getInstance().player;
        double dist = Math.max(0.5, p.getEyePosition().distanceTo(center));
        double tol = Math.toDegrees(Math.atan(0.35 / dist)); // crosshair inside the block face
        Consumer<String> report = feedback();
        HumanLook.lookAt(center, tol, () -> report.accept("Looking at " + b.toShortString()));
        return 1;
    }

    // ------------------------------------------------------------------ helpers

    private static BlockPos nearest(Level level, BlockPos from, Block block, int r, int ry) {
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        BlockPos best = null;
        double bestD = Double.MAX_VALUE;
        for (int dx = -r; dx <= r; dx++) {
            for (int dz = -r; dz <= r; dz++) {
                int d2h = dx * dx + dz * dz;
                if (d2h > r * r || d2h >= bestD) continue;
                for (int dy = -ry; dy <= ry; dy++) {
                    double d2 = d2h + dy * dy * 1.5; // prefer the same level
                    if (d2 >= bestD) continue;
                    m.set(from.getX() + dx, from.getY() + dy, from.getZ() + dz);
                    if (level.getBlockState(m).is(block)) {
                        bestD = d2;
                        best = m.immutable();
                    }
                }
            }
        }
        return best;
    }

    private static Vec3 parse(CommandContext<FabricClientCommandSource> ctx) throws CommandSyntaxException {
        Vec3 base = Minecraft.getInstance().player.position();
        return new Vec3(coord(StringArgumentType.getString(ctx, "x"), base.x, true),
                coord(StringArgumentType.getString(ctx, "y"), base.y, false),
                coord(StringArgumentType.getString(ctx, "z"), base.z, true));
    }

    private static double coord(String s, double base, boolean horizontal) throws CommandSyntaxException {
        try {
            if (s.startsWith("~")) return base + (s.length() > 1 ? Double.parseDouble(s.substring(1)) : 0);
            double v = Double.parseDouble(s);
            return horizontal && !s.contains(".") ? v + 0.5 : v; // integer = block centre, like vanilla
        } catch (NumberFormatException e) {
            throw BAD_COORD.create();
        }
    }

    private static void say(String msg) {
        LocalPlayer p = Minecraft.getInstance().player;
        if (p != null) p.sendSystemMessage(Component.literal("[mimic] " + msg));
    }

    private static Consumer<String> feedback() {
        return msg -> Minecraft.getInstance().execute(() -> say(msg));
    }
}
