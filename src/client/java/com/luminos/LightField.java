package com.luminos;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector4f;

/**
 * Coloured block light and the light held in the player's hands.
 * Emitting blocks (light emission > 2) around the camera are splatted into a coarse 3D colour grid (2 block cells, 64 x 32 x 64 blocks) that is
 * uploaded as the 128 x 128 target "luminos:lightgrid": Y slices tiled 4 x 4, each 32 x 32 (x, z); rgb = light colour, a = strength 0..1.
 * Packs read it with {"sampler_name":"LightGrid","target":"luminos:lightgrid"} and LuminosFrame.GridOrigin / Held. See docs/PACK_FORMAT.md.
 */
public class LightField {
	public static final Identifier ID = Identifier.parse("luminos:lightgrid");
	public static boolean enabled;
	static final int NX = 32, NY = 16, NZ = 32, CELL = 2, MAX_EMITTERS = 500;
	/** Vanilla's block light is warm: blocks of this colour leave the shader's light unchanged. */
	static final float[] WARM = { 1.0f, 0.82f, 0.62f };

	/** rgb colour and emission level (0..15) of the strongest light in the player's hands; level 0 = none. */
	public static final Vector4f held = new Vector4f();
	/** World position of the grid's minimum corner and the cell size, for LuminosFrame.GridOrigin. */
	public static final Vector4f origin = new Vector4f(0, 0, 0, CELL);

	private static TextureTarget target;
	private static long lastScan = Long.MIN_VALUE;
	private static int ox = Integer.MIN_VALUE, oy, oz;

	public static boolean hasTarget() { return target != null; }

	public static TextureTarget target() {
		if (target == null) target = new TextureTarget("luminos_lightgrid", NX * 4, NZ * 4, GpuFormat.RGBA8_UNORM, null);
		return target;
	}

	/** Colour of the light a block gives off (the same warm colour as vanilla's block light for ordinary torches). */
	static float[] colorOf(Block b) {
		String p = BuiltInRegistries.BLOCK.getKey(b).getPath();
		if (p.contains("soul")) return new float[] { 0.22f, 0.58f, 1.0f };
		if (p.contains("redstone")) return new float[] { 1.0f, 0.12f, 0.08f };
		if (p.contains("nether_portal")) return new float[] { 0.7f, 0.22f, 1.0f };
		if (p.contains("crying_obsidian")) return new float[] { 0.5f, 0.18f, 1.0f };
		if (p.contains("amethyst")) return new float[] { 0.75f, 0.42f, 1.0f };
		if (p.contains("sea_lantern") || p.contains("conduit")) return new float[] { 0.55f, 0.95f, 1.0f };
		if (p.contains("verdant_froglight")) return new float[] { 0.45f, 1.0f, 0.45f };
		if (p.contains("pearlescent_froglight")) return new float[] { 1.0f, 0.55f, 0.9f };
		if (p.contains("end_rod") || p.contains("beacon") || p.contains("end_gateway")) return new float[] { 0.9f, 0.95f, 1.0f };
		if (p.contains("sculk")) return new float[] { 0.1f, 0.85f, 0.8f };
		if (p.equals("lava") || p.contains("magma") || p.contains("fire") && !p.contains("campfire")) return new float[] { 1.0f, 0.5f, 0.2f };
		return WARM;
	}

	private static void updateHeld(Minecraft mc) {
		held.set(WARM[0], WARM[1], WARM[2], 0f);
		if (mc.player == null) return;
		for (ItemStack s : new ItemStack[] { mc.player.getMainHandItem(), mc.player.getOffhandItem() }) {
			if (s.isEmpty()) continue;
			int level = 0;
			float[] col = WARM;
			if (s.getItem() instanceof BlockItem bi) {
				level = bi.getBlock().defaultBlockState().getLightEmission();
				col = colorOf(bi.getBlock());
			} else if (BuiltInRegistries.ITEM.getKey(s.getItem()).getPath().equals("lava_bucket")) {
				level = 15;
				col = colorOf(net.minecraft.world.level.block.Blocks.LAVA);
			}
			if (level > held.w) held.set(col[0], col[1], col[2], level);
		}
	}

