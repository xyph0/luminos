package com.luminos.mixin;

import com.luminos.GBufferRenderer;
import com.luminos.ParallaxPass;
import com.luminos.PbrAtlas;
import com.luminos.ShadowRenderer;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.minecraft.client.renderer.chunk.ChunkSectionLayerGroup;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ChunkSectionsToRender.class)
public class ChunkSectionsToRenderMixin {
	// The parallax pipelines of the main pass read the PBR normal atlas: bind it once before the opaque layers are drawn.
	@Inject(method = "renderGroup", at = @At("HEAD"))
	private void luminos$bindPbrNormal(ChunkSectionLayerGroup group, RenderPass pass, GpuSampler sampler, GpuTextureView atlas, boolean wireframe, CallbackInfo ci) {
		if (group != ChunkSectionLayerGroup.OPAQUE || !ParallaxPass.active() || ShadowRenderer.glassPass || ShadowRenderer.cutoutPass || GBufferRenderer.active) return;
		pass.setUniform("PbrNormal", PbrAtlas.normalView(), sampler);
	}
}
