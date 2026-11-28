#version 330
#extension GL_ARB_separate_shader_objects : require

// Luminos "Luminosity": vanilla terrain vertex shader plus wind in tinted foliage and waves on water.
// Offsets depend only on the absolute block position and time, so neighbouring faces move together (no cracks) and
// the shadow pass, which uses this same shader, gets the moving shadows for free.

#include <minecraft:fog.glsl>
#include <minecraft:globals.glsl>
#include <minecraft:projection.glsl>
#include <minecraft:sample_lightmap.glsl>
#include <minecraft:terrainglobals.glsl>
#ifndef MULTIDRAW_TERRAIN
    #include <minecraft:chunksection.glsl>
#endif

layout(location = 0) in vec3 Position;
layout(location = 1) in vec4 Color;
layout(location = 2) in vec2 UV0;
layout(location = 3) in ivec2 UV2;
#ifdef MULTIDRAW_TERRAIN
layout(location = 4) in ivec3 ChunkPosition;
layout(location = 5) in float ChunkVisibility;
#endif

#ifndef OIT_ALPHA_ONLY
uniform sampler2D Sampler2;
#endif

layout(location = 0) out float sphericalVertexDistance;
layout(location = 5) out vec3 relPos;   // camera-relative position (parallax in luminos:core/terrain_pom)
layout(location = 1) out float cylindricalVertexDistance;
layout(location = 2) out vec4 vertexColor;
layout(location = 3) out vec2 texCoord0;
layout(location = 4) out float chunkVisibility;

// GameTime is a fraction of a day; whole multiples of 2*pi per day keep the motion seamless when it wraps.
const float TAU = 6.2831853;

float hash13(vec3 p) {
    p = fract(p * 0.3183099 + 0.1);
    p *= 17.0;
    return fract(p.x * p.y * p.z * (p.x + p.y + p.z));
}


void main() {
    vec3 local = Position;
    vec3 abs3 = Position + vec3(ChunkPosition);               // absolute block position
    float t = GameTime * TAU;

    float zBias = 1.0;
    #ifdef ALPHA_CUTOUT
    // Foliage: leaves, grass and ferns carry a green biome tint; doors, glass panes etc. are white-ish and stay put.
    if (Color.g > Color.r * 1.08 && Color.g > Color.b * 1.15) {
        zBias = 1.0001;   // tinted cutout (grass-block overlay, leaves) wins the depth test against coplanar untinted faces: no z-fighting
        // Foliage wind. Cube-shaped foliage (leaves: every vertex on whole-block coordinates) gets an independent small
        // random motion per corner, so crowns shimmer along their edges instead of the whole crown sliding sideways;
        // neighbouring faces share corners, so no cracks open. Cross-shaped plants (grass, ferns, cane) bend: only the
        // top corners move (corner 0 and 3 are the top of a vertical quad, 1 and 2 the base), the base stays planted.
        vec3 pr = abs(Position - floor(Position + 0.5));
        bool cubeCorner = max(pr.x, max(pr.y, pr.z)) < 0.002;
        bool leaf = cubeCorner && Color.a < 0.999;   // Luminos tags leaf vertices with alpha 254/255; grass blocks are cubes too and must stay put
        if (leaf) {
            vec3 q = floor(abs3 + 0.5);
            float ph = hash13(q) * TAU;
            float ph2 = hash13(q + 7.3) * TAU;
            vec3 off = vec3(sin(t * 350.0 + ph), 0.6 * sin(t * 270.0 + ph2), sin(t * 310.0 + ph * 1.7 + ph2));
            local += off * 0.045;
        } else if (!cubeCorner) {
            int corner = gl_VertexIndex & 3;
            float top = (corner == 0 || corner == 3) ? 1.0 : 0.0;
            top *= abs(fract(Position.y)) < 0.002 ? 0.55 : 1.0;      // full-height plants meet their upper half: bend less
            float bph = hash13(vec3(floor(abs3.xz), 3.1)) * TAU;     // every plant has its own phase
            float g1 = sin(t * 200.0 + abs3.x * 0.10 + abs3.z * 0.08 + bph);
            float g2 = sin(t * 330.0 - abs3.x * 0.06 + abs3.z * 0.12 + bph * 1.3);
            local.xz += vec2(g1 + 0.5 * g2, g2 - 0.5 * g1) * 0.075 * top;
            local.y -= abs(g1) * 0.02 * top;
        }
    }
    #endif

    // Water: tinted blue (biome water colour), only the surface vertices (above the middle of the block) move.
    if (Color.b > Color.r * 1.6 && Color.b > 0.45 && fract(Position.y) > 0.5) {
        float w1 = t * 300.0 + abs3.x * 1.3 + abs3.z * 0.9;
        float w2 = t * 200.0 - abs3.x * 0.8 + abs3.z * 1.6;
        local.y += (sin(w1) + sin(w2)) * 0.02;
    }

    vec3 pos = local + (ChunkPosition - CameraBlockPos) + CameraOffset;
    gl_Position = ProjMat * ModelViewMat * vec4(pos, 1.0);
    gl_Position.z *= zBias;   // reversed-Z: larger depth = nearer (shortcut: relative bias, tuned for the Vulkan matrices)

    sphericalVertexDistance = fog_spherical_distance(pos);
    cylindricalVertexDistance = fog_cylindrical_distance(pos);
    #ifndef OIT_ALPHA_ONLY
    vertexColor = Color * sample_lightmap(Sampler2, UV2);
    #else
    vertexColor = Color;
    #endif
    texCoord0 = UV0;
    relPos = pos;

    const float chunkFullyVisibleRange = 16.0;
    float dist = length(pos);
    chunkVisibility = mix(1.0, ChunkVisibility, clamp((dist - chunkFullyVisibleRange) / chunkFullyVisibleRange, 0.0, 1.0));
}
