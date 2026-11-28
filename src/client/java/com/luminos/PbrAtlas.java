package com.luminos;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.TextureUtil;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.SpriteLoader;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import org.slf4j.Logger;
import com.mojang.logging.LogUtils;

/**
 * labPBR companions of the block atlas: luminos:pbr_normal (from NAME_n.png) and luminos:pbr_specular (NAME_s.png).
 * Same size, mip count and sprite layout (incl. padding) as the colour atlas, so the colour UVs sample them.
 * Format RGBA8_UNORM. Missing files give neutral texels: normal (128,128,255,255), specular (0,0,0,0).
 * Animated sprites use the first frame of the _n/_s image. Rebuilt (old textures closed) on every atlas upload.
 */
public final class PbrAtlas {
	private static final Logger LOG = LogUtils.getLogger();
	private static final int NORMAL_DEFAULT = 0xFFFF8080; // ABGR: a=255 b=255 g=128 r=128
	private static final int SPECULAR_DEFAULT = 0;

	private static GpuTexture normalTex, specularTex;
	private static GpuTextureView normalView, specularView;

	/** Set by ShaderpackSource: only packs that read luminos:pbr* pay for the two extra atlases (~340 MB with a 64x pack). */
	public static boolean wanted;

	public static GpuTexture normalTexture() { return normalTex; }
	public static GpuTexture specularTexture() { return specularTex; }
	public static GpuTextureView normalView() { return normalView; }
	public static GpuTextureView specularView() { return specularView; }

	/** Called from TextureAtlasMixin after the block atlas has been uploaded (render thread). */
	public static void rebuild(SpriteLoader.Preparations prep) {
		close();
		try {
			ResourceManager rm = Minecraft.getInstance().getResourceManager();
			int levels = prep.mipLevel() + 1;
			int[][] n = new int[levels][], s = new int[levels][];
			for (int l = 0; l < levels; l++) {
				int sz = Math.max(1, prep.width() >> l) * Math.max(1, prep.height() >> l);
				n[l] = new int[sz];
				s[l] = new int[sz];
				java.util.Arrays.fill(n[l], NORMAL_DEFAULT);
				java.util.Arrays.fill(s[l], SPECULAR_DEFAULT);
			}
			int hitN = 0, hitS = 0;
			for (TextureAtlasSprite sp : prep.regions().values()) {
				Identifier name = sp.contents().name();
				if (place(rm, name, "_n", sp, prep, n)) hitN++;
				if (place(rm, name, "_s", sp, prep, s)) hitS++;
			}
			if (hitN == 0 && hitS == 0) {
				// No sprite has PBR data (e.g. vanilla textures): the G-buffer pass then uses its neutral-PBR variant, no atlas needed
				LOG.info("Luminos: no _n/_s textures in the resource packs, skipping PBR atlases");
				return;
			}
			normalTex = upload("luminos:pbr_normal", prep, n);
			specularTex = upload("luminos:pbr_specular", prep, s);
			GpuDevice dev = RenderSystem.getDevice();
			normalView = dev.createTextureView(normalTex);
			specularView = dev.createTextureView(specularTex);
			LOG.info("Luminos: PBR atlases {}x{} mips={} normal sprites={} specular sprites={}", prep.width(), prep.height(), levels, hitN, hitS);
		} catch (Exception e) {
			LOG.error("Luminos: PBR atlas build failed", e);
			close();
		}
	}

	public static void close() {
		if (normalView != null) normalView.close();
		if (specularView != null) specularView.close();
		if (normalTex != null) normalTex.close();
		if (specularTex != null) specularTex.close();
		normalView = specularView = null;
		normalTex = specularTex = null;
	}

