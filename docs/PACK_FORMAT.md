# Pack format

How a Luminos shaderpack is built. Every snippet comes from the bundled **Luminosity** pack, which is the reference implementation
(`src/main/resources/luminos_bundled/Luminosity`). The format is **alpha**: it has no version number yet and can still change.

## 1. Layout

A pack is a **folder** or a **`.zip`** in `<game>/shaderpacks/` (in a zip, `assets/` must be at the root).

```
Luminosity/
  assets/
    luminos/
      post_effect/main.json        required: the post-processing chain
      options.json                 optional: user options (see section 6)
      shaders/post/*.fsh           post passes
      shaders/core/gbuffer_terrain.vsh      optional override of the G-buffer vertex shader
      shaders/core/terrain_pom.fsh          optional: parallax terrain fragment shader
    minecraft/shaders/core/terrain.vsh      optional: replaces vanilla terrain shaders (wind, fog)
```

The selected pack is mounted as the top resource pack, so any file in it overrides the same path in vanilla, in the mod and in other packs.
The mod copies the bundled pack to `shaderpacks/Luminosity` and refreshes it when the mod version changes: copy the folder under another name to
modify it.

Select a pack with `/luminos use <name>`.

## 2. Capabilities

Luminos reads the text of `main.json` and switches extra render passes on when it finds these quoted names. Only what a pack mentions costs time.

| Name in `main.json` | Effect |
|---|---|
| `"luminos:shadow"` | Shadow pass (terrain seen from the sun) |
| `"luminos:shadow_color"` | Second pass: translucent terrain (glass, water) as a colour filter |
| `"Casc0"` (in the `LuminosFrame` block) | Cascaded shadow maps instead of a single map |
| `"luminos:gbuffer"` | G-buffer pass (normals and material id) |
| `"luminos:gbuffer_pbr"` | Extra attachment with labPBR data, builds the PBR atlases |
| `"luminos:gbuffer_light"` | Extra attachment with vanilla block and sky light |
| `"luminos:gbuffer_albedo"` | Extra attachment with the unlit surface colour |
| `"luminos:lightgrid"` | Coloured emitters grid |

## 3. Post chain

`main.json` is the vanilla `PostChainConfig` of Minecraft 26.3: `targets` and `passes`. A trimmed example:

```json
{
 "targets": { "swap": {}, "shadowfac": {}, "hist": { "persistent": true }, "ao": {}, "aob": {} },
 "passes": [
  { "vertex_shader": "minecraft:core/screenquad", "fragment_shader": "luminos:post/shadowfac",
    "inputs": [
      { "sampler_name": "MainDepth", "target": "minecraft:main", "use_depth_buffer": true },
      { "sampler_name": "Shadow", "target": "luminos:shadow", "use_depth_buffer": true },
      { "sampler_name": "Hist", "target": "hist" },
      { "sampler_name": "GBufferDepth", "target": "luminos:gbuffer", "use_depth_buffer": true },
      { "sampler_name": "GBuffer", "target": "luminos:gbuffer" } ],
    "uniforms": { "LuminosFrame": [ /* placeholder values, see section 4 */ ] }, "output": "shadowfac" },
  { "vertex_shader": "minecraft:core/screenquad", "fragment_shader": "minecraft:post/blit",
    "inputs": [ { "sampler_name": "In", "target": "shadowfac" } ], "output": "hist" }
 ]
}
```

In GLSL a sampler is named `<sampler_name>Sampler` (`MainDepthSampler`). A `"persistent": true` target keeps its content between frames
(Luminosity uses it as the history of the shadow factor). All GLSL needs `#version 330`,
`#extension GL_ARB_separate_shader_objects : require` and an explicit `layout(location = N)` on every `in` and `out`.

### Targets provided by Luminos

| Target | Content |
|---|---|
| `luminos:shadow` | Depth seen from the sun (the moon at night). Reversed Z: larger = closer to the light. With cascades it is a 4096 atlas: four 2048 quadrants, cascade `i` in quadrant `(i&1, i>>1)` |
| `luminos:shadow_color` | Colour a light ray gets when it passes translucent terrain between the sun and the opaque occluder; cleared to white. Same layout as the depth |
| `luminos:gbuffer` | rgb = world normal * 0.5 + 0.5, a = material id / 255 (1 opaque, 2 cutout, 3 water, 4 stained glass, 5 other translucent, 0 sky). Terrain only |
| `luminos:gbuffer_pbr` | r smoothness, g labPBR F0 / metal byte / 255, b AO, a emission |
| `luminos:gbuffer_light` | r block light, g sky light (vanilla, 0..1) |
| `luminos:gbuffer_albedo` | texture colour times vertex colour, no lighting |
| `luminos:lightgrid` | 128x128: 4x4 tiled Y slices of 32x32 cells (2 blocks each) around the camera; rgb = light colour, a = strength |

