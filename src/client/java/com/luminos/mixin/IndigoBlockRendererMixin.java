package com.luminos.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.MutableQuadView;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

/** Same leaf tag as ModelBlockRendererMixin, for Fabric API's Indigo renderer (the one used when Fabric API is installed). */
@org.spongepowered.asm.mixin.Pseudo
@Mixin(targets = "net.fabricmc.fabric.impl.client.indigo.renderer.render.AltModelBlockRendererImpl")
public class IndigoBlockRendererMixin {
	@Shadow private BlockState blockState;

	@WrapOperation(method = "tintQuad", at = @At(value = "INVOKE", target = "Lnet/fabricmc/fabric/api/client/renderer/v1/mesh/MutableQuadView;multiplyColor(I)Lnet/fabricmc/fabric/api/client/renderer/v1/mesh/MutableQuadView;"))
	private MutableQuadView luminos$tagLeaves(MutableQuadView quad, int tint, Operation<MutableQuadView> original) {
		return original.call(quad, blockState.is(BlockTags.LEAVES) ? (tint & 0x00FFFFFF) | 0xFE000000 : tint);
	}
}
