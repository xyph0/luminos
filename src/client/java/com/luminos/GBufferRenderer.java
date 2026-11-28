package com.luminos;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompareOp;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.util.Optional;
import java.util.OptionalDouble;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.ChunkSectionLayerGroup;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import net.minecraft.resources.Identifier;
import org.joml.Vector4f;

/**
 * Draws the visible terrain a second time from the camera into "luminos:gbuffer" (RGBA8, screen size, own depth):
 * rgb = world-space normal * 0.5 + 0.5, a = material id / 255 (0 sky/nothing, 1 opaque, 2 cutout, 3 water,
 * 4 stained glass, 5 other translucent). Nearest surface wins (no blending), so water/glass hide what is behind them.
 */
public class GBufferRenderer {
	public static final Identifier ID = Identifier.parse("luminos:gbuffer");

	/** Set from the pack scan in ShaderpackSource; the extra pass is skipped while off. */
	public static boolean enabled;
	public static final Identifier PBR_ID = Identifier.parse("luminos:gbuffer_pbr");
	/** Pack mentions luminos:gbuffer_pbr: second colour attachment (smoothness, f0/metal id, AO, emission) + labPBR sampling. */
	public static boolean pbrEnabled;
	public static final Identifier ALBEDO_ID = Identifier.parse("luminos:gbuffer_albedo");
	/** Pack mentions luminos:gbuffer_albedo: extra attachment with the unlit surface colour (texture * vertex colour), for relighting. Needs the light attachment. */
	public static boolean albedoEnabled;
	private static TextureTarget albedoTarget;
	public static boolean hasAlbedoTarget() { return albedoTarget != null; }
	public static TextureTarget albedoTarget() {
		var main = Minecraft.getInstance().getWindow();
		if (albedoTarget == null) albedoTarget = new TextureTarget("luminos_gbuffer_albedo", main.getWidth(), main.getHeight(), GpuFormat.RGBA8_UNORM, null);
		else if (albedoTarget.width != main.getWidth() || albedoTarget.height != main.getHeight()) albedoTarget.resize(main.getWidth(), main.getHeight());
		return albedoTarget;
	}
	public static final Identifier LIGHT_ID = Identifier.parse("luminos:gbuffer_light");
	/** Pack mentions luminos:gbuffer_light: extra attachment with the vanilla block/sky light of each pixel (r block, g sky, 0..1). */
	public static boolean lightEnabled;
	private static TextureTarget lightTarget;
	public static boolean hasLightTarget() { return lightTarget != null; }
	public static TextureTarget lightTarget() {
		var main = Minecraft.getInstance().getWindow();
		if (lightTarget == null) lightTarget = new TextureTarget("luminos_gbuffer_light", main.getWidth(), main.getHeight(), GpuFormat.RGBA8_UNORM, null);
		else if (lightTarget.width != main.getWidth() || lightTarget.height != main.getHeight()) lightTarget.resize(main.getWidth(), main.getHeight());
		return lightTarget;
	}
	/** True only while this pass draws; ChunkSectionLayerMixin swaps the pipelines then. */
	public static boolean active;
	private static String logged = "";

	private static TextureTarget target;
	private static TextureTarget pbrTarget;
	// [layer][multidraw][variant]: 0 single attachment, 1 two attachments (neutral PBR), 2 two attachments + labPBR atlas sampling
	private static final RenderPipeline[][][] PIPELINES = new RenderPipeline[3][2][24];
	private static final BindGroupLayout PBR_LAYOUT = BindGroupLayout.builder()
		.withUniform("PbrNormal", UniformType.COMBINED_IMAGE_SAMPLER).withUniform("PbrSpecular", UniformType.COMBINED_IMAGE_SAMPLER).build();
	private static boolean usePbrAtlas() { return pbrEnabled && PbrAtlas.normalView() != null && PbrAtlas.specularView() != null; }

	/** Drops the compiled pipelines (a pack option that changes a define, e.g. parallax depth). */
	public static void resetPipelines() { for (var a : PIPELINES) for (var b : a) java.util.Arrays.fill(b, null); }

