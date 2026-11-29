#version 330
#extension GL_ARB_separate_shader_objects : require

// Luminos "Luminosity" pass 1: sun shadow factor per pixel (0 lit .. 1 shadowed), temporally accumulated.
// The sun rotates a little every frame, which re-rasterises the shadow map and makes penumbra pixels flip from frame
// to frame (shimmering shadows). Blending with the reprojected previous result removes that flicker; when the camera
// moves the history weight drops so shadows do not smear.
uniform sampler2D MainDepthSampler;
uniform sampler2D ShadowSampler;
uniform sampler2D GBufferDepthSampler;  // terrain-only depth, same projection as MainDepth
uniform sampler2D GBufferSampler;       // rgb = world normal*0.5+0.5, a = material id
uniform sampler2D HistSampler;          // persistent: this pass's own output from the previous frame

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


// Entities, the hand and particles are drawn into the main target only, so the terrain-only G-buffer holds whatever terrain lies
// behind them. A pixel whose main depth is nearer than the G-buffer depth is not terrain: treat the G-buffer as empty there.
vec4 gbuf(vec2 uv) {
    float dm = texture(MainDepthSampler, uv).r, dg = texture(GBufferDepthSampler, uv).r;
    // Also not terrain: a pixel whose main depth is FARTHER than the terrain there. That is the first-person hand: vanilla clears the depth
    // before drawing it, so right in front of a wall its depth can lie behind the wall's (it then took the wall's light colour).
    bool handBehind = dm < dg * 0.998 && dm > 0.0 && dg > 0.0 && 0.05 / max(dm, 1e-6) < 1.5;   // shortcut: near-plane estimate, hand range only
    return (dm > dg * 1.002 + 1e-6 || handBehind) ? vec4(0.0) : texture(GBufferSampler, uv);
}

vec3 worldAt(vec2 uv) {
    float d = texture(MainDepthSampler, uv).r;
    vec4 v = InvProj * vec4(uv * 2.0 - 1.0, max(d, 1e-6), 1.0);
    v /= v.w;
    return (InvView * vec4(v.xyz, 1.0)).xyz;                 // camera-relative, world axes
}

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

// One cascade lookup: Bilinear-weighted 3x3 PCF over a 4x4 tap grid with receiver-plane bias. Bias and normal offset scale with the
// cascade's texel size (the 0.2-0.77 block bias and 0.1 block offset were tuned for a 0.0625 block texel). ins = largest |local clip xy|.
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

    // Soft shadows (PCSS-like): blocker search -> penumbra width grows with the distance between caster and receiver (contact-hardening: edges
    // that touch their caster, like grass-block edges, keep the crisp base filter and so do not crawl). The tap pattern is rotated per
    // fixed pattern (16 taps = 16 levels in the penumbra, no noise, nothing shimmers while the camera moves).
    float searchBlocks = 0.55, searchTex = clamp(searchBlocks / texW, 2.0, 10.0);
    vec2 centre = suv * asz;
    float absum = 0.0, nb = 0.0;
    for (int i = 0; i < 8; i++) {
        float a = 2.399963 * float(i), r = sqrt((float(i) + 0.5) / 8.0) * searchTex;
        float sd = texture(ShadowSampler, (centre + vec2(cos(a), sin(a)) * r) / asz).r;
        if (sd > s.z + bias * 2.0) { absum += (sd - s.z) * range; nb += 1.0; }
    }
    if (nb < 0.5) return hard;
    float diffBlocks = absum / nb;
    float penumbra = clamp(diffBlocks * 0.10, 0.0, 0.5);              // blocks
    float wTex = penumbra / texW;
    if (wTex < 1.6) return hard;
    float rot = 0.0;   // a fixed pattern: a rotation that changes per world cell broke the shadow into visible blocks when moving
    float lit = 0.0;
    const int NT = 16;
    for (int i = 0; i < NT; i++) {
        float a = rot + 2.399963 * float(i), r = sqrt((float(i) + 0.5) / float(NT)) * wTex;
        vec2 off = vec2(cos(a), sin(a)) * r;
        float sd = texture(ShadowSampler, (centre + off) / asz).r;
        lit += sd > s.z + bias + slope * length(off) * texelDepth ? 1.0 : 0.0;
    }
    return mix(hard, lit / float(NT), smoothstep(1.6, 3.0, wTex) * OptionsB.z);
}

