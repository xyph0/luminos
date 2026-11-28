#version 330
#extension GL_ARB_separate_shader_objects : require

// Luminos "Luminosity": terrain fragment shader with parallax occlusion mapping. Same output as the pack's terrain.fsh (vanilla colour, thin fog),
// but the texture lookup is displaced along the view ray through the labPBR height map (alpha of the _n atlas, 1 = surface, 0 = deepest).
// Blocks without a height map read a constant 1 and do not move. Used for SOLID and CUTOUT terrain (see ParallaxPass).

#include <minecraft:fog.glsl>
#include <minecraft:globals.glsl>
#include <minecraft:texture_sampling.glsl>
#include <minecraft:oit.glsl>
#include <minecraft:terrainglobals.glsl>
#include <luminos:pom.glsl>
#ifndef MULTIDRAW_TERRAIN
    #include <minecraft:chunksection.glsl>
#endif

uniform sampler2D Sampler0;
uniform sampler2D PbrNormal;

layout(location = 0) in float sphericalVertexDistance;
layout(location = 1) in float cylindricalVertexDistance;
layout(location = 2) in vec4 vertexColor;
layout(location = 3) in vec2 texCoord0;
layout(location = 4) in float chunkVisibility;
layout(location = 5) in vec3 relPos;

layout(location = 0) out vec4 fragColor;

vec4 calculateFinalColor(vec4 color) {
    vec4 fogColor = FogColor;
    float fogValue = total_fog_value(sphericalVertexDistance, cylindricalVertexDistance, FogEnvironmentalStart, FogEnvironmentalEnd, FogRenderDistanceStart, FogRenderDistanceEnd);
    if (FogEnvironmentalEnd > 96.0) {
        fogValue = fogValue * fogValue * 0.8;
    }
    return vec4(mix(color.rgb, fogColor.rgb, fogValue * fogColor.a), color.a);
}

void main() {
    vec2 du = dFdx(texCoord0), dv = dFdy(texCoord0);
    vec2 uv = pomUV(PbrNormal, texCoord0, relPos);
    vec4 color = sampleNearest(Sampler0, uv, 1.0f / TextureSize, du, dv, sqrt(du * du + dv * dv)) * vertexColor;
    // Height-based cavity shading: texels deep in the relief are darker (self-shadowing / ambient occlusion), so the relief reads head-on too.
    color.rgb *= mix(0.5, 1.0, smoothstep(0.45, 1.0, textureLod(PbrNormal, uv, 0.0).a));
    color = mix(FogColor * vec4(1, 1, 1, color.a), color, chunkVisibility);
    #ifdef ALPHA_CUTOUT
    if (color.a < ALPHA_CUTOUT) {
        discard;
    }
    #endif
    fragColor = calculateFinalColor(color);
}
