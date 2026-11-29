package com.luminos;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.util.Optional;
import java.util.OptionalDouble;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import net.minecraft.client.renderer.chunk.ChunkSectionLayerGroup;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import net.minecraft.resources.Identifier;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

/**
 * Renders the visible terrain a second time from the sun into a depth texture ("luminos:shadow").
 * Packs read it as a post-chain input: {"sampler_name":"Shadow","target":"luminos:shadow","use_depth_buffer":true}.
 */
public class ShadowRenderer {
	public static final Identifier ID = Identifier.parse("luminos:shadow");
	/** Shadow map side in texels: 2048, 4096 above 128 blocks (~190 MB), 8192 above 512 blocks (~770 MB of GPU memory; a texel would be too coarse otherwise). Packs read it from LuminosFrame.Extra.w. */
	public static int size = 2048;
	private static int sizeFor(float radius) { return cascades ? (cascadeNeeded(radius) > 1 ? 4096 : 2048) : radius > 512f ? 8192 : radius > 128f ? 4096 : 2048; }
	/** Number of cascades rendered for a shadow distance: fixed radii 24/72/200 narrower than the full one, plus the full one (a single 2048 map needs no 4096 atlas). */
	private static int cascadeNeeded(float radius) {
		int n = 0;
		for (float c : new float[] { 24f, 72f, 200f }) if (c < radius * 0.85f && n < cascadeCount - 1) n++;
		return n + 1;
	}
	public static void setCascadeCount(int n) { cascadeCount = n; resize(sizeFor(RADIUS)); }
	/** Cascaded shadow maps (pack declares LuminosFrame.Casc0..3): one 4096 atlas, four 2048 quadrants, each a sun view of a different radius. Set by ShaderpackSource. */
	public static boolean cascades;
	/** /luminos cascades: how many cascades the cascaded pack renders (1..4). */
	public static int cascadeCount = Integer.getInteger("luminos.cascades", 4);
	private static final int CASC_TEX = 2048;
	private static final float[] cascRadius = new float[4];
	private static final Matrix4f[] cascVP = { new Matrix4f(), new Matrix4f(), new Matrix4f(), new Matrix4f() };
	private static final ProjectionMatrixBuffer[] cascProj = new ProjectionMatrixBuffer[4];

	public static void setCascades(boolean on) {
		if (on == cascades) return;
		cascades = on;
		resize(sizeFor(RADIUS));
	}

	private static void resize(int s) {
		if (s == size) return;
		size = s;
		if (target != null) { target.destroyBuffers(); target = null; projection.close(); projection = null; }
		// A post chain that is still running for a frame after the pack switch may ask for the colour target: keep one, at the new size.
		boolean hadColor = colorTarget != null;
		if (hadColor) { colorTarget.destroyBuffers(); colorTarget = null; }
		for (int i = 0; i < 4; i++) if (cascProj[i] != null) { cascProj[i].close(); cascProj[i] = null; }
		if (hadColor) colorTarget();
	}
	public static float RADIUS = initRadius();
	private static float initRadius() { float r = LuminosConfig.shadowDistance(); size = sizeFor(r); return r; }

	/** /luminos shadowdistance: changes the radius and, if the map size class changes, drops the targets (recreated on the next frame). */
	public static void setRadius(float radius) {
		RADIUS = radius;
		resize(sizeFor(radius));
	}   // half-width of the shadowed area around the camera, in blocks (/luminos shadowdistance)

	/** Toggled by /luminos shadows; the extra pass is skipped while off. */
	public static boolean enabled;
	/** Pack reads luminos:shadow_color: also render translucent terrain (glass, water) as a multiplicative tint. */
	public static boolean colorEnabled;
	public static final Identifier COLOR_ID = Identifier.parse("luminos:shadow_color");
	/** True while the translucent shadow pass draws; ChunkSectionLayerMixin swaps in the tint pipeline then. */
	public static boolean glassPass;
	/** True while the opaque shadow draw runs: cut-out terrain then uses the blurred-alpha pipeline. */
	public static boolean cutoutPass;
	private static com.mojang.renderpearl.api.pipeline.RenderPipeline cutout, cutoutMulti;
	private static TextureTarget colorTarget;
	private static com.mojang.renderpearl.api.pipeline.RenderPipeline glass, glassMulti;
	private static boolean logged;
	private static int dbgFrames;
	private static int uploadLogs;

