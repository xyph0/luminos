#version 330
#extension GL_ARB_separate_shader_objects : require

// Luminos "Luminosity" composite: sun shadows (+ coloured glass light), labPBR specular/metal reflections with screen-space
// reflections, animated water, emission, bloom, grading, tonemap, vignette.
// Reversed-Z everywhere: depth 1.0 = nearest, 0.0 = far plane/sky; in the shadow map larger = closer to the sun.
uniform sampler2D InSampler;
uniform sampler2D MainDepthSampler;
uniform sampler2D ShadowSampler;
uniform sampler2D GBufferLightSampler;  // r block light, g sky light (vanilla, 0..1)
uniform sampler2D GBufferAlbedoSampler; // unlit surface colour (texture * vertex colour)
uniform sampler2D LightGridSampler;     // coloured emitters: 4x4 tiled Y slices of 32x32 cells, rgb colour, a strength
uniform sampler2D AoSampler;            // screen-space ambient occlusion (ssao.fsh + blur)
uniform sampler2D ShadowFacSampler;     // pass 1: temporally accumulated shadow factor
uniform sampler2D ShadowColorSampler;   // translucent colours between the sun and the occluder
uniform sampler2D GBufferDepthSampler;  // terrain-only depth, same projection as MainDepth
uniform sampler2D GBufferSampler;       // rgb = world normal*0.5+0.5 (PBR-perturbed), a = material id/255
uniform sampler2D GBufferPbrSampler;    // r smoothness, g labPBR F0/metal byte/255, b AO, a emission

layout(std140) uniform LuminosFrame {
    mat4 InvProj;
    mat4 InvView;
    mat4 ShadowVP;
    vec4 SunDir;     // direction to the light (moon at night), never below the horizon
    mat4 ViewProj;   // camera-relative world -> stored-depth clip
    vec4 Extra;      // x time (s, loops at 2000*pi), y real sun elevation -1..1
    vec4 CamPos;     // absolute camera position
    mat4 PrevViewProj;  // same as ViewProj, one frame earlier (temporal reprojection)
    vec4 PrevCamPos;
    vec4 Options;    // pack options: x saturation, y antialiasing (0/1), z brightness (exposure), w held-light radius in blocks
    mat4 Casc0;      // cascade i: world -> cascade-local clip; atlas uv = (xy*0.5+0.5)*0.5 + vec2(i&1, i>>1)*0.5
    mat4 Casc1;
    mat4 Casc2;
    mat4 Casc3;
    vec4 CascR;      // cascade radii in blocks (0 = unused)
    vec4 Held;       // light in the player's hands: rgb colour, w emission level 0..15
    vec4 GridOrigin; // world position of the light grid's minimum corner, w = cell size
    vec4 OptionsB;   // pack options 4-7 (x = parallax depth, handled by the mod)
    vec4 OptionsC;   // pack options 8-11
    vec4 OptionsD;   // pack options 12-15
};

layout(location = 0) in vec2 texCoord;
layout(location = 0) out vec4 fragColor;

const vec3 SHADE = vec3(0.42, 0.47, 0.64);

// Entities, the hand and particles are drawn into the main target only, so the terrain-only G-buffer holds whatever terrain lies
// behind them. A pixel whose main depth is nearer than the G-buffer depth is not terrain: treat the G-buffer as empty there.
vec4 gbuf(vec2 uv) {
    float dm = texture(MainDepthSampler, uv).r, dg = texture(GBufferDepthSampler, uv).r;
    // Also not terrain: a pixel whose main depth is FARTHER than the terrain there. That is the first-person hand: vanilla clears the depth
    // before drawing it, so right in front of a wall its depth can lie behind the wall's (it then took the wall's light colour).
    bool handBehind = dm < dg * 0.998 && dm > 0.0 && dg > 0.0 && 0.05 / max(dm, 1e-6) < 1.5;   // shortcut: near-plane estimate, hand range only
    return (dm > dg * 1.002 + 1e-6 || handBehind) ? vec4(0.0) : texture(GBufferSampler, uv);
}

