#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:globals.glsl>
#include <minecraft:texture_sampling.glsl>
#include <minecraft:terrainglobals.glsl>
#ifndef MULTIDRAW_TERRAIN
    #include <minecraft:chunksection.glsl>
#endif

// Luminos: translucent terrain as seen from the sun. Output is the colour a light ray is multiplied by when it passes
// this surface; the pipeline blends it multiplicatively (dst = dst * src) into a target cleared to white.
uniform sampler2D Sampler0;

layout(location = 0) in float sphericalVertexDistance;
layout(location = 1) in float cylindricalVertexDistance;
layout(location = 2) in vec4 vertexColor;
layout(location = 3) in vec2 texCoord0;
layout(location = 4) in float chunkVisibility;

layout(location = 0) out vec4 fragColor;

void main() {
    vec4 color = sampleNearest(Sampler0, texCoord0, 1.0f / TextureSize) * vertexColor;
    if (color.a < 0.1) discard;
    // Glass texels are mostly transparent with a coloured pane; water is a grey texture tinted by the biome colour.
    // Fully opaque texels (redstone dust and other blocks forced into the translucent layer; glass, ice and water stay below ~0.8)
    // block the light: they write 0 into alpha, which the blend multiplies in, and the pack treats alpha < 1 as shadow.
    bool opaque = color.a > 0.9;
    fragColor = vec4(opaque ? vec3(1.0) : mix(vec3(1.0), color.rgb, color.a), opaque ? 0.0 : 1.0);
}
