<p align="center"><img src="docs/logo.png" alt="Luminos" width="420"></p>

# Luminos

A shaderpack loader and renderer for **Minecraft 26.3 on Vulkan**, built as a Fabric mod. It ships with its own shaderpack, **Luminosity**, and lets
authors write packs that target Luminos directly.

> **Alpha.** Luminos is early software (version `0.1.0-alpha`). It is tested on Vulkan on an Apple M2 (macOS) only. The OpenGL path, Sodium and other
> rendering mods have not been tested. Expect rough edges, and the pack format may still change.

## Features

- **Luminosity shaderpack, bundled.** Nothing else to download: the mod unpacks it to `shaderpacks/Luminosity` on first start.
- **Real shadows.** Cascaded shadow maps (up to 4 cascades, 16 to 1024 blocks), soft contact-hardening penumbra, alpha-tested leaves and plants, and
  coloured light through stained glass.
- **Lighting.** Directional sky ambient, warm sun, screen-space ambient occlusion, coloured block light (soul torch is blue, redstone is red, nether
  portal is purple, and more) and a light that follows the torch in your hand.
- **Materials.** labPBR resource packs (`_n` / `_s` textures): normal-map shading, metals, smoothness-based reflections, emission and parallax
  occlusion mapping when the pack has a height map.
- **Water and sky.** Animated water, screen-space reflections, sky reflection and thin atmospheric fog.
- **Foliage.** Wind in leaves and grass.
- **Tuning in game.** Quality presets and per-pack options (`/luminos quality`, `/luminos option`), shadow distance, no restart needed.
- **Pack authoring.** Packs are plain folders or `.zip` files with post-processing JSON and GLSL. See [docs/PACK_FORMAT.md](docs/PACK_FORMAT.md).

## Installation

1. Install **Java 25** and a **Fabric** profile for Minecraft **26.3** (Fabric Loader 0.20.1 or newer), for example with the
   [Prism Launcher](https://prismlauncher.org/).
2. Download **Fabric API** for 26.3 and `luminos-0.1.0-alpha.jar` (or build it yourself, see below).
3. Put both jars into the `mods/` folder of your Minecraft instance.
4. In the game options set the graphics backend to **Vulkan** (the OpenGL backend is untested).
5. Start the game and open a world. On first start Luminos creates `shaderpacks/` and unpacks **Luminosity** into it. Luminosity is switched on
   automatically.
6. Optional: a labPBR resource pack (for example *Simplista* or *Roundista*) makes reflections, relief and parallax much better. Enable it in the
   normal resource pack screen.
7. Tune it with the commands below. `/luminos off` switches the shaders off, `/luminos use Luminosity` switches them on again.

To build from source: `./gradlew build` (Java 25). The jar is `build/libs/luminos-0.1.0-alpha.jar`.

## Commands

| Command | What it does |
|---|---|
| `/luminos use <pack>` | Selects a shaderpack from `shaderpacks/` (saved in `config/luminos.json`) |
| `/luminos off` | Turns the shaders off |
| `/luminos list` | Lists the available packs |
| `/luminos reload` | Rescans `shaderpacks/` and reloads resources |
| `/luminos shadowdistance <16-1024>` | Shadow range in blocks (default 64) |
| `/luminos quality <low\|medium\|high>` | One-step preset for cascades, AO, soft shadows, parallax and reflections |
| `/luminos option [name value]` | Lists or sets the options of the active pack, for example `saturation`, `brightness`, `ao`, `softshadows`, `ssr`, `parallax`, `heldlight`, `antialiasing` |
| `/luminos cascades <1-4>` | Number of shadow cascades (comparisons; not saved) |
| `/luminos sunstep <0-0.01>` | How often shadows follow the sun (default 0.01 rad; smaller = smoother motion, edges crawl more) |

## Performance

Luminosity renders the terrain three times (main pass, shadow map, G-buffer) and runs several full-screen passes, so it is heavy: on an Apple M2 at
3360x1828 expect roughly 12 to 20 FPS with everything on. `/luminos quality low` turns off the most expensive features. Better performance is on the
[roadmap](ROADMAP.md).

## Roadmap

```mermaid
flowchart LR
  A["0.1 alpha<br/>Luminosity pack<br/>shadows, PBR, lighting"] --> B["Performance<br/>G-buffer in main pass<br/>cascade caching<br/>half-res effects"]
  A --> C["Pack format<br/>manifest and versions<br/>world and weather uniforms"]
  B --> D["Visual<br/>cloud shadows<br/>cloud reflections<br/>entity shadows"]
  C --> E["Author tools<br/>shader errors in chat<br/>hot reload<br/>options screen"]
  C --> F["Compatibility<br/>OpenGL<br/>Sodium and other mods"]
  D --> G["1.0"]
  E --> G
  F --> G
```

The full list is in [ROADMAP.md](ROADMAP.md).

## Documentation

- [Pack format and shader contracts](docs/PACK_FORMAT.md): how to write a shaderpack, with code from Luminosity
- [Architecture and known limitations](docs/ARCHITECTURE.md)
- [Roadmap](ROADMAP.md)

## License

CC0-1.0, see [LICENSE](LICENSE). Author: [xyph0](https://github.com/xyph0).