vec3 worldAtD(vec2 uv, float d) {
    vec4 v = InvProj * vec4(uv * 2.0 - 1.0, max(d, 1e-6), 1.0);
    v /= v.w;
    return (InvView * vec4(v.xyz, 1.0)).xyz;                 // camera-relative, world axes
}
vec3 worldAt(vec2 uv) { return worldAtD(uv, texture(MainDepthSampler, uv).r); }

// Surface normal from neighbouring depth samples, taking the smaller difference on each axis so silhouettes do not
// produce garbage; voxel faces are axis aligned, so snap to the nearest axis when it is clearly dominant.
vec3 normalAt(vec2 uv, vec3 p, vec2 px, out float edge) {
    vec3 pr = worldAt(uv + vec2(px.x, 0.0)), pl = worldAt(uv - vec2(px.x, 0.0));
    vec3 pu = worldAt(uv + vec2(0.0, px.y)), pd = worldAt(uv - vec2(0.0, px.y));
    float lp = length(p);
    float jump = max(max(abs(length(pr) - lp), abs(length(pl) - lp)), max(abs(length(pu) - lp), abs(length(pd) - lp)));
    edge = smoothstep(0.04 * lp + 0.08, 0.08 * lp + 0.25, jump);   // 1 on silhouettes / block creases, where derived data is unreliable
    vec3 dx = length(pr - p) < length(p - pl) ? pr - p : p - pl;
    vec3 dy = length(pu - p) < length(p - pd) ? pu - p : p - pd;
    vec3 n = normalize(cross(dx, dy));
    if (dot(n, -p) < 0.0) n = -n;                            // face the camera (camera is the origin)
    vec3 a = abs(n);
    float m = max(a.x, max(a.y, a.z));
    // Always snap: on creases and silhouettes the derived normal is a blend of two faces, which darkened a thin line
    // along block edges through the facing term.
    n = a.x == m ? vec3(sign(n.x), 0.0, 0.0) : (a.y == m ? vec3(0.0, sign(n.y), 0.0) : vec3(0.0, 0.0, sign(n.z)));
    return n;
}

float luma(vec3 c) { return dot(c, vec3(0.299, 0.587, 0.114)); }

// ---------------------------------------------------------------- sky and sun
vec3 sunColor() {
    float h = Extra.y;
    vec3 c = mix(vec3(1.0, 0.5, 0.25), vec3(1.0, 0.96, 0.88), smoothstep(0.05, 0.4, h));
    return c * smoothstep(-0.05, 0.12, h) * 3.0 + vec3(0.12, 0.15, 0.3) * (1.0 - smoothstep(-0.1, 0.05, h)) * 0.4;
}

// Sky colour including the vanilla clouds: the sky pixel the reflected direction points at, if it is on screen (the analytic sky has no clouds).
vec3 skyColor(vec3 dir);
vec3 skyScreen(vec3 dir) {
    vec3 an = skyColor(dir);
    vec4 clip = ViewProj * vec4(dir * 2000.0, 1.0);
    if (clip.w <= 0.0) return an;
    vec2 uv = clip.xy / clip.w * 0.5 + 0.5;
    vec2 e = min(uv, 1.0 - uv);
    float on = smoothstep(0.0, 0.1, min(e.x, e.y));
    if (on <= 0.0 || texture(MainDepthSampler, uv).r > 0.0) return an;   // off screen or something solid in front of the sky
    return mix(an, texture(InSampler, uv).rgb, on);
}

vec3 skyColor(vec3 dir) {
    float day = smoothstep(-0.12, 0.2, Extra.y);
    vec3 zenith = mix(vec3(0.01, 0.015, 0.05), vec3(0.26, 0.45, 0.9), day);
    vec3 horizon = mix(vec3(0.02, 0.03, 0.07), vec3(0.66, 0.79, 0.95), day);
    vec3 sky = mix(zenith, horizon, pow(1.0 - clamp(dir.y, 0.0, 1.0), 3.0));
    if (dir.y < 0.0) sky = mix(sky, horizon * 0.6, clamp(-dir.y * 3.0, 0.0, 1.0));
    float s = max(dot(dir, SunDir.xyz), 0.0);
    sky += vec3(1.0, 0.9, 0.7) * (pow(s, 256.0) * 6.0 + pow(s, 8.0) * 0.12) * day;
    return sky;
}

