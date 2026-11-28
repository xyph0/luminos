package com.luminos;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.argument;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal;

import com.mojang.brigadier.arguments.StringArgumentType;
import java.io.IOException;
import java.nio.file.Files;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

/**
 * Drop a shaderpack (folder or .zip with assets/luminos/post_effect/main.json) into shaderpacks/, then
 * /luminos use <name>. Shaders go through the game's post-effect system, so they work on Vulkan and OpenGL.
 */
public class LuminosClient implements ClientModInitializer {
	/** Effect re-requested every tick by GameRendererMixin; set by ShaderpackSource, null = off. */
	public static Identifier active;
	/** True from a pack switch until the resource reload has finished; LevelRendererMixin skips our passes meanwhile. */
	public static volatile boolean reloading;

	@Override
	public void onInitializeClient() {
		createPackFolder();
		LuminosAutotest.registerIfRequested();
		ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) ->
			dispatcher.register(literal("luminos")
				.then(literal("off").executes(ctx -> {
					select(null);
					ctx.getSource().sendFeedback(Component.literal("Luminos: off"));
					return 1;
				}))
				.then(literal("shadowdistance").then(argument("blocks", com.mojang.brigadier.arguments.FloatArgumentType.floatArg(LuminosConfig.MIN_SHADOW_DISTANCE, LuminosConfig.MAX_SHADOW_DISTANCE)).executes(ctx -> {
					float d = com.mojang.brigadier.arguments.FloatArgumentType.getFloat(ctx, "blocks");
					LuminosConfig.setShadowDistance(d);
					ShadowRenderer.setRadius(d);
					ctx.getSource().sendFeedback(Component.literal("Luminos: shadow distance " + d + " blocks (larger = softer shadow detail, smaller = sharper and faster)"));
					return 1;
				})))
				.then(literal("cascades").then(argument("count", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1, 4)).executes(ctx -> {
					int n = com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "count");
					ShadowRenderer.setCascadeCount(n);
					ctx.getSource().sendFeedback(Component.literal("Luminos: " + n + " shadow cascade(s) until the game restarts (1 = single map, 4 = sharpest near you)"));
					return 1;
				})))
				.then(literal("sunstep").then(argument("radians", com.mojang.brigadier.arguments.FloatArgumentType.floatArg(0f, 0.01f)).executes(ctx -> {
					float v = com.mojang.brigadier.arguments.FloatArgumentType.getFloat(ctx, "radians");
					LuminosConfig.setSunStep(v);
					ShadowRenderer.SUN_STEP = v;
					ctx.getSource().sendFeedback(Component.literal("Luminos: sun step " + v + " rad (default 0.0015 = shadows move every ~0.3 s; smaller = smoother shadow motion but crawling edges; 0 = continuous)"));
					return 1;
				})))
				.then(literal("quality").then(argument("level", StringArgumentType.word())
					.suggests((c, b) -> SharedSuggestionProvider.suggest(java.util.List.of("low", "medium", "high"), b))
					.executes(ctx -> {
						String lvl = StringArgumentType.getString(ctx, "level");
						// {cascades, ao, softshadows, parallax, ssr}; options the active pack does not declare are skipped
						float[] v = switch (lvl) {
							case "low" -> new float[] { 1, 0, 0, 0, 0 };
							case "medium" -> new float[] { 2, 1, 0, 0.08f, 1 };
							case "high" -> new float[] { 4, 1, 1, 0.08f, 1 };
							default -> null;
						};
						if (v == null) { ctx.getSource().sendError(Component.literal("Quality: low, medium or high")); return 0; }
						ShadowRenderer.setCascadeCount((int) v[0]);
						PackOptions.set("ao", v[1]); PackOptions.set("softshadows", v[2]); PackOptions.set("parallax", v[3]); PackOptions.set("ssr", v[4]);
						ctx.getSource().sendFeedback(Component.literal("Luminos: quality " + lvl + " (cascades " + (int) v[0] + ", ao " + v[1] + ", soft shadows " + v[2] + ", parallax " + v[3] + ", ssr " + v[4] + "); the cascade count resets on restart, pack options are saved"));
						return 1;
					})))
				.then(literal("option")
					.executes(ctx -> {
						var lines = PackOptions.describe();
						ctx.getSource().sendFeedback(Component.literal(lines.isEmpty() ? "This pack has no options." : "Options: " + String.join("; ", lines)));
						return 1;
					})
					.then(argument("name", StringArgumentType.word())
						.suggests((c, b) -> SharedSuggestionProvider.suggest(PackOptions.declared.stream().map(PackOptions.Option::name).toList(), b))
						.then(argument("value", com.mojang.brigadier.arguments.FloatArgumentType.floatArg()).executes(ctx -> {
							String n = StringArgumentType.getString(ctx, "name");
							if (!PackOptions.set(n, com.mojang.brigadier.arguments.FloatArgumentType.getFloat(ctx, "value"))) {
								ctx.getSource().sendError(Component.literal("No such option in this pack: " + n));
								return 0;
							}
							ctx.getSource().sendFeedback(Component.literal("Luminos: " + String.join("; ", PackOptions.describe())));
							return 1;
						}))))
				.then(literal("reload").executes(ctx -> {
					select(LuminosConfig.pack());
					return 1;
				}))
				.then(literal("list").executes(ctx -> {
					ctx.getSource().sendFeedback(Component.literal("Shaderpacks: " + String.join(", ", ShaderpackSource.list())));
					return 1;
				}))
				.then(literal("use").then(argument("pack", StringArgumentType.greedyString())
					.suggests((c, b) -> SharedSuggestionProvider.suggest(ShaderpackSource.list(), b))
					.executes(ctx -> {
						String name = StringArgumentType.getString(ctx, "pack");
						if (!ShaderpackSource.list().contains(name)) {
							ctx.getSource().sendError(Component.literal("No such shaderpack in shaderpacks/: " + name));
							return 0;
						}
						select(name);
						ctx.getSource().sendFeedback(Component.literal("Luminos: " + name));
						return 1;
					})))));
	}

	/** Save the choice, rescan the pack folder and reload resources (the new pack gets compiled then). */
	static void select(String name) {
		LuminosConfig.setPack(name);
		Minecraft mc = Minecraft.getInstance();
		mc.getResourcePackRepository().reload();
		// The new pack's flags are set before its shaders are loaded: our extra passes would compile pipelines against the old pack's shaders and fail.
		reloading = true;
		mc.reloadResourcePacks().whenComplete((v, e) -> mc.execute(() -> reloading = false));
	}

	/** The mod ships no packs: users drop their own into shaderpacks/. */
	private static void createPackFolder() {
		try {
			Files.createDirectories(ShaderpackSource.DIR);
		} catch (IOException e) {
			throw new RuntimeException("Could not create shaderpacks/", e);
		}
		BundledPack.install();
	}
}