	private static TextureTarget target;
	private static ProjectionMatrixBuffer projection;

	/** Sun (or moon at night) view and ortho projection, camera-relative; shared with the lighting uniforms later. */
	public static final Matrix4f sunView = new Matrix4f();
	public static final Matrix4f sunProj = new Matrix4f();
	private static final Matrix4f invProj = new Matrix4f();
	private static final Matrix4f invView = new Matrix4f();
	private static final Matrix4f shadowVP = new Matrix4f();
	public static final Vector4f sunDirection = new Vector4f(0, 1, 0, 0);
	private static final Matrix4f viewProj = new Matrix4f();   // world (camera-relative) -> stored-depth clip space
	private static boolean frameValid;
	private static float sunHeight = 1f;                     // real sun elevation (-1..1), unlike sunDirection which is clamped and flips to the moon at night
	private static final Vector3f camPos = new Vector3f();
	private static final Matrix4f prevViewProj = new Matrix4f();   // previous frame, for temporal reprojection of the shadow factor
	private static final Vector3f prevCamPos = new Vector3f();
	public static boolean frameValid() { return frameValid; }

	/**
	 * Fills a pack's "LuminosFrame" uniform block, std140: mat4 InvProj, mat4 InvView, mat4 ShadowVP, vec4 SunDir,
	 * mat4 ViewProj, vec4 Extra (x = time in seconds wrapped at 2000*pi so integer rad/s frequencies loop seamlessly,
	 * y = sun elevation -1..1, z = shadow half-width RADIUS in blocks, w = shadow map size in texels), vec4 CamPos (absolute camera position, for world-anchored animation), mat4 PrevViewProj, vec4 PrevCamPos, vec4 Options (pack options, see PackOptions), mat4 Casc0..Casc3 (cascade i: camera-relative world -> cascade-local clip, depth already stored-depth; atlas uv = (xy*0.5+0.5)*0.5 + vec2(i&1, i>>1)*0.5), vec4 CascR (cascade radii in blocks, 0 = unused), vec4 Held (rgb colour and emission level 0..15 of the light in the player's hands), vec4 OptionsB/OptionsC/OptionsD (pack options 4-15), vec4 GridOrigin (world position of the light grid's minimum corner, w = cell size).
	 * Packs may declare only a prefix of this (older layout); the write is cut to the declared size.
	 * Pack JSON declares the block with placeholder values (that gives it its size); this overwrites it each frame.
	 * Positions are camera-relative world axes: world = InvView * (InvProj * clip).
	 */
	public static void writeFrameUniform(com.mojang.renderpearl.api.commands.CommandEncoder encoder, com.mojang.renderpearl.api.buffers.GpuBuffer buffer) {
		if (!frameValid) { if (uploadLogs++ < 3) com.mojang.logging.LogUtils.getLogger().info("Luminos: frame data not valid yet"); return; }
		try (org.lwjgl.system.MemoryStack stack = org.lwjgl.system.MemoryStack.stackPush()) {
			var mc = net.minecraft.client.Minecraft.getInstance();
			double ticks = mc.level == null ? 0 : mc.level.getGameTime() + mc.getDeltaTracker().getGameTimeDeltaPartialTick(false);
			float seconds = (float) ((ticks / 20.0) % (2000.0 * Math.PI));
			java.nio.ByteBuffer data = com.mojang.blaze3d.buffers.Std140Builder.onStack(stack, 5 * 64 + 64 + 16 + 4 * 64 + 16 + 32 + 48)
				.putMat4f(invProj).putMat4f(invView).putMat4f(shadowVP).putVec4(sunDirection)
				.putMat4f(viewProj).putVec4(seconds, sunHeight, RADIUS, size).putVec4(camPos.x, camPos.y, camPos.z, 0f)
				.putMat4f(prevViewProj).putVec4(prevCamPos.x, prevCamPos.y, prevCamPos.z, 0f)
				.putVec4(PackOptions.values[0], PackOptions.values[1], PackOptions.values[2], PackOptions.values[3])
				.putMat4f(cascVP[0]).putMat4f(cascVP[1]).putMat4f(cascVP[2]).putMat4f(cascVP[3])
				.putVec4(cascRadius[0], cascRadius[1], cascRadius[2], cascRadius[3])
				.putVec4(LightField.held.x, LightField.held.y, LightField.held.z, LightField.held.w)
				.putVec4(LightField.origin.x, LightField.origin.y, LightField.origin.z, LightField.origin.w)
				.putVec4(PackOptions.values[4], PackOptions.values[5], PackOptions.values[6], PackOptions.values[7])
				.putVec4(PackOptions.values[8], PackOptions.values[9], PackOptions.values[10], PackOptions.values[11])
				.putVec4(PackOptions.values[12], PackOptions.values[13], PackOptions.values[14], PackOptions.values[15]).get();
			if (data.remaining() > buffer.size()) data.limit(data.position() + (int) buffer.size());
			encoder.writeToBuffer(buffer.slice(), data);
			if (uploadLogs++ < 1) com.mojang.logging.LogUtils.getLogger().info("Luminos: wrote LuminosFrame ({} bytes)", buffer.size());
		}
	}