// ---------------------------------------------------------------- PBR specular
vec3 specGGX(vec3 N, vec3 V, vec3 L, float rough, vec3 F0) {
    vec3 H = normalize(V + L);
    float NdL = max(dot(N, L), 0.0), NdV = max(dot(N, V), 1e-3), NdH = max(dot(N, H), 0.0), VdH = max(dot(V, H), 0.0);
    float alpha = max(rough * rough, 0.004);
    float a2 = alpha * alpha;
    float dd = NdH * NdH * (a2 - 1.0) + 1.0;
    float D = a2 / (3.14159265 * dd * dd);
    float k = (alpha + 1.0) * (alpha + 1.0) / 8.0;
    float G = (NdL / (NdL * (1.0 - k) + k)) * (NdV / (NdV * (1.0 - k) + k));
    vec3 F = F0 + (1.0 - F0) * pow(1.0 - VdH, 5.0);
    return D * G * F / (4.0 * NdL * NdV + 1e-4) * NdL;
}

// ---------------------------------------------------------------- screen-space reflections
// Marches the reflected ray in world space with growing steps; a hit is a ray point just behind the depth buffer surface.
// Returns the reflected colour, w = confidence (0 = no hit: caller falls back to the sky).
vec4 ssr(vec3 P, vec3 R) {
    float stepLen = 0.3;
    vec3 p = P;
    for (int i = 0; i < 30; i++) {
        p += R * stepLen;
        stepLen *= 1.16;
        vec4 clip = ViewProj * vec4(p, 1.0);
        if (clip.w <= 0.0) break;
        vec2 uv = clip.xy / clip.w * 0.5 + 0.5;
        if (uv.x <= 0.0 || uv.y <= 0.0 || uv.x >= 1.0 || uv.y >= 1.0) break;
        float dd = texture(MainDepthSampler, uv).r;
        if (dd <= 0.0 || i < 3) continue;                            // sky pixel: keep marching; the first steps only graze the start surface (false self-hits)
        float dp = length(p), ds = length(worldAtD(uv, dd));
        if (dp > ds && dp - ds < 0.5 + dp * 0.06) {
            vec2 e = min(uv, 1.0 - uv);
            float fade = smoothstep(0.0, 0.12, min(e.x, e.y)) * (1.0 - float(i) / 30.0 * 0.5);
            return vec4(texture(InSampler, uv).rgb, fade);
        }
    }
    return vec4(0.0);
}

// ---------------------------------------------------------------- animated water
float waveH(vec2 p, float t) {
    // Long, slow swells; short ripples are kept faint so the surface never sparkles.
    float h = sin(dot(p, vec2(0.7, 0.4)) * 0.7 + t * 1.0) * 0.5;
    h += sin(dot(p, vec2(-0.3, 0.9)) * 1.1 + t * 2.0) * 0.3;
    h += sin(dot(p, vec2(0.9, -0.2)) * 1.9 + t * 3.0) * 0.1;
    h += sin(dot(p, vec2(-0.6, -0.7)) * 3.1 + t * 4.0) * 0.04;
    return h;
}

vec3 waterNormal(vec2 p, float t) {
    float e = 0.05;
    float h = waveH(p, t);
    float hx = waveH(p + vec2(e, 0.0), t), hz = waveH(p + vec2(0.0, e), t);
    return normalize(vec3(-(hx - h) / e * 0.07, 1.0, -(hz - h) / e * 0.07));
}

// Exact geometric normal: the G-buffer holds it per pixel, snapped to the nearest axis (voxel faces; normal maps only tilt it
// slightly). Depth-derived normals are wrong on the one-pixel band along block creases and silhouettes (they blend two faces),
// which made shadows flip there. Falls back to the depth-derived normal where the G-buffer has no data.
vec3 geomNormal(vec2 uv, vec3 depthN) {
    vec4 g = gbuf(uv);
    if (g.a < 0.002) return depthN;
    vec3 n = g.rgb * 2.0 - 1.0;
    vec3 a = abs(n);
    float m = max(a.x, max(a.y, a.z));
    if (m < 0.92) return normalize(n);   // diagonal planes (grass, ferns): snapping would flip x/z as the plant bends
    return a.x == m ? vec3(sign(n.x), 0.0, 0.0) : (a.y == m ? vec3(0.0, sign(n.y), 0.0) : vec3(0.0, 0.0, sign(n.z)));
}

