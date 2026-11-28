package com.luminos.mixin;

import com.luminos.PbrAtlas;
import net.minecraft.client.renderer.texture.SpriteLoader;
import net.minecraft.client.renderer.texture.TextureAtlas;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(TextureAtlas.class)
public class TextureAtlasMixin {
	// Runs on the render thread after every (re)build of an atlas; only the block atlas gets PBR companions.
	@Inject(method = "upload", at = @At("TAIL"))
	private void luminos$pbr(SpriteLoader.Preparations prep, CallbackInfo ci) {
		if (((TextureAtlas) (Object) this).location().equals(TextureAtlas.LOCATION_BLOCKS)) {
			if (PbrAtlas.wanted) PbrAtlas.rebuild(prep);
			else PbrAtlas.close();
		}
	}
}
