#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:fog.glsl>
#include <minecraft:dynamictransforms.glsl>
#include <minecraft:projection.glsl>
#include <particledrawing:scene_particle_sample.glsl>

#if PD_SCENE_INSTANCED
uniform sampler2D PDSceneTexture0;
uniform sampler2D PDSceneTexture1;
uniform sampler2D PDSceneTexture2;
uniform sampler2D PDSceneTexture3;
layout(location = 6) flat in uint textureSlot;

vec4 sceneMask(vec2 uv) {
    vec2 dx = dFdx(uv);
    vec2 dy = dFdy(uv);
    switch (textureSlot) {
        case 1u: return textureGrad(PDSceneTexture1, uv, dx, dy);
        case 2u: return textureGrad(PDSceneTexture2, uv, dx, dy);
        case 3u: return textureGrad(PDSceneTexture3, uv, dx, dy);
        default: return textureGrad(PDSceneTexture0, uv, dx, dy);
    }
}
#else
uniform sampler2D Sampler0;

vec4 sceneMask(vec2 uv) {
    return texture(Sampler0, uv);
}
#endif
layout(location = 0) in vec2 distances;
layout(location = 1) in vec2 texCoord;
layout(location = 2) in vec4 vertexColor;
layout(location = 3) flat in vec4 material;
layout(location = 4) flat in float emission;
layout(location = 5) in vec4 rawColor;
#if PD_SCENE_PREMULTIPLIED
layout(location = 7) flat in uint addFlag;
#endif
layout(location = 0) out vec4 fragColor;

void main() {
    vec4 mask = sceneMask(texCoord);
#if PD_ZERO_TO_ONE
    const bool zeroToOne = true;
#else
    const bool zeroToOne = false;
#endif
    vec4 color = mask * vertexColor * ColorModulator;
#if PD_EMISSION
    fragColor = particleEmission(mask, rawColor, material, emission, ProjMat, zeroToOne, PD_EMISSION == 2);
#else
    color = sampleParticleScene(mask, color, material, rawColor.rgb, ProjMat, zeroToOne);
    fragColor = material.y > 0.0 ? color : apply_fog(color, distances.x, distances.y,
        FogEnvironmentalStart, FogEnvironmentalEnd, FogRenderDistanceStart, FogRenderDistanceEnd, FogColor);
#endif
#if PD_SCENE_PREMULTIPLIED
    // Scene sampling rejects low coverage before the blend mode changes the output alpha.
    float alpha = fragColor.a;
    fragColor = vec4(fragColor.rgb * alpha, addFlag == 0u ? alpha : 0.0);
#endif
}