// ---------------------------------------------------------------- block light: colours and the light in the player's hand
const vec3 WARM = vec3(1.0, 0.82, 0.62);                      // vanilla's block light colour: leaves the colour unchanged
float lmCurve(float x) { return x / (4.0 - 3.0 * x); }        // vanilla's light level -> brightness curve

// Coloured emitter grid, bilinear in x/z within the nearest Y slice. Returns rgb colour, a = strength; a = 0 outside the grid.
vec4 gridLight(vec3 world) {
    vec3 g = (world + CamPos.xyz - GridOrigin.xyz) / GridOrigin.w - 0.5;
    if (g.x < 0.0 || g.z < 0.0 || g.y < -0.5 || g.x > 30.99 || g.z > 30.99 || g.y > 15.5) return vec4(0.0);
    int iy = clamp(int(g.y + 0.5), 0, 15);
    vec2 base = vec2(float((iy % 4) * 32), float((iy / 4) * 32));
    vec2 f = fract(g.xz); vec2 c0 = floor(g.xz);
    vec2 tex = 1.0 / vec2(textureSize(LightGridSampler, 0));
    vec4 a = texture(LightGridSampler, (base + c0 + 0.5) * tex);
    vec4 b = texture(LightGridSampler, (base + c0 + vec2(1.0, 0.0) + 0.5) * tex);
    vec4 c = texture(LightGridSampler, (base + c0 + vec2(0.0, 1.0) + 0.5) * tex);
    vec4 d = texture(LightGridSampler, (base + c0 + vec2(1.0, 1.0) + 0.5) * tex);
    float wa = (1.0 - f.x) * (1.0 - f.y) * a.a, wb = f.x * (1.0 - f.y) * b.a, wc = (1.0 - f.x) * f.y * c.a, wd = f.x * f.y * d.a;
    float w = wa + wb + wc + wd;
    if (w <= 1e-4) return vec4(0.0);
    return vec4((a.rgb * wa + b.rgb * wb + c.rgb * wc + d.rgb * wd) / w, mix(mix(a.a, b.a, f.x), mix(c.a, d.a, f.x), f.y));
}

// Re-lights vanilla-lit terrain: block-light colour from nearby emitters (soul torch = blue, redstone = red, portal = purple...) and the
// light held in the hand (no occlusion: it passes through thin walls). The vanilla light level of the pixel (G-buffer) gives the ratio,
// so it works in dark caves where the lit colour is nearly black and cannot be divided by.
vec3 relight(vec3 c, vec3 src, vec3 world, vec3 n, vec2 lm) {
    float day = smoothstep(-0.1, 0.25, Extra.y);
    float fb = lmCurve(lm.x), fs = lmCurve(lm.y) * mix(0.06, 1.0, day);   // vanilla's night sky light is far dimmer than daylight
    float lOld = max(max(fb, fs), 0.03);
    vec4 grid = gridLight(world);
    vec3 col = grid.a > 0.0 ? grid.rgb : WARM;
    float share = clamp(fb / (fb + fs + 1e-3) * 1.4, 0.0, 1.0);
    vec3 outF = mix(vec3(1.0), pow(col / WARM, vec3(1.45)), share);   // exponent > 1: more saturated emitter colours
    float R = Options.w;
    if (Held.w > 0.5 && R > 0.5) {
        // The held light is a virtual block light at the player: the pixel gets the brightness vanilla would give a block light of that level
        // at that distance, so a torch in the hand and a placed torch light the ground the same way.
        vec3 toL = vec3(0.0, -0.4, 0.0) - world;
        float d = length(toL);
        float face = 0.45 + 0.55 * clamp(dot(n, toL / max(d, 1e-3)), 0.0, 1.0);
        float fh = lmCurve(pow(clamp(1.0 - d / R, 0.0, 1.0), 2.2) * (Held.w / 15.0) * face);
        // Absolute: the real unlit surface colour (G-buffer) lit by the virtual torch, independent of how bright the place already is;
        // max() keeps whatever light the spot already has.
        vec3 albedo = texture(GBufferAlbedoSampler, texCoord).rgb;
        vec3 handC = albedo * pow(Held.rgb, vec3(1.2)) * fh * 4.0;   // calibrated against a placed torch (ground brightness profile)
        return max(c * outF, handC);
    }
    return c * outF;
}

