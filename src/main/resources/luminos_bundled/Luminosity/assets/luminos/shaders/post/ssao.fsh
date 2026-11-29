#version 330
#extension GL_ARB_separate_shader_objects : require

// Luminos "Luminosity": screen-space ambient occlusion.
// The sun rotates a little every frame, which re-rasterises the shadow map and makes penumbra pixels flip from frame
// to frame (shimmering shadows). Blending with the reprojected previous result removes that flicker; when the camera
// moves the history weight drops so shadows do not smear.
uniform sampler2D MainDepthSampler;
uniform sampler2D GBufferDepthSampler;  // terrain-only depth, same projection as MainDepth
uniform sampler2D GBufferSampler;       // rgb = world normal*0.5+0.5, a = material id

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


float ign(vec2 p) { return fract(52.9829189 * fract(dot(p, vec2(0.06711056, 0.00583715)))); }   // interleaved gradient noise

void main() {
    float d = texture(MainDepthSampler, texCoord).r;
    if (d <= 0.0 || OptionsB.y <= 0.0) { fragColor = vec4(1.0); return; }
    float matId = gbuf(texCoord).a * 255.0;
    if (matId > 3.5 || matId < 0.5) { fragColor = vec4(1.0); return; }   // glass, panes, entities, hand: no ambient occlusion (their depth is not the wall behind them)
    vec2 px = 1.0 / vec2(textureSize(MainDepthSampler, 0));
    vec3 world = worldAt(texCoord);
    float edge;
    vec3 n = geomNormal(texCoord, normalAt(texCoord, world, px, edge));
    float dist = length(world);
    float rad = clamp(0.4 + 0.015 * dist, 0.4, 0.9);                 // blocks
    vec2 cell = mod(floor(gl_FragCoord.xy), 4.0);
    float rot = (cell.x * 4.0 + cell.y + 0.5) / 16.0 * 6.2831853 * 1.618;   // 4x4 pixel rotation pattern: the stride-2 5x5 blur covers its whole period, so it averages out (a surface-anchored hash left speckle)
    vec3 t = normalize(abs(n.y) < 0.9 ? cross(n, vec3(0.0, 1.0, 0.0)) : cross(n, vec3(1.0, 0.0, 0.0)));
    vec3 b = cross(n, t);
    float occ = 0.0;
    const int N = 14;
    for (int i = 0; i < N; i++) {
        float fi = (float(i) + 0.5) / float(N);
        float ang = rot + float(i) * 2.399963;
        float r = sqrt(fi);
        vec3 dir = t * cos(ang) * r + b * sin(ang) * r + n * sqrt(1.0 - fi);
        vec3 sp = world + n * 0.03 + dir * rad * mix(0.3, 1.0, fi);
        vec4 clip = ViewProj * vec4(sp, 1.0);
        if (clip.w <= 0.0) continue;
        vec2 uv = clip.xy / clip.w * 0.5 + 0.5;
        if (uv.x <= 0.0 || uv.y <= 0.0 || uv.x >= 1.0 || uv.y >= 1.0) continue;
        if (texture(MainDepthSampler, uv).r <= 0.0) continue;        // sky
        float diff = length(sp) - length(worldAt(uv));               // > 0: the sample point lies behind the visible surface
        if (diff > 0.04) occ += 1.0 - smoothstep(rad * 0.6, rad * 1.6, diff);   // far-behind surfaces do not occlude
    }
    float ao = 1.0 - clamp(occ / float(N) * 1.5, 0.0, 1.0);
    fragColor = vec4(vec3(ao), 1.0);
}