The G-buffer and the shadow map contain **terrain only**: entities, the hand, particles, sky and clouds are not in them. Luminosity detects those
pixels by comparing the main depth with the G-buffer depth:

```glsl
vec4 gbuf(vec2 uv) {
    float dm = texture(MainDepthSampler, uv).r, dg = texture(GBufferDepthSampler, uv).r;
    return dm > dg * 1.002 + 1e-6 ? vec4(0.0) : texture(GBufferSampler, uv);
}
```

## 4. The `LuminosFrame` uniform block

A pass that declares a `LuminosFrame` block (placeholder values in the JSON give it its size) gets it filled every frame. A pack may declare a
**prefix** of the layout. Members are matched by order and type, not by name:

```glsl
layout(std140) uniform LuminosFrame {
    mat4 InvProj;
    mat4 InvView;
    mat4 ShadowVP;
    vec4 SunDir;     // direction to the light (moon at night), never below the horizon
    mat4 ViewProj;   // camera-relative world -> stored-depth clip
    vec4 Extra;      // x time (s, loops at 2000*pi), y real sun elevation -1..1, z shadow radius, w shadow map size
    vec4 CamPos;     // absolute camera position
    mat4 PrevViewProj;
    vec4 PrevCamPos;
    vec4 Options;    // pack options 0-3
    mat4 Casc0; mat4 Casc1; mat4 Casc2; mat4 Casc3;   // cascade i: world -> cascade-local clip
    vec4 CascR;      // cascade radii in blocks (0 = unused)
    vec4 Held;       // light in the player's hands: rgb colour, w level 0..15
    vec4 GridOrigin; // world position of the light grid's minimum corner, w = cell size
    vec4 OptionsB;   // pack options 4-7
    vec4 OptionsC;   // pack options 8-11
    vec4 OptionsD;   // pack options 12-15
};
```

World position from depth (all positions are camera-relative, in world axes):

```glsl
vec3 worldAt(vec2 uv) {
    float d = texture(MainDepthSampler, uv).r;
    vec4 v = InvProj * vec4(uv * 2.0 - 1.0, max(d, 1e-6), 1.0);
    v /= v.w;
    return (InvView * vec4(v.xyz, 1.0)).xyz;
}
```

Depth is reversed (1 = nearest, 0 = sky) and always in [0,1] on both backends.

## 5. Shader contracts

**Terrain in the main pass.** A pack may replace `assets/minecraft/shaders/core/terrain.vsh` / `.fsh` (Luminosity adds wind and water waves in the vertex
shader). Leaves are marked: Luminos sets the vertex alpha of blocks in the `minecraft:leaves` tag to 254/255, so a shader can tell leaves from other
tinted full cubes (a grass block) with `Color.a < 0.999`.

**G-buffer vertex shader.** The mod ships `luminos:core/gbuffer_terrain`; a pack can override the vertex shader (Luminosity does, so that wind matches the
main pass). It must output, in this order: `vec3 relPos` (location 0, camera-relative), `vec4 vertexColor` (1), `vec2 texCoord0` (2) and, when the
pack uses `luminos:gbuffer_light`, `vec2 lightUv = vec2(UV2) / 240.0` (3).

**Parallax.** A pack with `assets/luminos/shaders/core/terrain_pom.fsh` and `luminos:gbuffer_pbr` replaces the vanilla fragment shader for solid and
cutout terrain. The pack's `terrain.vsh` must output `layout(location = 5) out vec3 relPos`. The mod provides `luminos:pom.glsl`:

```glsl
// luminos:pom.glsl (excerpt): ray-march the height map along the view ray and return the displaced uv.
vec2 pomUV(sampler2D heightTex, vec2 uv0, vec3 relPos) {
    // ... tangent frame from screen-space derivatives, fade with distance, no displacement near block edges ...
    vec2 stepUV = P / float(POM_STEPS);              // lateral ray displacement per layer, in uv
    float cur = 0.0, h = 1.0 - textureLod(heightTex, uv0, 0.0).a;
    vec2 curUV = uv0;
    for (int i = 0; i < POM_STEPS; i++) {
        if (cur >= h) break;
        curUV -= stepUV;
        cur += 1.0 / float(POM_STEPS);
        h = 1.0 - textureLod(heightTex, curUV, 0.0).a;
    }
    return curUV;                                    // the real file interpolates between the last two steps
}
```