// ---------------------------------------------------------------- shadows
// Stained-glass colour of the light at this point, from the two nearest cascades (the colour atlas shares the depth atlas' layout).
// Only when the pixel is the opaque surface of that texel (within ~0.75 block): next to silhouettes the lookup lands on a neighbour whose
// floor lies far behind, and that texel's tint is not ours. Bilinear by hand: the target is sampled nearest.
vec4 cascadeTint(vec3 world, vec3 n, float ndl) {   // rgb colour, a = how much light the translucent layer lets through (0 = opaque blocker such as redstone dust)
    for (int i = 0; i < 2; i++) {
        float r = CascR[i];
        if (r <= 0.0) break;
        float fac = max(2.0 * r / 2048.0 / 0.0625, 1.0);
        vec3 sp = world + n * (0.1 * fac * (1.0 - 0.6 * ndl));
        vec4 s = (i == 0 ? Casc0 : Casc1) * vec4(sp, 1.0);
        s.xyz /= s.w;
        float ins = max(abs(s.x), abs(s.y));
        if (ins >= 0.92) continue;
        float qs = 2048.0 / max(Extra.w, 2048.0);   // quadrant size in atlas uv: 0.5 in the 4096 atlas, 1 when a single 2048 map is enough
    vec2 suv = (s.xy * 0.5 + 0.5) * qs + vec2(float(i & 1), float(i >> 1)) * qs;
        float tol = 0.3 / (4.0 * Extra.z);                    // 0.3 block: a 1-block roof above the pixel must fail the same-surface test
        // Bilinear over one texel cell (a 2-texel kernel made the glass shadow a blurry smear), every tap gated by its own depth: a tap counts only where its texel's opaque surface is this pixel's surface (within ~0.75
        // block), softly, so the result does not flip per pixel at the edge of a texel.
        vec2 csz = vec2(textureSize(ShadowColorSampler, 0));
        vec2 cst = suv * csz - 0.5, cfr = fract(cst);
        vec2 cb = (floor(cst) + 0.5) / csz, cp = 1.0 / csz;
        vec4 sumT = vec4(0.0); float sumW = 0.0;
        for (int j = 0; j < 2; j++) {
            for (int k = 0; k < 2; k++) {
                vec2 uv = cb + vec2(float(k), float(j)) * cp;
                float g = 1.0 - smoothstep(tol, 2.0 * tol, abs(texture(ShadowSampler, uv).r - s.z));   // both sides: under a roof the map holds the roof, so the roof's colour (redstone dust on it) must not reach the room
                float w = (k == 0 ? 1.0 - cfr.x : cfr.x) * (j == 0 ? 1.0 - cfr.y : cfr.y) * g;
                sumT += w * texture(ShadowColorSampler, uv); sumW += w;
            }
        }
        if (sumW < 0.02) return vec4(1.0);
        vec4 t = mix(vec4(1.0), sumT / sumW, clamp(sumW, 0.0, 1.0));
        return i == 1 ? mix(t, vec4(1.0), smoothstep(0.75, 0.92, ins)) : t;   // the second cascade is the last with colour: fade out at its edge
    }
    return vec4(1.0);
}

