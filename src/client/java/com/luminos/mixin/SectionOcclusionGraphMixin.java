package com.luminos.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.luminos.ShadowRenderer;
import net.minecraft.client.renderer.SectionOcclusionGraph;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(SectionOcclusionGraph.class)
public class SectionOcclusionGraphMixin {
	// Incremental updates (while the camera moves) test each section against the real frustum; shadow casters just outside
	// the view must still enter the graph, which ShadowRenderer later queries with the sun-volume frustum. shortcut: lambda name is specific to 26.3.
	private static int hits;

	// offsetFrustum nudges the frustum until it contains the camera cube, which never ends for the sun volume's orthographic one.
	@Inject(method = "offsetFrustum", at = @At("HEAD"), cancellable = true)
	private static void luminos$keepSunFrustum(Frustum frustum, CallbackInfoReturnable<Frustum> cir) {
		if (ShadowRenderer.buildingShadowList) cir.setReturnValue(frustum);
	}

	@WrapOperation(method = "lambda$runPartialUpdate$2",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/culling/Frustum;isVisible(Lnet/minecraft/world/phys/AABB;)Z"))
	private boolean luminos$margin(Frustum frustum, AABB box, Operation<Boolean> original) {
		if (ShadowRenderer.enabled && hits++ == 0) com.mojang.logging.LogUtils.getLogger().info("Luminos: partial-update frustum margin active");
		return original.call(frustum, ShadowRenderer.enabled ? box.inflate(32.0) : box);
	}
}
