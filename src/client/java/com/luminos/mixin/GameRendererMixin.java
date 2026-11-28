package com.luminos.mixin;

import com.luminos.LuminosClient;
import net.minecraft.client.renderer.GameRenderer;
import java.util.Set;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GameRenderer.class)
public class GameRendererMixin {
	// update() rebuilds the requested post-effect list every tick, so re-add ours after it.
	@Inject(method = "update", at = @At("TAIL"))
	private void luminos$addEffect(CallbackInfo ci) {
		if (LuminosClient.active != null) {
			((GameRenderer) (Object) this).getRequestedPostEffects().add(LuminosClient.active);
		}
	}

	// Lets post chains reference luminos:shadow as an external target: both the validity check and the load call
	// compare a chain's targets with an allowed set, so extend that set (keeping the vanilla entries).
	@ModifyArg(method = { "processBlurEffect", "preparePostEffects" }, index = 1, at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/renderer/ShaderManager;getPostChain(Lnet/minecraft/resources/Identifier;Ljava/util/Set;)Lnet/minecraft/client/renderer/PostChain;"))
	private Set<net.minecraft.resources.Identifier> luminos$externalTargets(Set<net.minecraft.resources.Identifier> original) {
		return withShadow(original);
	}

	@ModifyArg(method = "preparePostEffects", index = 1, at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/renderer/ShaderManager;isPostEffectValid(Lnet/minecraft/resources/Identifier;Ljava/util/Set;)Z"))
	private Set<net.minecraft.resources.Identifier> luminos$validTargets(Set<net.minecraft.resources.Identifier> original) {
		return withShadow(original);
	}

	private static Set<net.minecraft.resources.Identifier> withShadow(Set<net.minecraft.resources.Identifier> original) {
		Set<net.minecraft.resources.Identifier> all = new java.util.HashSet<>(original);
		all.add(com.luminos.ShadowRenderer.ID);
		all.add(com.luminos.ShadowRenderer.COLOR_ID);
		all.add(com.luminos.GBufferRenderer.ID);
		all.add(com.luminos.GBufferRenderer.PBR_ID);
		all.add(com.luminos.GBufferRenderer.LIGHT_ID);
		all.add(com.luminos.GBufferRenderer.ALBEDO_ID);
		all.add(com.luminos.LightField.ID);
		return all;
	}

	// The projection the level is really drawn with is CameraRenderState.projectionMatrix times view bobbing, hurt shake and
	// nausea (renderLevel multiplies them in on a copy). Depth-based post passes must invert THAT matrix, not the bare one:
	// otherwise world positions are off by the bob offset and everything reconstructed from depth swims while walking.
	@ModifyArg(method = "renderLevel", index = 0, at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/renderer/ProjectionMatrixBuffer;getBuffer(Lorg/joml/Matrix4f;)Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;"))
	private org.joml.Matrix4f luminos$captureLevelProjection(org.joml.Matrix4f proj) {
		com.luminos.ShadowRenderer.levelProjection.set(proj);
		com.luminos.ShadowRenderer.levelProjectionValid = true;
		return proj;
	}
}