	public static boolean hasTarget() {
		return target != null;
	}

	/** Frees the targets nothing needs any more (pack off, or pack without luminos:shadow_color); LevelRendererMixin calls this after a grace period. */
	public static void releaseUnused() {
		idleShadow = enabled ? 0 : idleShadow + 1;
		idleColor = enabled && colorEnabled ? 0 : idleColor + 1;
		if (idleShadow == 120 && target != null) {
			target.destroyBuffers();
			target = null;
			projection.close();
			projection = null;
			for (int i = 0; i < 4; i++) if (cascProj[i] != null) { cascProj[i].close(); cascProj[i] = null; }
		}
		if (idleColor == 120 && colorTarget != null) {
			colorTarget.destroyBuffers();
			colorTarget = null;
		}
	}
	private static int idleShadow, idleColor;

	/** Created on first use; the post chain may ask for it before the first shadow pass has run. */
	public static TextureTarget target() {
		if (target == null) {
			// shortcut: formats assumed equal to the main target's (RGBA8 + D32F) so vanilla terrain pipelines accept this target
			target = new TextureTarget("luminos_shadow", size, size, GpuFormat.RGBA8_UNORM, GpuFormat.D32_FLOAT);
			projection = new ProjectionMatrixBuffer("luminos_shadow");
		}
		return target;
	}

	/** Created on first use, like target(); colour only (the translucent pass borrows the shadow target's depth). */
	public static TextureTarget colorTarget() {
		if (colorTarget == null) colorTarget = new TextureTarget("luminos_shadow_color", size, size, GpuFormat.RGBA8_UNORM, null);
		return colorTarget;
	}

	public static boolean hasColorTarget() { return colorTarget != null; }

	/** Vanilla terrain pipeline with our shaders: dst = dst * src (white-cleared target), test against shadow depth, no depth write. */
	public static com.mojang.renderpearl.api.pipeline.RenderPipeline cutoutPipeline(boolean multiDraw) {
		if (cutout == null) {
			try {
				var cls = net.minecraft.client.renderer.RenderPipelines.class;
				cutout = buildCutout(cls, "TERRAIN_SNIPPET", "pipeline/luminos_cutout_shadow");
				cutoutMulti = buildCutout(cls, "MULTIDRAW_TERRAIN_SNIPPET", "pipeline/luminos_cutout_shadow_multidraw");
			} catch (ReflectiveOperationException e) {
				throw new IllegalStateException(e);
			}
		}
		return multiDraw ? cutoutMulti : cutout;
	}

