package com.luminos.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.QuadInstance;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Block-id channel for shader packs (the vanilla vertex has no block id): vertices of leaf blocks get colour alpha 254/255
 * (invisible), everything else stays 255. A pack's terrain.vsh can then tell swaying foliage (leaves) apart from tinted
 * full cubes such as grass blocks, whose faces must not move. See also IndigoBlockRendererMixin (Fabric API's renderer
 * replaces this class on the chunk-building path).
 */
@Mixin(ModelBlockRenderer.class)
public class ModelBlockRendererMixin {
	@WrapOperation(method = "putQuadWithTint", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/QuadInstance;multiplyColor(I)V"))
	private void luminos$tagLeaves(QuadInstance quad, int tint, Operation<Void> original, @Local(argsOnly = true) BlockState state) {
		original.call(quad, state.is(BlockTags.LEAVES) ? (tint & 0x00FFFFFF) | 0xFE000000 : tint);
	}
}
