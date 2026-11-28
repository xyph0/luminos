# Roadmap

Luminos is in alpha. This file lists what is **not implemented yet**, grouped by theme. The order inside a group is rough priority.

```mermaid
flowchart LR
  A["0.1 alpha"] --> B["Performance"]
  A --> C["Pack format"]
  B --> D["Visual"]
  C --> E["Author tools"]
  C --> F["Compatibility"]
  D --> G["1.0"]
  E --> G
  F --> G
```

## Performance

- Write the G-buffer from the main terrain pass instead of drawing the terrain a second time (needs extra colour attachments on the main pass).
- Cache the far shadow cascades instead of rendering them every frame.
- Render ambient occlusion and reflections at lower resolution.
- Lower memory use of the PBR atlases.

## Visual

- Cloud shadows on the terrain.
- Cloud reflections in water.
- Shadows and lighting for entities, the hand and particles.
- Parallax self-shadowing and depth write for parallax.
- Light that is blocked by walls (held light and coloured block light currently pass through thin walls).
- Water depth colour and refraction.
- Weather: rain and snow effects, wet surfaces.

## Pack format

- A pack manifest with a format version and a list of required features (today features are detected from the text of `main.json`).
- World, weather, biome, dimension and player uniforms.
- Per-dimension pipelines.
- Render target formats, scales and mipmaps.
- Block, entity and item ids for shaders.
- Custom textures (noise, LUTs) in post passes.

## Author tools

- Shader compile errors reported in chat with file and line.
- Fast hot reload (today `/luminos reload` reloads all resources).
- A settings screen with sliders for pack options.
- Pack option profiles.
- A guide for porting Iris shaderpacks to Luminos, with an include file that maps common Iris uniform names.

## Compatibility

- OpenGL backend.
- Mods that replace the terrain renderer.
- Other Minecraft versions.

## Quality

- Automated tests and CI.
- A published pack API version.
