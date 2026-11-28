#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:globals.glsl>
#include <minecraft:texture_sampling.glsl>
#include <minecraft:terrainglobals.glsl>
#include <luminos:pom.glsl>
#ifndef MULTIDRAW_TERRAIN
    #include <minecraft:chunksection.glsl>
#endif

uniform sampler2D Sampler0;
#ifdef PBR_SAMPLING
uniform sampler2D PbrNormal;   // labPBR _n atlas: rg normal xy, b AO, a height
uniform sampler2D PbrSpecular; // labPBR _s atlas: r smoothness, g F0 / metal id, b porosity/SSS, a emission (255 = none)
#endif

layout(location = 0) in vec3 relPos;
layout(location = 1) in vec4 vertexColor;
layout(location = 2) in vec2 texCoord0;
#ifdef LIGHT_LOC
layout(location = 3) in vec2 lightUv;
#endif

// rgb = world-space normal * 0.5 + 0.5, a = material id / 255
layout(location = 0) out vec4 fragColor;
#ifdef MRT
// r smoothness, g raw labPBR F0/metal byte / 255 (>= 230 metal id), b AO, a emission (0 none, else a/254). Porosity is dropped.
layout(location = 1) out vec4 fragPbr;
#endif

#ifdef ALBEDO_LOC
layout(location = ALBEDO_LOC) out vec4 fragAlbedo;   // unlit surface colour: texture * vertex colour
#endif
#ifdef LIGHT_LOC
layout(location = LIGHT_LOC) out vec4 fragLight;   // r block light, g sky light (0..1)
#endif

float chroma(vec3 c) {
    float mx = max(c.r, max(c.g, c.b));
    return (mx - min(c.r, min(c.g, c.b))) / max(mx, 1e-4);
}

void main() {
    vec2 uvp = texCoord0;
    vec2 duv = dFdx(texCoord0), dvv = dFdy(texCoord0);
    #if defined(POM_DEPTH) && defined(PBR_SAMPLING)
    uvp = pomUV(PbrNormal, texCoord0, relPos);   // same displaced texel as the colour pass
    #endif
    vec4 tex = (UseRgss == 1 ? sampleRGSS(Sampler0, texCoord0, 1.0f / TextureSize) : sampleNearest(Sampler0, uvp, 1.0f / TextureSize, duv, dvv, sqrt(duv * duv + dvv * dvv)));
    vec4 color = tex * vertexColor;
    #ifdef ALPHA_CUTOUT
    if (color.a < ALPHA_CUTOUT) {
        discard;
    }
    #endif

    // Flat normal from screen-space derivatives of the camera-relative position (already in world axes).
    // Oriented toward the camera, so the derivative sign convention of the backend does not matter.
    vec3 n = normalize(cross(dFdx(relPos), dFdy(relPos)));
    if (dot(n, relPos) > 0.0) n = -n;

    // Material ids: 1 opaque, 2 cutout, 3 water, 4 stained glass, 5 other translucent. 0 = nothing drawn (sky).
    float id = float(MAT_LAYER);
    #if MAT_LAYER == 3
    // Water carries a strong biome tint in the vertex colour; glass/ice are untinted and take their colour from the texture.
    if (chroma(vertexColor.rgb) > 0.12) id = 3.0;
    else if (chroma(tex.rgb) > 0.25) id = 4.0;
    else id = 5.0;
    #endif

    #ifdef MRT
    vec4 pbr = vec4(0.0, 0.0, 1.0, 0.0); // neutral: smooth 0, f0 0, AO 1, no emission
    #ifdef PBR_SAMPLING
    {
        vec2 px = 1.0f / TextureSize;
        vec4 nt = sampleNearest(PbrNormal, uvp, px, duv, dvv, sqrt(duv * duv + dvv * dvv));
        vec4 st = sampleNearest(PbrSpecular, uvp, px, duv, dvv, sqrt(duv * duv + dvv * dvv));
        // Tangent frame by solving dp = T*du + B*dv from screen derivatives (the vertex format has no tangent).
        vec3 dp1 = dFdx(relPos), dp2 = dFdy(relPos);
        vec2 duv1 = dFdx(texCoord0), duv2 = dFdy(texCoord0);
        float det = duv1.x * duv2.y - duv2.x * duv1.y;
        if (abs(det) > 1e-14) {
            vec3 T = (dp1 * duv2.y - dp2 * duv1.y) / det;
            vec3 B = (dp2 * duv1.x - dp1 * duv2.x) / det;
            T = normalize(T - n * dot(n, T));
            B = normalize(B - n * dot(n, B));
            vec2 nxy = nt.rg * 2.0 - 1.0;
            vec3 tn = vec3(nxy, sqrt(max(0.0, 1.0 - dot(nxy, nxy))));
            // labPBR normals are OpenGL style (green = up in the image) and image v grows downwards, hence -B.
            n = normalize(T * tn.x - B * tn.y + n * tn.z);
        }
        float em = round(st.a * 255.0);
        pbr = vec4(st.r, st.g, nt.b, em < 255.0 ? em / 254.0 : 0.0);
    }
    #endif
    fragPbr = pbr;
    #endif
    #ifdef LIGHT_LOC
    fragLight = vec4(lightUv, 0.0, 1.0);
    #endif
    #ifdef ALBEDO_LOC
    fragAlbedo = vec4(color.rgb, 1.0);
    #endif
    fragColor = vec4(n * 0.5 + 0.5, id / 255.0);
}