	// Vanilla terrain vertex shader (so a pack's wind applies), our own fragment shader, no blending.
	private static com.mojang.renderpearl.api.pipeline.RenderPipeline buildCutout(Class<?> cls, String snippet, String loc) throws ReflectiveOperationException {
		var f = cls.getDeclaredField(snippet);
		f.setAccessible(true);
		var snip = (com.mojang.renderpearl.api.pipeline.RenderPipeline.Snippet) f.get(null);
		return com.mojang.renderpearl.api.pipeline.RenderPipeline.builder(snip)
			.withLocation(Identifier.parse("luminos:" + loc))
			.withVertexShader(Identifier.parse("minecraft:core/terrain"))
			.withFragmentShader(Identifier.parse("luminos:core/shadow_cutout"))
			.withColorTargetState(com.mojang.renderpearl.api.pipeline.ColorTargetState.DEFAULT)
			.withShaderDefine("ALPHA_CUTOUT", 0.5f)
			.build();
	}

	public static com.mojang.renderpearl.api.pipeline.RenderPipeline glassPipeline(boolean multiDraw) {
		if (glass == null) {
			try {
				// shortcut: the terrain snippets are private in RenderPipelines; read them reflectively instead of an access widener
				var cls = net.minecraft.client.renderer.RenderPipelines.class;
				glass = buildGlass(cls, "TERRAIN_SNIPPET", "pipeline/luminos_glass_shadow", "");
				glassMulti = buildGlass(cls, "MULTIDRAW_TERRAIN_SNIPPET", "pipeline/luminos_glass_shadow_multidraw", "");
			} catch (ReflectiveOperationException e) {
				throw new IllegalStateException(e);
			}
		}
		return multiDraw ? glassMulti : glass;
	}

	private static com.mojang.renderpearl.api.pipeline.RenderPipeline buildGlass(Class<?> cls, String snippet, String loc, String unused) throws ReflectiveOperationException {
		var f = cls.getDeclaredField(snippet);
		f.setAccessible(true);
		var snip = (com.mojang.renderpearl.api.pipeline.RenderPipeline.Snippet) f.get(null);
		var mul = new com.mojang.renderpearl.api.pipeline.BlendFunction(
			com.mojang.renderpearl.api.pipeline.BlendFactor.ZERO, com.mojang.renderpearl.api.pipeline.BlendFactor.SRC_COLOR,
			com.mojang.renderpearl.api.pipeline.BlendFactor.ZERO, com.mojang.renderpearl.api.pipeline.BlendFactor.SRC_ALPHA);   // alpha = product of 'lets light through' (0 for opaque translucent-layer texels)
		return com.mojang.renderpearl.api.pipeline.RenderPipeline.builder(snip)
			.withLocation(Identifier.parse("luminos:" + loc))
			.withVertexShader(Identifier.parse("luminos:core/shadow_translucent"))
			.withFragmentShader(Identifier.parse("luminos:core/shadow_translucent"))
			.withColorTargetState(new com.mojang.renderpearl.api.pipeline.ColorTargetState(mul))
			.withDepthStencilState(new com.mojang.renderpearl.api.pipeline.DepthStencilState(com.mojang.renderpearl.api.pipeline.CompareOp.GREATER_THAN_OR_EQUAL, false))
			.withShaderDefine("ALPHA_CUTOUT", 0.1f)
			.build();
	}

	private static float dbgAngle = -99f;
	/** Draw list for the shadow passes: every section inside the sun volume, independent of what the camera sees (set by LevelRendererMixin). */
	public static net.minecraft.client.renderer.chunk.ChunkSectionsToRender shadowChunks;
	public static boolean buildingShadowList;
	/** Level projection including view bobbing (captured by GameRendererMixin each frame). */
	public static final Matrix4f levelProjection = new Matrix4f();
	public static boolean levelProjectionValid;
	/** Blocks around the camera within which sections cast into the shadow map. */
	public static double casterRange() { return RADIUS * 1.25; }