// Returns the colour multiplier for sunlight: 1 lit, SHADE shadowed, stained-glass tints in between.
vec3 sunlightFactor(vec3 world, vec3 n, bool translucentSurface, float skyAmt, out float shadowTerm) {
    float ndl = dot(n, SunDir.xyz);
    float facing = smoothstep(0.0, 0.2, ndl);                // 0 when the surface turns away from the sun

    // Shadow factor: accumulated by shadowfac.fsh (cascaded lookup there; 0 outside every cascade).
    float shadow = texture(ShadowFacSampler, texCoord).r;   // accumulated by shadowfac.fsh
    // Water, glass and ice surfaces already carry their own colour (blended into the frame) and the map holds those very
    // surfaces: tinting them again darkened the water twice and drew ghost outlines wherever the map had stone instead.
    vec4 tintA = translucentSurface ? vec4(1.0) : cascadeTint(world, n, ndl);
    vec3 tint = tintA.rgb;
    shadow = max(shadow, 1.0 - tintA.a);                     // redstone dust and other opaque texels of the translucent layer cast a real shadow
    if (translucentSurface) shadow *= 0.35;                    // a hard cliff shadow on the water surface would darken the floor seen through it a second time
    shadow = max(shadow, (1.0 - facing) * 0.65);               // faces turned away from the sun are simply in shade
    shadowTerm = shadow;
    return mix(tint, SHADE, shadow * skyAmt);   // sun shadow only darkens what the sun would light: torch-lit interiors keep their light
}

vec3 aces(vec3 x) {
    return clamp((x * (2.51 * x + 0.03)) / (x * (2.43 * x + 0.59) + 0.14), 0.0, 1.0);
}

// True for an opaque pixel whose waterline lies just below it. The shadow-colour map's water tint is only exact to about one sun-space texel
// (0.25-0.5 block on a wall); below the waterline the pixel is the water surface and skips the tint, so the error shows only as a dark band on
// the stone just above the water. Probe the G-buffer a few steps straight down: a water pixel there means "waterline within that distance".
bool waterlineBelow(vec3 world) {
    for (int i = 0; i < 5; i++) {
        vec4 c = ViewProj * vec4(world - vec3(0.0, 0.1 + 0.14 * float(i * i), 0.0), 1.0);   // 0.1, 0.24, 0.66, ... blocks
        if (c.w <= 0.0) continue;
        vec2 uv = c.xy / c.w * 0.5 + 0.5;
        if (all(greaterThan(uv, vec2(0.0))) && all(lessThan(uv, vec2(1.0))) && int(gbuf(uv).a * 255.0 + 0.5) == 3) return true;
    }
    return false;
}

