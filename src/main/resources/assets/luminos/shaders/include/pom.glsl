#ifndef LUMINOS_POM_GLSL
#define LUMINOS_POM_GLSL

// Parallax occlusion mapping through the labPBR height map (alpha of the _n atlas: 1 = surface, 0 = deepest). Shared by the pack's
// terrain_pom.fsh (colour) and the G-buffer pass (normals, PBR, albedo) so both see the same displaced texel. POM_DEPTH (blocks) is a pipeline define.
// Needs globals.glsl (CameraBlockPos, CameraOffset). Call it in uniform control flow: it uses screen-space derivatives.

#ifdef POM_DEPTH
const int POM_STEPS = 20;
const float POM_FADE_NEAR = 14.0;   // no displacement beyond POM_FADE_FAR blocks
const float POM_FADE_FAR = 30.0;

// Distance to the nearest block edge along the face's two axes, so displaced lookups never cross into a neighbouring sprite.
float pomEdgeWeight(vec3 absP, vec3 Tn, vec3 Bn) {
    vec3 aT = abs(Tn), aB = abs(Bn);
    float ct = aT.x > aT.y ? (aT.x > aT.z ? absP.x : absP.z) : (aT.y > aT.z ? absP.y : absP.z);
    float cb = aB.x > aB.y ? (aB.x > aB.z ? absP.x : absP.z) : (aB.y > aB.z ? absP.y : absP.z);
    float ft = fract(ct), fb = fract(cb);
    return smoothstep(0.0, 0.07, min(min(ft, 1.0 - ft), min(fb, 1.0 - fb)));
}

vec2 pomUV(sampler2D heightTex, vec2 uv0, vec3 relPos) {
    vec2 du = dFdx(uv0), dv = dFdy(uv0);
    vec3 dp1 = dFdx(relPos), dp2 = dFdy(relPos);
    float det = du.x * dv.y - dv.x * du.y;
    float dist = length(relPos);
    float fade = 1.0 - smoothstep(POM_FADE_NEAR, POM_FADE_FAR, dist);
    vec2 uv = uv0;
    if (fade > 0.0 && abs(det) > 1e-14) {
        vec3 n = normalize(cross(dp1, dp2));
        if (dot(n, relPos) > 0.0) n = -n;
        vec3 T = (dp1 * dv.y - dp2 * du.y) / det;   // world units per unit of u
        vec3 B = (dp2 * du.x - dp1 * dv.x) / det;   // world units per unit of v
        float lenT = length(T), lenB = length(B);
        vec3 Tn = T / lenT, Bn = B / lenB;
        vec3 V = normalize(-relPos);
        vec3 Vt = vec3(dot(V, Tn), dot(V, Bn), dot(V, n));
        if (Vt.z > 0.05) {
            vec3 absP = relPos + vec3(CameraBlockPos) - CameraOffset;
            float w = fade * pomEdgeWeight(absP, Tn, Bn);
            vec2 P = vec2(Vt.x / Vt.z / lenT, Vt.y / Vt.z / lenB) * POM_DEPTH * w;   // lateral ray displacement over the full depth, in uv
            vec2 stepUV = P / float(POM_STEPS);
            float layerD = 1.0 / float(POM_STEPS);
            float cur = 0.0;
            vec2 curUV = uv0;
            float h = 1.0 - textureLod(heightTex, curUV, 0.0).a;
            vec2 prevUV = curUV;
            float prevH = h, prevCur = cur;
            for (int i = 0; i < POM_STEPS; i++) {
                if (cur >= h) break;
                prevUV = curUV; prevH = h; prevCur = cur;
                curUV -= stepUV;
                cur += layerD;
                h = 1.0 - textureLod(heightTex, curUV, 0.0).a;
            }
            float after = h - cur, before = prevH - prevCur;
            uv = mix(curUV, prevUV, clamp(after / (after - before + 1e-6), 0.0, 1.0));
        }
    }
    return uv;
}
#endif

#endif