	/** Frustum of the shadow map's volume (camera-relative sun view, orthographic, a little padded) for choosing casters. */
	public static net.minecraft.client.renderer.culling.Frustum cullFrustum(net.minecraft.world.phys.Vec3 cam) {
		Matrix4f proj = new Matrix4f().setOrtho(-RADIUS - 8, RADIUS + 8, -RADIUS - 8, RADIUS + 8, 0f, RADIUS * 3);
		var f = new net.minecraft.client.renderer.culling.Frustum(new Matrix4f(sunView), proj);
		f.prepare(cam.x, cam.y, cam.z);
		return f;
	}
	/** Sun angle quantum in radians for the shadow map orientation (a full day is 2*pi); -Dluminos.sunstep=0 disables. */
	public static float SUN_STEP = Float.parseFloat(System.getProperty("luminos.sunstep", String.valueOf(LuminosConfig.sunStep())));
	public static void render(ChunkSectionsToRender chunks, Matrix4f cameraView, Matrix4f cameraProj, net.minecraft.world.phys.Vec3 cameraPos, float sunAngle, GpuSampler sampler, GpuTextureView atlas) {
		target(); // make sure the target and projection buffer exist
		prevViewProj.set(viewProj);
		prevCamPos.set(camPos);
		if (System.getProperty("luminos.autotest.logsun") != null && sunAngle != dbgAngle) { dbgAngle = sunAngle; com.mojang.logging.LogUtils.getLogger().info("Luminos sun: angle={} t={}", sunAngle, System.nanoTime() / 1000000 % 100000); }
		if (!logged) { logged = true; com.mojang.logging.LogUtils.getLogger().info("Luminos: shadow pass running with {}", chunks.getClass().getSimpleName()); }

		// Sun direction as in the vanilla sky: (-sin a, cos a, 0); at night the moon sits opposite.
		// The shadow map is only re-oriented in small steps: a map that rotates a little every frame re-rasterises all its
		// edges every frame (crawling, flickering shadows while the camera moves). Between steps it is bit-identical.
		float lightAngle = SUN_STEP > 0f ? Math.round(sunAngle / SUN_STEP) * SUN_STEP : sunAngle;
		Vector3f dir = new Vector3f((float) -Math.sin(lightAngle), (float) Math.cos(lightAngle), 0f);
		if (dir.y < 0) dir.negate();
		if (dir.y < 0.15f) { dir.y = 0.15f; dir.normalize(); } // keep the light from going horizontal
		// Tilt the sun path (like Iris' sunPathRotation): with the sun in the X-Y plane every +-Z face is exactly edge-on to
		// the light, so its shadow test is chaotic. A fixed Z component gives every face a stable lit/unlit state.
		dir.z = 0.4f; dir.normalize();

		sunView.identity().lookAt(new Vector3f(dir).mul(RADIUS * 2), new Vector3f(), new Vector3f(0, 0, 1));
		// Vanilla 26.3 uses reversed-Z (depth cleared to 0.0, test GREATER_THAN_OR_EQUAL, 1.0 = nearest), so swap
		// near and far. Its vertex stage also expects OpenGL-style clip z in [-1,1] and remaps it to [0,1] itself
		// (measured: stored depth = (z + 1) / 2), so build the matrix GL-style (zZeroToOne = false).
		// Snap the window to whole shadow texels in WORLD space, otherwise shadow edges shimmer as the camera moves.
		float texel = 2 * RADIUS / size;
		float lx = (float) (sunView.m00() * cameraPos.x + sunView.m10() * cameraPos.y + sunView.m20() * cameraPos.z);
		float ly = (float) (sunView.m01() * cameraPos.x + sunView.m11() * cameraPos.y + sunView.m21() * cameraPos.z);
		float dx = Math.round(lx / texel) * texel - lx;
		float dy = Math.round(ly / texel) * texel - ly;
		// The backend decides the clip-z convention: Vulkan matrices are built for [0,1] (zZeroToOne), OpenGL ones for
		// [-1,1] with the driver mapping to [0,1] when storing. Stored depth is always [0,1], reversed (1 = nearest).
		boolean zZeroToOne = RenderSystem.getDevice().getDeviceInfo().isZZeroToOne();
		Matrix4f toStoredDepth = new Matrix4f();
		if (!zZeroToOne) toStoredDepth.m22(0.5f).m32(0.5f);   // z' = (z + w) / 2
		sunProj.identity().setOrtho(-RADIUS + dx, RADIUS + dx, -RADIUS + dy, RADIUS + dy, RADIUS * 4, 0f, zZeroToOne);

		// Values for the LuminosFrame uniform block that post passes read (see writeFrameUniform).
		// CameraRenderState.projectionMatrix is OpenGL-style (reversed infinite far, ndc z in [-1,1]); the depth buffer holds
		// the Vulkan variant, depth = (ndc.z + 1) / 2 = near / distance. Fold that remap in so InvProj undoes real depths.
		toStoredDepth.mul(cameraProj, invProj).invert();
		if (!Float.isFinite(invProj.m00())) { frameValid = false; return; }
		cameraView.invert(invView);
		// Shaders compare against stored depth, so fold the same [-1,1] -> [0,1] remap into the shadow matrix.
		new Matrix4f(toStoredDepth).mul(sunProj).mul(sunView).get(shadowVP);
		sunDirection.set(dir.x, dir.y, dir.z, 0f);
		sunHeight = (float) Math.cos(sunAngle);
		camPos.set((float) cameraPos.x, (float) cameraPos.y, (float) cameraPos.z);
		new Matrix4f(toStoredDepth).mul(cameraProj).mul(cameraView).get(viewProj);
		frameValid = true;
		if (cascades) { renderCascades(chunks, cameraView, cameraPos, zZeroToOne, toStoredDepth, sampler, atlas); return; }

		// Reuse the frame's own chunk draw list (a second prepareChunkRenders would resize shared buffers and close
		// the ones the main pass still uses). Its TerrainUniform holds the camera's ModelViewMat V, and the vertex
		// shader computes ProjMat * V * pos, so ProjMat = SunProj * SunView * inverse(V) yields SunProj * SunView * pos.
		Matrix4f shadowProj = new Matrix4f(sunProj).mul(sunView).mul(new Matrix4f(cameraView).invert());
		// Buffer writes are not allowed while a render pass is open, so upload the projection first.
		var sunProjSlice = projection.getBuffer(shadowProj);
		var encoder = RenderSystem.getDevice().createCommandEncoder();
		try (RenderPass pass = encoder.createRenderPass(() -> "luminos shadow", target.getColorTextureView(),
			Optional.of(new Vector4f(0, 0, 0, 0)), target.getDepthTextureView(), OptionalDouble.of(0.0))) {
			RenderSystem.bindDefaultUniforms(pass);
			pass.setUniform("Projection", sunProjSlice);
			// OPAQUE = solid + cutout; terrain.fsh discards transparent texels, so light passes through leaf gaps
			cutoutPass = true;
			try {
				(shadowChunks != null ? shadowChunks : chunks).renderGroup(ChunkSectionLayerGroup.OPAQUE, pass, sampler, atlas, false);
			} finally {
				cutoutPass = false;
			}
		}
		if (!colorEnabled) return;
		// Translucent surfaces between the sun and the opaque occluder: depth-test against the opaque shadow depth.
		try (RenderPass pass = encoder.createRenderPass(() -> "luminos shadow color", colorTarget().getColorTextureView(),
			Optional.of(new Vector4f(1, 1, 1, 1)), target.getDepthTextureView(), OptionalDouble.empty())) {
			RenderSystem.bindDefaultUniforms(pass);
			pass.setUniform("Projection", sunProjSlice);
			glassPass = true;
			try {
				(shadowChunks != null ? shadowChunks : chunks).renderGroup(ChunkSectionLayerGroup.TRANSLUCENT, pass, sampler, atlas, false);
			} finally {
				glassPass = false;
			}
		}
	}

