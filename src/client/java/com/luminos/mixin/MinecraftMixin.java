package com.luminos.mixin;

import com.luminos.ShaderpackSource;
import java.util.Arrays;
import net.minecraft.client.Minecraft;
import net.minecraft.server.packs.repository.RepositorySource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

@Mixin(Minecraft.class)
public class MinecraftMixin {
	// Only the client's resource pack repository is built here (the server's lives elsewhere).
	@ModifyArg(method = "<init>", index = 0, at = @At(value = "INVOKE",
		target = "Lnet/minecraft/server/packs/repository/PackRepository;<init>([Lnet/minecraft/server/packs/repository/RepositorySource;)V"))
	private RepositorySource[] luminos$addSource(RepositorySource[] sources) {
		RepositorySource[] all = Arrays.copyOf(sources, sources.length + 1);
		all[sources.length] = new ShaderpackSource();
		return all;
	}
}