	private static GpuTexture upload(String label, SpriteLoader.Preparations prep, int[][] pix) {
		GpuDevice dev = RenderSystem.getDevice();
		// usage 15 = same flags the vanilla atlas uses (copy dst/src, sampled, render attachment)
		GpuTexture tex = dev.createTexture(() -> label, 15, GpuFormat.RGBA8_UNORM, prep.width(), prep.height(), 1, pix.length);
		var enc = dev.createCommandEncoder();
		for (int l = 0; l < pix.length; l++) {
			int w = Math.max(1, prep.width() >> l), h = Math.max(1, prep.height() >> l);
			try (NativeImage img = new NativeImage(w, h, false)) {
				for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) img.setPixelABGR(x, y, pix[l][y * w + x]);
				enc.writeToTexture(tex, img, l, 0, 0, 0);
			}
		}
		return tex;
	}

	/** Loads NAME<suffix>.png for the sprite, builds its mip chain and writes slot + padding into every level. */
	private static boolean place(ResourceManager rm, Identifier name, String suffix, TextureAtlasSprite sp, SpriteLoader.Preparations prep, int[][] levels) {
		Identifier file = name.withPath(p -> "textures/" + p + suffix + ".png");
		Optional<Resource> res = rm.getResource(file);
		if (res.isEmpty()) return false;
		int w = sp.contents().width(), h = sp.contents().height();
		int[] cur;
		try (InputStream in = res.get().open(); NativeImage img = NativeImage.read(in)) {
			cur = firstFrame(img.getPixelsABGR(), img.getWidth(), img.getHeight(), w, h);
			if (suffix.equals("_n") && System.getProperty("luminos.rebuildheight") != null) cur = withHeight(cur, w, h);   // dev only: rebuilt heights are blurry blobs
		} catch (Exception e) {
			LOG.warn("Luminos: cannot read {}: {}", file, e.toString());
			return false;
		}
		// slot origin = getX/getY, content origin derived from the UV (u0 * atlas width), so padding is exact
		int slotX = sp.getX(), slotY = sp.getY();
		int pad = Math.max(0, Math.round(sp.getU0() * prep.width()) - slotX);
		int cw = w, ch = h;
		for (int l = 0; l < levels.length; l++) {
			if (l > 0) {
				cur = box(cur, cw, ch);
				cw = Math.max(1, cw >> 1);
				ch = Math.max(1, ch >> 1);
			}
			int lw = Math.max(1, prep.width() >> l), lh = Math.max(1, prep.height() >> l);
			int sx = slotX >> l, sy = slotY >> l, p = pad >> l;
			for (int j = -p; j < ch + p; j++) {
				int y = sy + p + j;
				if (y < 0 || y >= lh) continue;
				int srcRow = Math.min(ch - 1, Math.max(0, j)) * cw;
				for (int i = -p; i < cw + p; i++) {
					int x = sx + p + i;
					if (x < 0 || x >= lw) continue;
					levels[l][y * lw + x] = cur[srcRow + Math.min(cw - 1, Math.max(0, i))];
				}
			}
		}
		return true;
	}

	/**
	 * Many labPBR packs leave the height channel (alpha of _n) flat. Then the height is rebuilt from the normal map: the slopes (-nx/nz, -ny/nz)
	 * are integrated with the Frankot-Chellappa FFT method (tiling textures), normalised to 0.55..1 (1 = surface). Only for power-of-two sprites.
	 */
	private static int[] withHeight(int[] px, int w, int h) {
		int amin = 255, amax = 0;
		for (int v : px) { int a = v >>> 24; amin = Math.min(amin, a); amax = Math.max(amax, a); }
		if (amax - amin > 48 || w < 8 || h < 8 || Integer.bitCount(w) != 1 || Integer.bitCount(h) != 1) return px;   // has a real height map (or unsuited)
		double[] gx = new double[w * h], gy = new double[w * h], zero = new double[w * h], gxi = new double[w * h], gyi = new double[w * h];
		double var = 0;
		for (int i = 0; i < px.length; i++) {
			double nx = ((px[i] & 255) / 255.0) * 2 - 1, ny = ((px[i] >> 8 & 255) / 255.0) * 2 - 1;
			double nz = Math.sqrt(Math.max(1e-3, 1 - nx * nx - ny * ny));
			gx[i] = -nx / nz;
			gy[i] = ny / nz;   // image rows grow downwards, labPBR green points up
			var += nx * nx + ny * ny;
		}
		if (var / px.length < 1e-4) return px;   // no relief in the normal map either
		fft2(gx, gxi, w, h, false);
		fft2(gy, gyi, w, h, false);
		double[] hr = new double[w * h], hi = new double[w * h];
		for (int v = 0; v < h; v++) for (int u = 0; u < w; u++) {
			double kx = 2 * Math.PI * (u <= w / 2 ? u : u - w) / w, ky = 2 * Math.PI * (v <= h / 2 ? v : v - h) / h;
			double k2 = kx * kx + ky * ky;
			int i = v * w + u;
			if (k2 == 0) continue;
			// H = (-i kx Gx - i ky Gy) / k2 with complex G = (re, im): -i * (a + ib) = b - ia
			hr[i] = (kx * gxi[i] + ky * gyi[i]) / k2;
			hi[i] = -(kx * gx[i] + ky * gy[i]) / k2;
		}
		fft2(hr, hi, w, h, true);
		double lo = Double.MAX_VALUE, hiV = -Double.MAX_VALUE;
		for (double d : hr) { lo = Math.min(lo, d); hiV = Math.max(hiV, d); }
		if (hiV - lo < 1e-9) return px;
		int[] out = new int[px.length];
		for (int i = 0; i < px.length; i++) {
			double t = (hr[i] - lo) / (hiV - lo);
			t = t * t * (3 - 2 * t);
			t = t * t * (3 - 2 * t);   // twice smoothstep: the integrated normals give round hills, pixel-art relief wants steep edges and flat tops
			int a = (int) Math.round((0.55 + 0.45 * t) * 255);
			out[i] = (px[i] & 0x00FFFFFF) | (a << 24);
		}
		return out;
	}

	/** In-place 2D FFT of (re, im), sizes powers of two; inverse scales by 1/(w*h). */
	private static void fft2(double[] re, double[] im, int w, int h, boolean inverse) {
		double[] r = new double[Math.max(w, h)], m = new double[Math.max(w, h)];
		for (int y = 0; y < h; y++) {
			System.arraycopy(re, y * w, r, 0, w); System.arraycopy(im, y * w, m, 0, w);
			fft1(r, m, w, inverse);
			System.arraycopy(r, 0, re, y * w, w); System.arraycopy(m, 0, im, y * w, w);
		}
		for (int x = 0; x < w; x++) {
			for (int y = 0; y < h; y++) { r[y] = re[y * w + x]; m[y] = im[y * w + x]; }
			fft1(r, m, h, inverse);
			for (int y = 0; y < h; y++) { re[y * w + x] = r[y]; im[y * w + x] = m[y]; }
		}
	}

	private static void fft1(double[] re, double[] im, int n, boolean inverse) {
		for (int i = 1, j = 0; i < n; i++) {
			int bit = n >> 1;
			for (; (j & bit) != 0; bit >>= 1) j ^= bit;
			j ^= bit;
			if (i < j) { double t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t; }
		}
		for (int len = 2; len <= n; len <<= 1) {
			double ang = 2 * Math.PI / len * (inverse ? 1 : -1);
			double wr = Math.cos(ang), wi = Math.sin(ang);
			for (int i = 0; i < n; i += len) {
				double cr = 1, ci = 0;
				for (int k = 0; k < len / 2; k++) {
					int a = i + k, b = i + k + len / 2;
					double xr = re[b] * cr - im[b] * ci, xi = re[b] * ci + im[b] * cr;
					re[b] = re[a] - xr; im[b] = im[a] - xi; re[a] += xr; im[a] += xi;
					double nr = cr * wr - ci * wi; ci = cr * wi + ci * wr; cr = nr;
				}
			}
		}
		if (inverse) for (int i = 0; i < n; i++) { re[i] /= n; im[i] /= n; }
	}

	/** Top frame of an (animation strip) image, nearest-resampled to w x h when the PBR texture has another resolution. */
	private static int[] firstFrame(int[] src, int sw, int sh, int w, int h) {
		int[] out = new int[w * h];
		float scale = (float) sw / w; // frame is sw wide and sw*h/w tall; lower rows are further frames
		for (int y = 0; y < h; y++) {
			int sy = Math.min(sh - 1, (int) (y * scale));
			for (int x = 0; x < w; x++) out[y * w + x] = src[sy * sw + Math.min(sw - 1, (int) (x * scale))];
		}
		return out;
	}

	/** 2x2 box filter per channel (also averages the A channel: height / emission). */
	private static int[] box(int[] src, int w, int h) {
		int nw = Math.max(1, w >> 1), nh = Math.max(1, h >> 1);
		int[] out = new int[nw * nh];
		for (int y = 0; y < nh; y++) for (int x = 0; x < nw; x++) {
			int x0 = Math.min(w - 1, x * 2), x1 = Math.min(w - 1, x * 2 + 1), y0 = Math.min(h - 1, y * 2), y1 = Math.min(h - 1, y * 2 + 1);
			int a = src[y0 * w + x0], b = src[y0 * w + x1], c = src[y1 * w + x0], d = src[y1 * w + x1], r = 0;
			for (int sh = 0; sh < 32; sh += 8) r |= (((a >>> sh & 255) + (b >>> sh & 255) + (c >>> sh & 255) + (d >>> sh & 255) + 2) >> 2) << sh;
			out[y * nw + x] = r;
		}
		return out;
	}

	/** Dev: writes block atlas + both PBR atlases (mip 0) as PNG into dir (async GPU readback). */
	public static void dump(Path dir) {
		try {
			Files.createDirectories(dir);
			TextureAtlas atlas = (TextureAtlas) Minecraft.getInstance().getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS);
			TextureUtil.writeAsPNG(dir, "color", atlas.getTexture(), 0, p -> p);
			if (normalTex != null) TextureUtil.writeAsPNG(dir, "normal", normalTex, 0, p -> p);
			if (specularTex != null) TextureUtil.writeAsPNG(dir, "specular", specularTex, 0, p -> p);
			if (normalTex != null) TextureUtil.writeAsPNG(dir, "normal_mip2", normalTex, 2, p -> p);
			LOG.info("Luminos: dumped atlases to {} (color {}x{}, pbr {}x{})", dir, atlas.getTexture().getWidth(0), atlas.getTexture().getHeight(0),
				normalTex == null ? -1 : normalTex.getWidth(0), normalTex == null ? -1 : normalTex.getHeight(0));
		} catch (Exception e) {
			LOG.error("Luminos: atlas dump failed", e);
		}
	}
}
