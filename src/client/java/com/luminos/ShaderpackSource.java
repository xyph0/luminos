package com.luminos;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.stream.Stream;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.network.chat.Component;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackSelectionConfig;
import net.minecraft.server.packs.PathPackResources;
import net.minecraft.server.packs.repository.Pack;
import net.minecraft.server.packs.repository.PackCompatibility;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.repository.RepositorySource;
import net.minecraft.world.flag.FeatureFlagSet;

/** Offers the selected folder/zip in shaderpacks/ as an always-on top resource pack. */
public class ShaderpackSource implements RepositorySource {
	public static final Path DIR = FabricLoader.getInstance().getGameDir().resolve("shaderpacks");

	/** Pack folder or .zip (assets/luminos/post_effect/main.json inside), by file name. */
	public static List<String> list() {
		try (Stream<Path> s = Files.list(DIR)) {
			return s.filter(p -> Files.isDirectory(p) || p.toString().endsWith(".zip"))
				.map(p -> p.getFileName().toString()).sorted().toList();
		} catch (IOException e) {
			return List.of();
		}
	}

	@Override
	public void loadPacks(Consumer<Pack> out) {
		String name = LuminosConfig.pack();
		if (name == null || !list().contains(name)) {
			LuminosClient.active = null;
			ShadowRenderer.enabled = ShadowRenderer.colorEnabled = false;
			ShadowRenderer.setCascades(false);
			GBufferRenderer.enabled = GBufferRenderer.pbrEnabled = GBufferRenderer.lightEnabled = GBufferRenderer.albedoEnabled = false;
			LightField.enabled = false;
			ParallaxPass.available = false;
			PbrAtlas.wanted = false;
			return;
		}
		try {
			Path file = DIR.resolve(name);
			// One zip filesystem per pack file, reused across reloads (a new one per reload leaked an open archive each time).
			Path root = name.endsWith(".zip") ? zipFs(file).getPath("/") : file;
			// A pack that reads luminos:shadow needs the shadow pass; everything else skips its cost.
			Path main = root.resolve("assets/luminos/post_effect/main.json");
			String json = Files.exists(main) ? Files.readString(main) : "";
			PackOptions.load(root, name);
			ShadowRenderer.enabled = json.contains("\"luminos:shadow\"") || json.contains("\"luminos:shadow_color\"");
			ShadowRenderer.setCascades(ShadowRenderer.enabled && json.contains("\"Casc0\""));
			ShadowRenderer.colorEnabled = ShadowRenderer.enabled && json.contains("\"luminos:shadow_color\"");
			GBufferRenderer.enabled = json.contains("\"luminos:gbuffer\"") || json.contains("\"luminos:gbuffer_pbr\"");
			GBufferRenderer.pbrEnabled = json.contains("\"luminos:gbuffer_pbr\"");
			GBufferRenderer.lightEnabled = GBufferRenderer.enabled && json.contains("\"luminos:gbuffer_light\"");
			GBufferRenderer.albedoEnabled = GBufferRenderer.lightEnabled && json.contains("\"luminos:gbuffer_albedo\"");
			LightField.enabled = json.contains("\"luminos:lightgrid\"");
			ParallaxPass.available = GBufferRenderer.pbrEnabled && Files.exists(root.resolve("assets/luminos/shaders/core/terrain_pom.fsh"));
			ParallaxPass.reset();
			PbrAtlas.wanted = json.contains("\"luminos:pbr") || GBufferRenderer.pbrEnabled;
			PackLocationInfo info = new PackLocationInfo("luminos/" + name, Component.literal(name), PackSource.BUILT_IN, Optional.empty());
			PathPackResources res = new PathPackResources(info, root);
			Pack.Metadata meta = new Pack.Metadata(Component.literal("Luminos shaderpack"), PackCompatibility.COMPATIBLE, FeatureFlagSet.of(), List.of());
			out.accept(new Pack(info, new Pack.ResourcesSupplier() {
				public net.minecraft.server.packs.PackMetadataResources openMetadata(PackLocationInfo i) { return res; }
				public Stream<net.minecraft.server.packs.PackResources> openResources(PackLocationInfo i, Pack.Metadata m) { return Stream.of(res); }
			}, meta, new PackSelectionConfig(true, Pack.Position.TOP, true)));
			LuminosClient.active = net.minecraft.resources.Identifier.parse("luminos:main");
		} catch (IOException e) {
			LuminosClient.active = null;
			ShadowRenderer.enabled = ShadowRenderer.colorEnabled = false;
			ShadowRenderer.setCascades(false);
			GBufferRenderer.enabled = GBufferRenderer.pbrEnabled = GBufferRenderer.lightEnabled = GBufferRenderer.albedoEnabled = false;
			LightField.enabled = false;
			ParallaxPass.available = false;
			PbrAtlas.wanted = false;
		}
	}

	private static final java.util.Map<Path, java.nio.file.FileSystem> ZIPS = new java.util.HashMap<>();

	private static synchronized java.nio.file.FileSystem zipFs(Path file) throws java.io.IOException {
		java.nio.file.FileSystem fs = ZIPS.get(file);
		if (fs == null || !fs.isOpen()) ZIPS.put(file, fs = FileSystems.newFileSystem(file));
		return fs;
	}
}
