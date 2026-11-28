package com.luminos.mixin;

import com.luminos.GBufferRenderer;
import com.luminos.ShadowRenderer;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.framegraph.FrameGraphBuilder;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.resource.ResourceHandle;
import net.minecraft.client.renderer.PostChain;
import net.minecraft.resources.Identifier;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import java.util.List;
import net.minecraft.client.renderer.PostPass;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(PostChain.class)
public class PostChainMixin {
	@Shadow private List<PostPass> passes;
	private static boolean seen;

	// The vanilla bundle only knows "minecraft:main" (replace() rejects unknown ids), so hand addToFrame a bundle
	// that also serves "luminos:shadow". Chains that don't reference it are unaffected.
	@WrapOperation(method = "process", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/PostChain;addToFrame(Lcom/mojang/blaze3d/framegraph/FrameGraphBuilder;IILnet/minecraft/client/renderer/PostChain$TargetBundle;)V"))
	private void luminos$withShadow(PostChain self, FrameGraphBuilder builder, int width, int height, PostChain.TargetBundle bundle, Operation<Void> original) {
		// A pack that was just switched away from may still run for a frame: keep serving the target once it exists.
		if (!ShadowRenderer.enabled && !ShadowRenderer.hasTarget() && !GBufferRenderer.enabled && !GBufferRenderer.hasTarget() && !com.luminos.LightField.enabled) {
			original.call(self, builder, width, height, bundle);
			return;
		}
		// Per-frame values for passes that declare a LuminosFrame uniform block (no render pass is open here).
		var encoder = RenderSystem.getDevice().createCommandEncoder();
		for (PostPass pass : passes) {
			var accessor = (PostPassAccessor) pass;
			var uniforms = accessor.luminos$customUniforms();
			var buffer = uniforms.get("LuminosFrame");
			if (buffer == null) continue;
			if (!seen) { seen = true; com.mojang.logging.LogUtils.getLogger().info("Luminos: found LuminosFrame block (usage {}, size {})", buffer.usage(), buffer.size()); }
			if ((buffer.usage() & GpuBuffer.USAGE_COPY_DST) == 0) {
				// The block built from the pack JSON is upload-once; swap in a copy-destination buffer of the same size.
				GpuBuffer mine = RenderSystem.getDevice().createBuffer(() -> "luminos frame", GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST, buffer.size());
				var copy = new java.util.HashMap<>(uniforms);
				copy.put("LuminosFrame", mine);
				accessor.luminos$setCustomUniforms(copy);
				buffer.close();
				buffer = mine;
			}
			ShadowRenderer.writeFrameUniform(encoder, buffer);
		}
		ResourceHandle<RenderTarget> shadow = builder.importExternal("luminos_shadow", ShadowRenderer.target());
		ResourceHandle<RenderTarget> color = ShadowRenderer.colorEnabled || ShadowRenderer.hasColorTarget()
			? builder.importExternal("luminos_shadow_color", ShadowRenderer.colorTarget()) : null;
		ResourceHandle<RenderTarget> gbuffer = GBufferRenderer.enabled || GBufferRenderer.hasTarget()
			? builder.importExternal("luminos_gbuffer", GBufferRenderer.target()) : null;
		ResourceHandle<RenderTarget> gbufferPbr = GBufferRenderer.pbrEnabled || GBufferRenderer.hasPbrTarget()
			? builder.importExternal("luminos_gbuffer_pbr", GBufferRenderer.pbrTarget()) : null;
		ResourceHandle<RenderTarget> gbufferLight = GBufferRenderer.lightEnabled || GBufferRenderer.hasLightTarget()
			? builder.importExternal("luminos_gbuffer_light", GBufferRenderer.lightTarget()) : null;
		ResourceHandle<RenderTarget> gbufferAlbedo = GBufferRenderer.albedoEnabled || GBufferRenderer.hasAlbedoTarget()
			? builder.importExternal("luminos_gbuffer_albedo", GBufferRenderer.albedoTarget()) : null;
		ResourceHandle<RenderTarget> lightGrid = com.luminos.LightField.enabled || com.luminos.LightField.hasTarget()
			? builder.importExternal("luminos_lightgrid", com.luminos.LightField.target()) : null;
		original.call(self, builder, width, height, new PostChain.TargetBundle() {
			public void replace(Identifier id, ResourceHandle<RenderTarget> handle) {
				if (!id.equals(ShadowRenderer.ID) && !id.equals(ShadowRenderer.COLOR_ID) && !id.equals(GBufferRenderer.ID) && !id.equals(GBufferRenderer.PBR_ID) && !id.equals(GBufferRenderer.LIGHT_ID) && !id.equals(GBufferRenderer.ALBEDO_ID) && !id.equals(com.luminos.LightField.ID)) bundle.replace(id, handle);
			}

			public ResourceHandle<RenderTarget> get(Identifier id) {
				if (id.equals(ShadowRenderer.ID)) return shadow;
				if (id.equals(ShadowRenderer.COLOR_ID) && color != null) return color;
				if (id.equals(GBufferRenderer.ID) && gbuffer != null) return gbuffer;
				if (id.equals(GBufferRenderer.PBR_ID) && gbufferPbr != null) return gbufferPbr;
				if (id.equals(GBufferRenderer.LIGHT_ID) && gbufferLight != null) return gbufferLight;
				if (id.equals(GBufferRenderer.ALBEDO_ID) && gbufferAlbedo != null) return gbufferAlbedo;
				if (id.equals(com.luminos.LightField.ID) && lightGrid != null) return lightGrid;
				return bundle.get(id);
			}
		});
	}
}
