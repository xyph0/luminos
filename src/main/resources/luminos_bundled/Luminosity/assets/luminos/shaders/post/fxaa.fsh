#version 330
#extension GL_ARB_separate_shader_objects : require

// Luminos "Luminosity": last pass. FXAA 3.11 "console" style (edge-directed blur, 4 taps + 2 optional); works on the tone-mapped image.
uniform sampler2D InSampler;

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

float luma(vec3 c) { return dot(c, vec3(0.299, 0.587, 0.114)); }

void main() {
    vec2 px = 1.0 / vec2(textureSize(InSampler, 0));
    vec3 rgbM = texture(InSampler, texCoord).rgb;
    if (Options.y < 0.5) { fragColor = vec4(rgbM, 1.0); return; }   // antialiasing option off
    vec3 rgbNW = texture(InSampler, texCoord + vec2(-1.0, -1.0) * px).rgb;
    vec3 rgbNE = texture(InSampler, texCoord + vec2(1.0, -1.0) * px).rgb;
    vec3 rgbSW = texture(InSampler, texCoord + vec2(-1.0, 1.0) * px).rgb;
    vec3 rgbSE = texture(InSampler, texCoord + vec2(1.0, 1.0) * px).rgb;
    float lM = luma(rgbM), lNW = luma(rgbNW), lNE = luma(rgbNE), lSW = luma(rgbSW), lSE = luma(rgbSE);
    float lMin = min(lM, min(min(lNW, lNE), min(lSW, lSE)));
    float lMax = max(lM, max(max(lNW, lNE), max(lSW, lSE)));
    if (lMax - lMin < max(0.0312, lMax * 0.125)) { fragColor = vec4(rgbM, 1.0); return; }   // flat area: leave untouched

    vec2 dir = vec2(-((lNW + lNE) - (lSW + lSE)), (lNW + lSW) - (lNE + lSE));
    float dirReduce = max((lNW + lNE + lSW + lSE) * 0.03125, 1.0 / 128.0);
    dir = clamp(dir / (min(abs(dir.x), abs(dir.y)) + dirReduce), vec2(-8.0), vec2(8.0)) * px;

    vec3 rgbA = 0.5 * (texture(InSampler, texCoord + dir * (1.0 / 3.0 - 0.5)).rgb + texture(InSampler, texCoord + dir * (2.0 / 3.0 - 0.5)).rgb);
    vec3 rgbB = rgbA * 0.5 + 0.25 * (texture(InSampler, texCoord + dir * -0.5).rgb + texture(InSampler, texCoord + dir * 0.5).rgb);
    float lB = luma(rgbB);
    fragColor = vec4((lB < lMin || lB > lMax) ? rgbA : rgbB, 1.0);
}
