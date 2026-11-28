# Architecture and known limitations

## How Luminos renders

Luminos extends the vanilla post-processing chain of Minecraft 26.3 (Vulkan, Mojang's `renderpearl` GPU API) with extra passes that run before the main
terrain pass of each frame:

1. **Shadow pass** (`ShadowRenderer`): draws the terrain from the sun into `luminos:shadow` (and translucent terrain into `luminos:shadow_color`). A
   separate section list is built for the sun volume (`LevelRendererMixin`), so shadow casters do not depend on what the camera sees.
2. **G-buffer pass** (`GBufferRenderer`): draws the terrain again from the camera into the `luminos:gbuffer*` targets.
3. **Light grid** (`LightField`): scans loaded sections for light emitters twice per second and uploads their colours as a small 2D texture.
4. **Main pass**: vanilla terrain, with the pack's own shaders (and parallax, `ParallaxPass`).
5. **Post chain**: the pack's `main.json`: shadow factor with temporal accumulation, ambient occlusion, then the composite pass
   (lighting, reflections, water, bloom, tone mapping) and an optional FXAA pass.

Packs are mounted as the top resource pack (`ShaderpackSource`). `BundledPack` unpacks Luminosity from the jar into `shaderpacks/`.

## Known limitations (alpha)

- **Cost.** The terrain is drawn three times per frame. Writing the G-buffer from the main pass would remove one draw, but needs extra attachments on a
  pass that vanilla owns.
- **Terrain only.** Shadows, G-buffer data, ambient occlusion and PBR cover terrain only. Entities, the hand and particles are lit by a simplified
  path.
- **Light through walls.** The held light and the coloured block light grid (2-block cells) do not respect walls.
- **Parallax.** It moves the texture lookup, not the depth: bricks do not shadow each other and silhouettes stay flat. Packs whose height channel is
  flat (for example Simplista) get no parallax.
- **Compatibility.** Vulkan only (tested on an Apple M2 under macOS), with the vanilla terrain renderer and Fabric API (the Indigo renderer is patched to
  mark leaves). The OpenGL backend and mods that replace the terrain renderer are not supported.
- **Shadow distance.** The coloured shadow map exists for the two nearest cascades only.
- **Pack detection.** Capabilities are found by searching quoted names in `main.json`.
- **Developer switches.** A few JVM properties exist for measurements (`-Dluminos.dev.*`, `-Dluminos.nopom`, `-Dluminos.cascades`, `-Dluminos.autotest*`). They are
  not needed in normal play.

## Code map

| File | Role |
|---|---|
| `LuminosClient` | Commands, startup |
| `LuminosConfig`, `PackOptions` | `config/luminos.json`, per-pack options |
| `ShaderpackSource`, `BundledPack` | Pack discovery, mounting, bundled pack |
| `ShadowRenderer` | Shadow cascades, `LuminosFrame` upload |
| `GBufferRenderer`, `PbrAtlas` | G-buffer pass, labPBR atlases |
| `LightField` | Coloured emitters and held light |
| `ParallaxPass` | Parallax pipeline copy of the terrain pass |
| `mixin/*` | Hooks into the level renderer, post chain, chunk layers, atlas upload |