	/** Renders the four cascades into their quadrants of the atlas (opaque, then glass tint for the two nearest). */
	private static void renderCascades(ChunkSectionsToRender chunks, Matrix4f cameraView, net.minecraft.world.phys.Vec3 cameraPos, boolean z01, Matrix4f toStoredDepth, GpuSampler sampler, GpuTextureView atlas) {
		int n = 0;
		for (float c : new float[] { 24f, 72f, 200f }) if (c < RADIUS * 0.85f && n < cascadeCount - 1) cascRadius[n++] = c;   // -Dluminos.cascades=N: dev switch for A/B tests   // fine near cascade (24 blocks = 0.023 block texels): sharp glass tint and contact shadows; skip cascades nearly as wide as the full one
		cascRadius[n++] = RADIUS;
		for (int i = n; i < 4; i++) cascRadius[i] = 0f;
		Matrix4f inv = new Matrix4f(cameraView).invert();
		float lx = (float) (sunView.m00() * cameraPos.x + sunView.m10() * cameraPos.y + sunView.m20() * cameraPos.z);
		float ly = (float) (sunView.m01() * cameraPos.x + sunView.m11() * cameraPos.y + sunView.m21() * cameraPos.z);
		com.mojang.renderpearl.api.buffers.GpuBufferSlice[] slices = new com.mojang.renderpearl.api.buffers.GpuBufferSlice[n];
		for (int i = 0; i < n; i++) {
			float r = cascRadius[i], texel = 2 * r / CASC_TEX;
			float dx = Math.round(lx / texel) * texel - lx, dy = Math.round(ly / texel) * texel - ly;   // per-cascade texel snapping
			// Depth range stays RADIUS * 4 for every cascade: only the xy extent shrinks, so tall casters are never clipped.
			Matrix4f proj = new Matrix4f().setOrtho(-r + dx, r + dx, -r + dy, r + dy, RADIUS * 4, 0f, z01);
			cascVP[i].set(new Matrix4f(toStoredDepth).mul(proj).mul(sunView));
			Matrix4f quad = size > CASC_TEX ? new Matrix4f().translate((i & 1) == 0 ? -0.5f : 0.5f, (i >> 1) == 0 ? -0.5f : 0.5f, 0f).scale(0.5f, 0.5f, 1f) : new Matrix4f();   // a single 2048 map fills its whole target
			if (cascProj[i] == null) cascProj[i] = new ProjectionMatrixBuffer("luminos_shadow_c" + i);
			slices[i] = cascProj[i].getBuffer(new Matrix4f(quad).mul(proj).mul(sunView).mul(inv));
		}
		var list = shadowChunks != null ? shadowChunks : chunks;
		var encoder = RenderSystem.getDevice().createCommandEncoder();
		try (RenderPass pass = encoder.createRenderPass(() -> "luminos shadow cascades", target.getColorTextureView(),
			Optional.of(new Vector4f(0, 0, 0, 0)), target.getDepthTextureView(), OptionalDouble.of(0.0))) {
			RenderSystem.bindDefaultUniforms(pass);
			cutoutPass = true;
			try {
				for (int i = 0; i < n; i++) {
					pass.enableScissor((i & 1) * CASC_TEX, (i >> 1) * CASC_TEX, CASC_TEX, CASC_TEX);
					pass.setUniform("Projection", slices[i]);
					list.renderGroup(ChunkSectionLayerGroup.OPAQUE, pass, sampler, atlas, false);
				}
			} finally {
				cutoutPass = false;
				pass.disableScissor();
			}
		}
		if (!colorEnabled) return;
		try (RenderPass pass = encoder.createRenderPass(() -> "luminos shadow color cascades", colorTarget().getColorTextureView(),
			Optional.of(new Vector4f(1, 1, 1, 1)), target.getDepthTextureView(), OptionalDouble.empty())) {
			RenderSystem.bindDefaultUniforms(pass);
			glassPass = true;
			try {
				for (int i = 0; i < Math.min(n, 2); i++) {
					pass.enableScissor((i & 1) * CASC_TEX, (i >> 1) * CASC_TEX, CASC_TEX, CASC_TEX);
					pass.setUniform("Projection", slices[i]);
					list.renderGroup(ChunkSectionLayerGroup.TRANSLUCENT, pass, sampler, atlas, false);
				}
			} finally {
				glassPass = false;
				pass.disableScissor();
			}
		}
	}
}
