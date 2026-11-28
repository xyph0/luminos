package com.luminos.mixin;

import com.luminos.ShadowRenderer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.textures.GpuSampler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.texture.TextureAtlas;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.client.renderer.SectionOcclusionGraph;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.joml.Matrix4fc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelRenderer.class)
public class LevelRendererMixin {
	@Shadow private GpuSampler chunkLayerSampler;
	@Shadow @org.spongepowered.asm.mixin.Final private SectionOcclusionGraph sectionOcclusionGraph;
	@Shadow @org.spongepowered.asm.mixin.Final private ObjectArrayList<SectionRenderDispatcher.RenderSection> visibleSections;
	@Shadow @org.spongepowered.asm.mixin.Final private ObjectArrayList<SectionRenderDispatcher.RenderSection> nearbyVisibleSections;

	private static final String RENDER = "render(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;ZLnet/minecraft/client/renderer/state/level/CameraRenderState;Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;Lorg/joml/Vector4f;ZZ)V";

	// The shadow passes need every section inside the sun volume, not just the camera's visible ones: with the camera's list the
	// set of casters changed while turning (shadows popping). Build the draw list a second time for the sun volume. Runs while
	// the dispatcher is still locked for this frame, right after the camera's own list.
	@WrapOperation(method = RENDER, at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/LevelRenderer;prepareChunkRendersIndirect(Lorg/joml/Matrix4fc;Z)Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender;"))
	private ChunkSectionsToRender luminos$prepareIndirect(LevelRenderer self, Matrix4fc view, boolean b, Operation<ChunkSectionsToRender> original, @Local(argsOnly = true) CameraRenderState cam) {
		return luminos$prepareBoth(self, view, b, original, cam);
	}

	@WrapOperation(method = RENDER, at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/LevelRenderer;prepareChunkRenders(Lorg/joml/Matrix4fc;Z)Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender;"))
	private ChunkSectionsToRender luminos$prepareSeparate(LevelRenderer self, Matrix4fc view, boolean b, Operation<ChunkSectionsToRender> original, @Local(argsOnly = true) CameraRenderState cam) {
		return luminos$prepareBoth(self, view, b, original, cam);
	}

	private ChunkSectionsToRender luminos$prepareBoth(LevelRenderer self, Matrix4fc view, boolean b, Operation<ChunkSectionsToRender> original, CameraRenderState cam) {
		ChunkSectionsToRender main = original.call(self, view, b);
		ShadowRenderer.shadowChunks = null;
		if (!ShadowRenderer.enabled || !ShadowRenderer.frameValid() || com.luminos.DevFlags.NO_SECOND_LIST) return main;
		ObjectArrayList<SectionRenderDispatcher.RenderSection> casters = new ObjectArrayList<>(), nearby = new ObjectArrayList<>();
		ShadowRenderer.buildingShadowList = true;
		try {
			sectionOcclusionGraph.addSectionsInFrustum(ShadowRenderer.cullFrustum(cam.pos), casters, nearby);
		} finally {
			ShadowRenderer.buildingShadowList = false;
		}
		// Only casters near the camera matter (shadows fade out toward the map edge); the sun volume alone is a long slab.
		double lim = ShadowRenderer.casterRange() * ShadowRenderer.casterRange(), cx = cam.pos.x, cy = cam.pos.y, cz = cam.pos.z;
		casters.removeIf(sec -> {
			var o = sec.getRenderOrigin();
			double dx = o.getX() + 8 - cx, dy = o.getY() + 8 - cy, dz = o.getZ() + 8 - cz;
			return dx * dx + dy * dy + dz * dz > lim;
		});
		ObjectArrayList<SectionRenderDispatcher.RenderSection> saved = new ObjectArrayList<>(visibleSections);
		visibleSections.clear();
		visibleSections.addAll(casters);
		try {
			ShadowRenderer.shadowChunks = original.call(self, view, b);
		} finally {
			visibleSections.clear();
			visibleSections.addAll(saved);
		}
		return main;
	}
	private int visSections = -1;
	@Shadow @org.spongepowered.asm.mixin.Final private LevelRenderState levelRenderState;

	// shortcut: targets the synthetic lambda of addMainPass, so this is only valid for 26.3; re-check the name on update.
	// Runs right before the main color pass is opened, after the chunk sampler was (re)created.
	@Inject(method = "lambda$addMainPass$0", at = @At(value = "INVOKE",
		target = "Lcom/mojang/renderpearl/api/commands/CommandEncoder;createRenderPass(Ljava/util/function/Supplier;Lcom/mojang/renderpearl/api/textures/GpuTextureView;Ljava/util/Optional;Lcom/mojang/renderpearl/api/textures/GpuTextureView;Ljava/util/OptionalDouble;)Lcom/mojang/renderpearl/api/commands/RenderPass;"))
	private void luminos$shadowPass(GpuBufferSlice fog, boolean a, ChunkSectionsToRender chunks,
		FeatureRenderDispatcher.PreparedFrame frame, boolean b, boolean c, CallbackInfo ci) {
		if (System.getProperty("luminos.autotest.logvis") != null) {
			int n = ((LevelRenderer) (Object) this).visibleSections().size();
			if (n != visSections) { com.mojang.logging.LogUtils.getLogger().info("Luminos vis: visible sections {} -> {}", visSections, n); visSections = n; }
		}
		// Targets nothing has needed for 120 frames are freed (a pack just switched away from may still run its post chain briefly).
		ShadowRenderer.releaseUnused();
		com.luminos.GBufferRenderer.releaseUnused();
		if (!ShadowRenderer.enabled && !com.luminos.GBufferRenderer.enabled) return;
		if (com.luminos.LuminosClient.reloading) return;
		var atlas = Minecraft.getInstance().getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS).getTextureView();
		// A failing extra pass (renamed vanilla field, shader/pipeline error) must not take the game down: switch our passes off.
		try {
			if (ShadowRenderer.enabled && !com.luminos.DevFlags.NO_SHADOW) ShadowRenderer.render(chunks, levelRenderState.cameraRenderState.viewRotationMatrix, ShadowRenderer.levelProjectionValid && !com.luminos.DevFlags.NO_BOB_FIX ? ShadowRenderer.levelProjection : levelRenderState.cameraRenderState.projectionMatrix, levelRenderState.cameraRenderState.pos, levelRenderState.skyRenderState.sunAngle, chunkLayerSampler, atlas);
			if (com.luminos.GBufferRenderer.enabled && !com.luminos.DevFlags.NO_GBUFFER) com.luminos.GBufferRenderer.render(chunks, chunkLayerSampler, atlas);
			if (com.luminos.LightField.enabled && !com.luminos.DevFlags.NO_LIGHT) com.luminos.LightField.update(levelRenderState.cameraRenderState.pos);
		} catch (RuntimeException | LinkageError e) {
			com.mojang.logging.LogUtils.getLogger().error("Luminos: extra render pass failed, disabling shadow and G-buffer passes until the next pack change", e);
			ShadowRenderer.enabled = ShadowRenderer.colorEnabled = false;
			com.luminos.GBufferRenderer.enabled = com.luminos.GBufferRenderer.pbrEnabled = com.luminos.GBufferRenderer.lightEnabled = com.luminos.GBufferRenderer.albedoEnabled = false;
			com.luminos.LightField.enabled = false;
			com.luminos.LuminosClient.active = null;   // the pack's chain needs those targets; without them it must not run at all
		}
	}
}