	public static boolean hasTarget() { return target != null; }
	public static boolean hasPbrTarget() { return pbrTarget != null; }

	/** Frees targets nothing needs any more (pack off / without luminos:gbuffer_pbr); LevelRendererMixin calls this after a grace period. */
	public static void releaseUnused() {
		idleMain = enabled ? 0 : idleMain + 1;
		idlePbr = enabled && pbrEnabled ? 0 : idlePbr + 1;
		if (idleMain == 120 && target != null) { target.destroyBuffers(); target = null; }
		if (idlePbr == 120 && pbrTarget != null) { pbrTarget.destroyBuffers(); pbrTarget = null; }
		idleAlbedo = enabled && lightEnabled && albedoEnabled ? 0 : idleAlbedo + 1;
		if (idleAlbedo == 120 && albedoTarget != null) { albedoTarget.destroyBuffers(); albedoTarget = null; }
		idleLight = enabled && lightEnabled ? 0 : idleLight + 1;
		if (idleLight == 120 && lightTarget != null) { lightTarget.destroyBuffers(); lightTarget = null; }
	}
	private static int idleMain, idlePbr, idleLight, idleAlbedo;

	/** Second attachment target (RGBA8, no depth), same size as the main gbuffer. */
	public static TextureTarget pbrTarget() {
		var main = Minecraft.getInstance().getWindow();
		if (pbrTarget == null) pbrTarget = new TextureTarget("luminos_gbuffer_pbr", main.getWidth(), main.getHeight(), GpuFormat.RGBA8_UNORM, null);
		else if (pbrTarget.width != main.getWidth() || pbrTarget.height != main.getHeight()) pbrTarget.resize(main.getWidth(), main.getHeight());
		return pbrTarget;
	}

	/** Created on first use and kept at the main target's size; the post chain may ask before the first pass ran. */
	public static TextureTarget target() {
		var main = Minecraft.getInstance().getWindow();
		if (target == null) target = new TextureTarget("luminos_gbuffer", main.getWidth(), main.getHeight(), GpuFormat.RGBA8_UNORM, GpuFormat.D32_FLOAT);
		else if (target.width != main.getWidth() || target.height != main.getHeight()) target.resize(main.getWidth(), main.getHeight());
		return target;
	}

	/** Called by ChunkSectionLayerMixin: our variant of the layer's pipeline while the pass runs. */
	public static RenderPipeline pipeline(ChunkSectionLayer layer, boolean multidraw) {
		int i = layer.ordinal(), m = multidraw ? 1 : 0, v = (!pbrEnabled ? 0 : usePbrAtlas() ? 2 : 1) + (lightEnabled ? 3 : 0) + (lightEnabled && albedoEnabled ? 6 : 0);
		if (v % 3 == 2 && ParallaxPass.active()) v += 12;   // POM variants: only with the labPBR atlas bound
		if (PIPELINES[i][m][v] == null) PIPELINES[i][m][v] = build(layer, multidraw, v);
		return PIPELINES[i][m][v];
	}

