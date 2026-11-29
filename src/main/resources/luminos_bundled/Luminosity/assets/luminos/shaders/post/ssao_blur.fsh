#version 330
#extension GL_ARB_separate_shader_objects : require

// Luminos "Luminosity": depth-aware 5x5 blur of the ambient occlusion (the sampling pattern is noisy by design).
uniform sampler2D MainDepthSampler;
uniform sampler2D AoSampler;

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

void main() {
    float d0 = texture(MainDepthSampler, texCoord).r;
    if (d0 <= 0.0) { fragColor = vec4(1.0); return; }
    vec2 px = 1.0 / vec2(textureSize(AoSampler, 0));
    float sum = 0.0, wsum = 0.0;
    for (int j = -2; j <= 2; j++) {
        for (int i = -2; i <= 2; i++) {
            vec2 uv = texCoord + vec2(float(i), float(j)) * px * 2.0;   // stride 2: the 14-sample pattern left a crawling speckle with a 5x5 kernel
            float dn = texture(MainDepthSampler, uv).r;
            float w = (abs(dn / d0 - 1.0) < 0.015 ? 1.0 : 0.0) * (3.0 - abs(float(i)) * 0.4 - abs(float(j)) * 0.4);
            sum += w * texture(AoSampler, uv).r; wsum += w;
        }
    }
    fragColor = vec4(vec3(wsum > 0.0 ? sum / wsum : 1.0), 1.0);
}
