#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:globals.glsl>
#include <minecraft:terrainglobals.glsl>
#ifndef MULTIDRAW_TERRAIN
    #include <minecraft:chunksection.glsl>
#endif

// Luminos: cut-out terrain (leaves, plants) as seen from the sun. The alpha test lets the hardware pick the mip level from
// the shadow texel footprint, so the alpha is blurred about as much as one shadow texel covers (a fixed level was far too
// coarse on 16x textures: square shadows).
uniform sampler2D Sampler0;

layout(location = 0) in float sphericalVertexDistance;
layout(location = 1) in float cylindricalVertexDistance;
layout(location = 2) in vec4 vertexColor;
layout(location = 3) in vec2 texCoord0;
layout(location = 4) in float chunkVisibility;

layout(location = 0) out vec4 fragColor;

void main() {
    float a = texture(Sampler0, texCoord0).a * vertexColor.a;   // mip level follows the shadow texel footprint: ~1 pixel of a 16x sprite, a blur of a few pixels on 64x packs
    if (a < 0.4) {
        discard;
    }
    fragColor = vec4(0.0);
}