void main() {
    vec2 px = 1.0 / vec2(textureSize(MainDepthSampler, 0));
    vec3 src = texture(InSampler, texCoord).rgb;
    vec3 c = src;
    float d = texture(MainDepthSampler, texCoord).r;

    if (d > 0.0) {                                             // not sky
        vec3 world = worldAt(texCoord);
        float edge;
        vec3 ng = geomNormal(texCoord, normalAt(texCoord, world, px, edge));   // exact geometric normal (G-buffer, axis snapped)
        vec4 g = gbuf(texCoord);
        int mat = int(g.a * 255.0 + 0.5);
        vec3 N = mat > 0 ? normalize(g.rgb * 2.0 - 1.0) : ng;  // PBR-perturbed normal when the G-buffer has this pixel
        if (dot(N, ng) < 0.6 || edge > 0.3) N = ng;           // normal maps only where the surface is clean: edge pixels get noisy tangent frames
        vec4 pbr = g.a > 0.002 ? texture(GBufferPbrSampler, texCoord) : vec4(0.0, 0.0, 1.0, 0.0);

        bool hand = mat == 0 && length(world) < 1.6;          // first-person hand / held item: already lit by vanilla, not in the G-buffer or shadow map
        float shadowTerm;
        vec2 lm = mat > 0 ? texture(GBufferLightSampler, texCoord).rg : vec2(0.0, 1.0);
        vec3 lightF = sunlightFactor(world, ng, mat == 3 || mat == 4 || mat == 5, smoothstep(0.1, 0.7, lm.y) * (1.0 - clamp(lmCurve(lm.x) / (lmCurve(lm.x) + lmCurve(lm.y) * mix(0.25, 1.0, smoothstep(-0.12, 0.2, Extra.y)) + 1e-3), 0.0, 1.0)), shadowTerm);
        if (mat != 3 && mat != 4 && mat != 5 && waterlineBelow(world)) lightF = mix(vec3(1.0), SHADE, shadowTerm);   // no tint bleed up the shore
        if (!hand) c *= lightF;
        if (mat > 0) c = relight(c, src, world, ng, lm);
        if (mat == 1 || mat == 2) {
            float dayA = smoothstep(-0.05, 0.3, Extra.y);
            float skyAmt = smoothstep(0.1, 0.7, lm.y);
            // Sky ambient by direction: upward faces get blue sky light, downward faces warm ground bounce; the sun side stays neutral.
            vec3 amb = mix(vec3(0.84, 0.82, 0.80), vec3(0.88, 0.97, 1.12), N.y * 0.5 + 0.5);
            c *= mix(vec3(1.0), amb, skyAmt * dayA * (0.55 + 0.45 * shadowTerm));
            // Warm sunlight (the cool shadow colour is SHADE): more colour contrast between lit and shaded sides.
            c *= mix(vec3(1.0), vec3(1.07, 1.02, 0.90), (1.0 - shadowTerm) * dayA * skyAmt);
            // Ambient occlusion in creases and corners; the sun-lit part is dampened (AO describes ambient light).
            float ao = texture(AoSampler, texCoord).r;
            c *= mix(1.0, ao, clamp(OptionsB.y, 0.0, 1.5) * (0.55 + 0.45 * shadowTerm) * (0.4 + 0.6 * skyAmt + 0.0));
        }
        {   // night: moonlight in vanilla is far too bright once the pack's exposure is applied; dim only the sky-lit share so torches and lava still pop
            float dayK = smoothstep(-0.12, 0.2, Extra.y);
            float skyShare = smoothstep(0.1, 0.7, lm.y) * (1.0 - 0.7 * lmCurve(lm.x));
            if (mat > 0) c *= mix(1.0, mix(0.85, 1.0, dayK), skyShare);
        }
        float lit = 1.0 - shadowTerm;
        // Normal-map depth: the lighting above used the flat geometric normal. Add the difference the map's normal makes to the sun (only where
        // the sun lights the pixel) and to the sky light, so grooves and bumps of stone and bricks read as relief.
        if (mat == 1 || mat == 2) {
            float dayN = smoothstep(-0.05, 0.3, Extra.y);
            float sunDiff = max(dot(N, SunDir.xyz), 0.0) - max(dot(ng, SunDir.xyz), 0.0);
            float skyDiff = dot(N, vec3(0.0, 1.0, 0.0)) - dot(ng, vec3(0.0, 1.0, 0.0));
            float rel = 0.9 * sunDiff * lit * dayN + 0.45 * skyDiff;
            c *= clamp(1.0 + rel, 0.55, 1.5);
        }

        vec3 V = -normalize(world);
        vec3 L = SunDir.xyz;
        float NdV = max(dot(N, V), 0.0);
        float day = smoothstep(-0.1, 0.1, Extra.y);
        float skyVis = smoothstep(0.06, 0.35, luma(src));      // caves and indoor corners should not mirror the sky

        // One ssr() call site for all materials: three inlined copies of the 30-step loop made the whole shader several times
        // slower on Apple GPUs (measured) even for pixels that never reach it.
        vec3 nw = N;
        if (mat == 3 && ng.y > 0.5) nw = normalize(mix(vec3(0.0, 1.0, 0.0), waterNormal(world.xz + CamPos.xz, Extra.x), 0.85));
        bool pbrSurf = (pbr.r > 0.02 || pbr.g > 0.01) && edge < 0.3;
        bool wantSsr = OptionsB.w > 0.5 && (mat == 3 || mat == 4 || mat == 5 || (pbrSurf && pbr.r > 0.3 && mat == 1));
        vec4 hit = vec4(0.0);
        if (wantSsr) hit = ssr(world, reflect(-V, mat == 3 ? nw : N));

        if (mat == 3) {
            // ---- water: animated normals, fresnel reflection (SSR, sky fallback), sun glints
            vec3 R = reflect(-V, nw);
            float F = 0.02 + 0.98 * pow(1.0 - max(dot(nw, V), 0.0), 5.0);
            vec3 refl = mix(skyScreen(R) * skyVis, hit.rgb, hit.a);
            c = mix(c, refl, clamp(max(F * 0.85, 0.05), 0.0, 0.5) * (1.0 - edge));
            c += sunColor() * specGGX(nw, V, L, 0.16, vec3(0.02)) * lit * day * 0.35 * (1.0 - edge);
            c = mix(vec3(luma(c)), c, 1.3) * vec3(0.84, 0.95, 1.06);                  // deeper, more saturated blue body
        } else if (mat == 4 || mat == 5) {
            // ---- glass / ice: crisp sky reflection at grazing angles and a sun glint
            vec3 R = reflect(-V, N);
            float F = 0.04 + 0.96 * pow(1.0 - NdV, 5.0);
            c = mix(c, mix(skyScreen(R) * skyVis, hit.rgb, hit.a), F * 0.7);
            c += sunColor() * specGGX(N, V, L, 0.08, vec3(0.04)) * lit * day;
        } else if (pbrSurf) {
            // ---- labPBR surface
            float smth = pbr.r;
            float rough = (1.0 - smth) * (1.0 - smth);
            float f0b = pbr.g * 255.0;
            bool metal = f0b >= 229.5;
            vec3 base = clamp(src * 1.8, 0.0, 1.0);                           // albedo estimate from the lit colour
            vec3 F0 = metal ? max(base, vec3(0.04)) : vec3(clamp(f0b / 255.0, 0.02, 0.9));
            // Non-metals: labPBR gives F0 = 4% (invisible head-on), so the sheen is exaggerated (x4 up to 0.25) and grazing angles get a strong
            // Fresnel; smoothness is used linearly (stone 0.17, chiseled bricks 0.29, mossy cobble 0.36, obsidian 0.69 in common packs).
            vec3 F0e = metal ? F0 : min(F0 * 4.0, vec3(0.25));
            vec3 Fr = F0e + (1.0 - F0e) * pow(1.0 - NdV, 4.0);

            vec3 R = reflect(-V, N);
            float reflAmount = metal ? smth * smth : pow(smth, 1.3);
            if (reflAmount > 0.01) {
                // Screen-space reflections only on really smooth opaque surfaces (metals, polished stone): on rough ones the
                // hit/miss pattern of the ray march crawls over the surface as leaves move and reads as flicker.
                vec3 refl = mix(skyScreen(R) * skyVis, hit.rgb, hit.a);
                c = metal ? c * 0.3 + refl * Fr * reflAmount * 1.2 : c + refl * Fr * reflAmount * 0.85;
            } else if (metal) {
                c *= 0.55;                                                    // metals have little diffuse even when rough
            }
            c += sunColor() * specGGX(N, V, L, rough, F0) * lit * day * (metal ? 1.0 : 0.6);
        }

        // ---- emission (labPBR alpha channel): lit-colour boost that also feeds the bloom below
        c += src * pbr.a * 2.5;
    }

    // ---- bloom: bright-pass sampled on two rings
    vec3 bloom = vec3(0.0);
    for (int i = 0; i < 12; i++) {
        float a = float(i) * 0.5235988;
        vec2 dir = vec2(cos(a), sin(a));
        bloom += max(texture(InSampler, texCoord + dir * px * 5.0).rgb - 0.82, 0.0);
        bloom += max(texture(InSampler, texCoord + dir * px * 12.0).rgb - 0.82, 0.0);
    }
    c += bloom / 24.0 * 1.1;

    float l = luma(c);
    c = mix(vec3(l), c, Options.x > 0.0 ? Options.x : 1.05);  // saturation (pack option)
    c *= vec3(1.03, 1.0, 0.96);      // warm tint
    c = aces(c * (Options.z > 0.0 ? Options.z : 0.95));   // exposure (pack option 'brightness'): the ACES fit lifts midtones by ~45% at 1.0, so ~0.95 keeps vanilla's overall brightness

    float v = smoothstep(0.95, 0.35, length(texCoord - 0.5) * 1.2);
    c *= mix(0.78, 1.0, v);
    fragColor = vec4(c, 1.0);
}