	private static RenderPipeline build(ChunkSectionLayer layer, boolean multidraw, int variant) {
		try {
			var f = RenderPipelines.class.getDeclaredField(multidraw ? "MULTIDRAW_TERRAIN_SNIPPET" : "TERRAIN_SNIPPET");
			f.setAccessible(true); // shortcut: reflection on vanilla's private snippet (bind groups + vertex format); re-check on update
			var b = RenderPipeline.builder((RenderPipeline.Snippet) f.get(null))
				.withLocation("luminos/gbuffer_" + layer.label() + (multidraw ? "_multidraw" : "") + "_v" + variant)
				.withVertexShader(Identifier.parse("luminos:core/gbuffer_terrain"))
				.withFragmentShader(Identifier.parse("luminos:core/gbuffer_terrain"))
				.withShaderDefine("MAT_LAYER", layer.ordinal() + 1)
				.withColorTargetState(new ColorTargetState(Optional.empty(), GpuFormat.RGBA8_UNORM, ColorTargetState.WRITE_ALL))
				.withDepthStencilState(new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, true)); // reversed-Z, also for translucent
			boolean pom = variant >= 12;
			if (pom) variant -= 12;
			int pbrVariant = variant % 3;
			boolean withAlbedo = variant >= 9;
			if (variant >= 6) variant -= 6;
			if (pbrVariant >= 1) b.withShaderDefine("MRT").withColorTargetState(1, new ColorTargetState(Optional.empty(), GpuFormat.RGBA8_UNORM, ColorTargetState.WRITE_ALL));
			if (variant >= 3) {
				int att = pbrVariant >= 1 ? 2 : 1;   // attachment index of the light target
				b.withShaderDefine("LIGHT_LOC", att).withColorTargetState(att, new ColorTargetState(Optional.empty(), GpuFormat.RGBA8_UNORM, ColorTargetState.WRITE_ALL));
				if (withAlbedo) b.withShaderDefine("ALBEDO_LOC", att + 1).withColorTargetState(att + 1, new ColorTargetState(Optional.empty(), GpuFormat.RGBA8_UNORM, ColorTargetState.WRITE_ALL));
			}
			if (pbrVariant == 2) b.withShaderDefine("PBR_SAMPLING").withBindGroupLayout(PBR_LAYOUT);
			if (pom) b.withShaderDefine("POM_DEPTH", ParallaxPass.depth);
			if (layer == ChunkSectionLayer.CUTOUT) b.withShaderDefine("ALPHA_CUTOUT", 0.5f);
			if (layer == ChunkSectionLayer.TRANSLUCENT) b.withShaderDefine("ALPHA_CUTOUT", 0.1f);
			return b.build();
		} catch (ReflectiveOperationException e) {
			throw new IllegalStateException(e);
		}
	}

	public static void render(ChunkSectionsToRender chunks, GpuSampler sampler, GpuTextureView atlas) {
		target();
		if (pbrEnabled) pbrTarget();
		if (lightEnabled) lightTarget();
		if (lightEnabled && albedoEnabled) albedoTarget();
		String state = target.width + "x" + target.height + ", pbr attachment " + pbrEnabled + ", labPBR sampling " + usePbrAtlas();
		if (!state.equals(logged)) { logged = state; com.mojang.logging.LogUtils.getLogger().info("Luminos: gbuffer pass running ({})", state); }
		var encoder = RenderSystem.getDevice().createCommandEncoder();
		var d = RenderPassDescriptor.builder(() -> "luminos gbuffer").withColorAttachment(target.getColorTextureView(), Optional.of(new Vector4f(0, 0, 0, 0)));
		// Neutral clear: smoothness 0, f0 0, AO 1, emission 0.
		if (pbrEnabled) d.withColorAttachment(pbrTarget.getColorTextureView(), Optional.of(new Vector4f(0, 0, 1, 0)));
		if (lightEnabled) d.withColorAttachment(lightTarget.getColorTextureView(), Optional.of(new Vector4f(0, 0, 0, 0)));
		if (lightEnabled && albedoEnabled) d.withColorAttachment(albedoTarget.getColorTextureView(), Optional.of(new Vector4f(0, 0, 0, 0)));
		d.withDepthAttachment(target.getDepthTextureView(), OptionalDouble.of(0.0));
		try (RenderPass pass = encoder.createRenderPass(d.build())) {
			// The default uniforms hold the camera projection that the main pass is about to use.
			RenderSystem.bindDefaultUniforms(pass);
			if (usePbrAtlas()) {
				// Views change on every resource reload: fetched per frame. Same sampler as the block atlas.
				pass.setUniform("PbrNormal", PbrAtlas.normalView(), sampler);
				pass.setUniform("PbrSpecular", PbrAtlas.specularView(), sampler);
			}
			active = true;
			try {
				chunks.renderGroup(ChunkSectionLayerGroup.OPAQUE, pass, sampler, atlas, false);
				chunks.renderGroup(ChunkSectionLayerGroup.TRANSLUCENT, pass, sampler, atlas, false);
			} finally {
				active = false;
			}
		}
	}
}