Height is the alpha channel of the labPBR `_n` texture (1 = surface, 0 = deepest). Packs without a real height map (alpha is nearly flat) get no
displacement.

**Cascaded shadow lookup** (from `shadowfac.fsh`; the bias scales with the texel size of the cascade):

```glsl
float shadowCascade(int ci, vec3 world, vec3 n, float ndl, out float ins) {
    float texW = 2.0 * CascR[ci] / 2048.0;                         // world size of one texel of this cascade
    float fac = max(texW / 0.0625, 1.0);                           // never below the 64-block tuning: smaller biases brought back flicker on grass-block edges
    vec3 sp = world + n * (0.1 * fac * (1.0 - 0.6 * ndl));
    mat4 M = ci == 0 ? Casc0 : (ci == 1 ? Casc1 : (ci == 2 ? Casc2 : Casc3));
    vec4 s = M * vec4(sp, 1.0);
    s.xyz /= s.w;
    ins = max(abs(s.x), abs(s.y));
    if (ins >= 0.97) return 0.0;
    float range = 4.0 * Extra.z;                                   // depth range in blocks, the same for every cascade
    float bias = (0.2 + 0.57 * (1.0 - clamp(ndl, 0.0, 1.0))) * fac / range;
    float slope = min(sqrt(max(1.0 - ndl * ndl, 0.0)) / max(ndl, 0.2), 4.0);   // tan of the angle between surface and light
    float texelDepth = texW / range;
    vec2 asz = vec2(textureSize(ShadowSampler, 0));
    float qs = 2048.0 / max(Extra.w, 2048.0);   // quadrant size in atlas uv: 0.5 in the 4096 atlas, 1 when a single 2048 map is enough
    vec2 suv = (s.xy * 0.5 + 0.5) * qs + vec2(float(ci & 1), float(ci >> 1)) * qs;
    vec2 st = suv * asz - 0.5;
    vec2 base = floor(st);
    vec2 fr = st - base;
    float cmp[16];
    for (int j = 0; j < 4; j++) {
        for (int i = 0; i < 4; i++) {
            vec2 tap = base + vec2(float(i) - 1.0, float(j) - 1.0) + 0.5;
            float sd = texture(ShadowSampler, tap / asz).r;
            float tapBias = bias + slope * length(tap - (st + 0.5)) * texelDepth;
            cmp[j * 4 + i] = sd > s.z + tapBias ? 1.0 : 0.0;
        }
    }
    float w00 = 0.0, w10 = 0.0, w01 = 0.0, w11 = 0.0;
    for (int j = 0; j < 3; j++) {
        for (int i = 0; i < 3; i++) {
            w00 += cmp[j * 4 + i];
            w10 += cmp[j * 4 + i + 1];
            w01 += cmp[(j + 1) * 4 + i];
            w11 += cmp[(j + 1) * 4 + i + 1];
        }
    }
    float hard = mix(mix(w00, w10, fr.x), mix(w01, w11, fr.x), fr.y) / 9.0;
    if (OptionsB.z <= 0.0) return hard;
```

## 6. Options

A pack declares up to 16 numeric options in `assets/luminos/options.json`:

```json
{ "options": [
  { "name": "saturation", "default": 1.05, "min": 0.6, "max": 1.6 },
  { "name": "parallax",   "default": 0.08, "min": 0,   "max": 0.5 }
] }
```

The position in the list is the slot: slots 0-3 arrive in `LuminosFrame.Options.xyzw`, 4-7 in `OptionsB`, 8-11 in `OptionsC`, 12-15 in `OptionsD`.
Players change them with `/luminos option <name> <value>`; values are stored per pack in `config/luminos.json`. Three names are special: `parallax`
(relief depth in blocks) is used by the mod itself to build the parallax pipelines.

## 7. labPBR

Luminos builds `luminos:pbr_normal` and `luminos:pbr_specular` from `<texture>_n.png` and `<texture>_s.png` of every block sprite found in the loaded
resource packs (labPBR 1.3: `_n` has the normal in rg, AO in b and height in a; `_s` has smoothness in r, F0 or metal id in g, porosity in b and
emission in a). Missing files give neutral values. Animated sprites use their first frame.

## 8. What the format does not have yet

No manifest or format version, no weather, biome, dimension or player uniforms, no render target formats or scales, no block or entity ids (apart from
the leaf mark), no entity shadows, no shader error reporting for authors. See the [roadmap](../ROADMAP.md).