void main() {
    float d = texture(MainDepthSampler, texCoord).r;
    if (d <= 0.0) { fragColor = vec4(0.0); return; }

    vec2 px = 1.0 / vec2(textureSize(MainDepthSampler, 0));
    vec3 world = worldAt(texCoord);
    float edge;
    vec3 n = geomNormal(texCoord, normalAt(texCoord, world, px, edge));
    float ndl = dot(n, SunDir.xyz);

    float shadow = 0.0;
    for (int i = 0; i < 4; i++) {
        if (CascR[i] <= 0.0) break;
        float ins;
        float v = shadowCascade(i, world, n, ndl, ins);
        if (i == 3 || CascR[min(i + 1, 3)] <= 0.0) { shadow = v * (1.0 - smoothstep(0.8, 1.0, ins)); break; }   // outermost: fade out at its edge
        if (ins < 0.92) {
            shadow = v;
            if (ins > 0.75) {                                          // blend into the next, coarser cascade near the border
                float ins1;
                shadow = mix(v, shadowCascade(i + 1, world, n, ndl, ins1), smoothstep(0.75, 0.92, ins));
            }
            break;
        }
    }

    // Temporal accumulation: find this surface point in the previous frame (exact reprojection, the world is static) and blend with what it
    // was there. The history is read with a hand-made bilinear filter, each tap weighted by whether its stored distance matches this point,
    // so it stays valid while the camera walks (view bobbing moves every pixel by a few pixels per frame, and with the history rejected on
    // motion the shadow edges were re-sampled raw every frame and crawled); moved shadows and disoccluded pixels fail the distance test.
    float dist = length(world);
    vec3 prevRel = world + CamPos.xyz - PrevCamPos.xyz;
    vec4 pc = PrevViewProj * vec4(prevRel, 1.0);
    float result = shadow;
    if (pc.w > 0.0 && edge < 0.6) {
        vec2 puv = pc.xy / pc.w * 0.5 + 0.5;
        vec2 hsz = vec2(textureSize(HistSampler, 0));
        vec2 hp = puv * hsz - 0.5, hf = fract(hp);
        vec2 hb = (floor(hp) + 0.5) / hsz;
        float prevLen = length(prevRel);
        float sumW = 0.0, sumV = 0.0;
        for (int j = 0; j < 2; j++) {
            for (int i = 0; i < 2; i++) {
                vec2 tuv = hb + vec2(float(i), float(j)) / hsz;
                if (any(lessThan(tuv, vec2(0.0))) || any(greaterThan(tuv, vec2(1.0)))) continue;
                vec4 h = texture(HistSampler, tuv);
                float histDist = (h.g * 255.0 * 256.0 + h.b * 255.0) / 65535.0 * 256.0;   // 16-bit distance, 4 mm steps
                float same = 1.0 - smoothstep(0.4, 1.0, abs(histDist - prevLen) / (0.25 + 0.03 * dist));
                float w = (i == 0 ? 1.0 - hf.x : hf.x) * (j == 0 ? 1.0 - hf.y : hf.y) * same;
                sumW += w; sumV += w * h.r;
            }
        }
        if (sumW > 0.3) {
            float motion = length((puv - texCoord) / px);                                // screen-space motion in pixels
            float wNew = mix(0.12, 0.3, smoothstep(0.15, 3.0, motion));                  // still: strong smoothing; walking: ~3 frames of averaging
            float histVal = sumV / sumW;
            result = mix(shadow, mix(histVal, shadow, wNew), clamp(sumW, 0.0, 1.0));
        }
    }
    float packed = clamp(dist / 256.0, 0.0, 1.0) * 65535.0;
    fragColor = vec4(result, floor(packed / 256.0) / 255.0, mod(packed, 256.0) / 255.0, 1.0);
}
