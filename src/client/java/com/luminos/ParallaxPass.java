package com.luminos;

import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import com.mojang.renderpearl.api.pipeline.UniformType;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.resources.Identifier;

/**
 * Parallax occlusion mapping for the main terrain pass. A pack that ships assets/luminos/shaders/core/terrain_pom.fsh (and reads luminos:gbuffer_pbr)
 * gets that fragment shader instead of the vanilla one for SOLID and CUTOUT terrain, with the labPBR normal atlas (height in alpha) bound as PbrNormal.
 * The pipeline is a copy of the vanilla one (state, defines, bindings) with only the fragment shader swapped and one extra bind group.
 */
public final class ParallaxPass {
	/** Set by ShaderpackSource: the pack ships terrain_pom.fsh and uses the PBR atlases. */
	public static boolean available;
	/** Pack option "parallax" (0 = off); the pipeline swap and the sampler binding are skipped when off. */
	public static boolean enabled = true;
	public static final float DEFAULT_DEPTH = 0.08f;
	/** Relief depth in blocks (pack option "parallax", 0 = off); changing it rebuilds the pipelines. */
	public static float depth = DEFAULT_DEPTH;

	public static void syncDepth() {
		float d = Math.max(0f, Math.min(0.5f, PackOptions.get("parallax", DEFAULT_DEPTH)));
		if (d == depth) return;
		depth = d;
		enabled = d > 0f;
		reset();
		GBufferRenderer.resetPipelines();
	}

	private static final BindGroupLayout LAYOUT = BindGroupLayout.builder().withUniform("PbrNormal", UniformType.COMBINED_IMAGE_SAMPLER).build();
	private static final Map<RenderPipeline, RenderPipeline> CACHE = new HashMap<>();

	public static boolean active() {
		return available && enabled && !DevFlags.NO_POM && PbrAtlas.normalView() != null;
	}

	/** Cache is per pack load (a new pack may have a different shader). */
	public static void reset() { CACHE.clear(); }

	public static RenderPipeline pomPipeline(RenderPipeline vanilla) {
		return CACHE.computeIfAbsent(vanilla, v -> {
			var b = RenderPipeline.builder()
				.withLocation(Identifier.parse("luminos:pipeline/pom_" + v.getLocation().getPath().replace('/', '_')))
				.withVertexShader(v.getShaders().get(ShaderType.VERTEX))
				.withFragmentShader(Identifier.parse("luminos:core/terrain_pom"))
				.withCull(v.isCull())
				.withPolygonMode(v.getPolygonMode())
				.withPrimitiveTopology(v.getPrimitiveTopology())
				.withDepthStencilState(v.getDepthStencilState());
			var targets = v.getColorTargetStates();
			for (int i = 0; i < targets.size(); i++) b.withColorTargetState(i, targets.get(i));
			var formats = v.getVertexFormatBindings();
			for (int i = 0; i < formats.size(); i++) b.withVertexBinding(i, formats.get(i));
			for (var layout : v.getBindGroupLayouts()) b.withBindGroupLayout(layout);
			b.withBindGroupLayout(LAYOUT);
			b.withShaderDefine("POM_DEPTH", depth);
			var defs = v.getShaderDefines();
			for (String f : defs.flags()) b.withShaderDefine(f);
			for (var e : defs.values().entrySet()) {
				try { b.withShaderDefine(e.getKey(), Integer.parseInt(e.getValue())); }
				catch (NumberFormatException ex) {
					try { b.withShaderDefine(e.getKey(), Float.parseFloat(e.getValue())); } catch (NumberFormatException ignored) { /* non-numeric define: dropped */ }
				}
			}
			return b.build();
		});
	}
}
