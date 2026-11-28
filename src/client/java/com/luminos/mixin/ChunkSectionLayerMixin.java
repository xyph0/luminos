package com.luminos.mixin;

import com.luminos.GBufferRenderer;
import com.luminos.ParallaxPass;
import com.luminos.ShadowRenderer;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Swaps the vanilla terrain pipeline for one of ours, but only while one of our own extra passes is drawing. */
@Mixin(ChunkSectionLayer.class)
public class ChunkSectionLayerMixin {
	@Inject(method = "pipeline", at = @At("HEAD"), cancellable = true)
	private void luminos$swap(boolean multiDraw, CallbackInfoReturnable<RenderPipeline> cir) {
		// Translucent shadow pass (coloured light through glass and water)
		if (ShadowRenderer.glassPass) {
			cir.setReturnValue(ShadowRenderer.glassPipeline(multiDraw));
		// Opaque shadow pass: leaves and plants alpha-test against a blurred mip, see shadow_cutout.fsh
		} else if (ShadowRenderer.cutoutPass && (Object) this == ChunkSectionLayer.CUTOUT) {
			cir.setReturnValue(ShadowRenderer.cutoutPipeline(multiDraw));
		// G-buffer pass (normals + material ids seen from the camera)
		} else if (GBufferRenderer.active) {
			cir.setReturnValue(GBufferRenderer.pipeline((ChunkSectionLayer) (Object) this, multiDraw));
		}
	}

	// Main pass: terrain with parallax occlusion mapping (see ParallaxPass); not while one of our own extra passes draws.
	@Inject(method = "pipeline", at = @At("RETURN"), cancellable = true)
	private void luminos$parallax(boolean multiDraw, CallbackInfoReturnable<RenderPipeline> cir) {
		if (!ParallaxPass.active() || ShadowRenderer.glassPass || ShadowRenderer.cutoutPass || GBufferRenderer.active) return;
		if ((Object) this != ChunkSectionLayer.SOLID && (Object) this != ChunkSectionLayer.CUTOUT) return;
		cir.setReturnValue(ParallaxPass.pomPipeline(cir.getReturnValue()));
	}
}