	/** Called once per frame before the main pass (no render pass open). */
	public static void update(Vec3 cam) {
		Minecraft mc = Minecraft.getInstance();
		updateHeld(mc);
		if (mc.level == null) return;
		int cx = (int) Math.floor(cam.x / CELL) * CELL - NX * CELL / 2;
		int cy = (int) Math.floor(cam.y / CELL) * CELL - NY * CELL / 2;
		int cz = (int) Math.floor(cam.z / CELL) * CELL - NZ * CELL / 2;
		origin.set(cx, cy, cz, CELL);
		long now = mc.level.getGameTime();
		if (target != null && cx == ox && cy == oy && cz == oz && now - lastScan < 10) return;   // blocks change rarely: rescan twice a second
		ox = cx; oy = cy; oz = cz; lastScan = now;
		upload(mc, cx, cy, cz);
	}

	private static void upload(Minecraft mc, int gx, int gy, int gz) {
		float[] acc = new float[NX * NY * NZ * 4];
		int emitters = 0;
		int minSecY = mc.level.getMinSectionY();
		outer:
		for (int chx = Math.floorDiv(gx, 16) - 1; chx <= Math.floorDiv(gx + NX * CELL, 16) + 1; chx++) {
			for (int chz = Math.floorDiv(gz, 16) - 1; chz <= Math.floorDiv(gz + NZ * CELL, 16) + 1; chz++) {
				net.minecraft.world.level.chunk.ChunkAccess chunk = mc.level.getChunk(chx, chz, ChunkStatus.FULL, false);
				if (chunk == null) continue;
				LevelChunkSection[] secs = chunk.getSections();
				for (int si = 0; si < secs.length; si++) {
					LevelChunkSection sec = secs[si];
					int sy = (minSecY + si) * 16;
					if (sy + 16 < gy - 16 || sy > gy + NY * CELL + 16) continue;
					if (sec.hasOnlyAir() || !sec.maybeHas(st -> st.getLightEmission() > 2)) continue;
					for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
						var st = sec.getBlockState(x, y, z);
						int em = st.getLightEmission();
						if (em <= 2) continue;
						splat(acc, chx * 16 + x + 0.5f, sy + y + 0.5f, chz * 16 + z + 0.5f, em, colorOf(st.getBlock()), gx, gy, gz);
						if (++emitters >= MAX_EMITTERS) break outer;
					}
				}
			}
		}
		try (NativeImage img = new NativeImage(NX * 4, NZ * 4, false)) {
			for (int iy = 0; iy < NY; iy++) for (int iz = 0; iz < NZ; iz++) for (int ix = 0; ix < NX; ix++) {
				int i = ((iy * NZ + iz) * NX + ix) * 4;
				float w = acc[i + 3];
				int px = (iy % 4) * NX + ix, py = (iy / 4) * NZ + iz;
				if (w <= 0f) { img.setPixelABGR(px, py, 0); continue; }
				int r = Math.min(255, Math.round(acc[i] / w * 255f)), g = Math.min(255, Math.round(acc[i + 1] / w * 255f)), b = Math.min(255, Math.round(acc[i + 2] / w * 255f));
				int a = Math.min(255, Math.round(Math.min(w, 1f) * 255f));
				img.setPixelABGR(px, py, a << 24 | b << 16 | g << 8 | r);
			}
			RenderSystem.getDevice().createCommandEncoder().writeToTexture(target().getColorTexture(), img);
		}
	}

	/** Adds one emitter: every cell within its light radius gets the colour weighted by the remaining light level. */
	private static void splat(float[] acc, float x, float y, float z, int level, float[] col, int gx, int gy, int gz) {
		int r = level / CELL + 1;
		int cx = (int) Math.floor((x - gx) / CELL), cy = (int) Math.floor((y - gy) / CELL), cz = (int) Math.floor((z - gz) / CELL);
		for (int iy = Math.max(0, cy - r); iy <= Math.min(NY - 1, cy + r); iy++)
			for (int iz = Math.max(0, cz - r); iz <= Math.min(NZ - 1, cz + r); iz++)
				for (int ix = Math.max(0, cx - r); ix <= Math.min(NX - 1, cx + r); ix++) {
					float dx = gx + (ix + 0.5f) * CELL - x, dy = gy + (iy + 0.5f) * CELL - y, dz = gz + (iz + 0.5f) * CELL - z;
					float w = (level - (float) Math.sqrt(dx * dx + dy * dy + dz * dz)) / 15f;
					if (w <= 0f) continue;
					int i = ((iy * NZ + iz) * NX + ix) * 4;
					acc[i] += col[0] * w; acc[i + 1] += col[1] * w; acc[i + 2] += col[2] * w; acc[i + 3] += w;
				}
	}
}
