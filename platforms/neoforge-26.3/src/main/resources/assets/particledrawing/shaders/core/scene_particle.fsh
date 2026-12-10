#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:fog.glsl>
#include <minecraft:dynamictransforms.glsl>
#include <minecraft:projection.glsl>
#include <particledrawing:scene_particle_sample.glsl>

uniform sampler2D Sampler0;
layout(location = 0) in vec2 distances;
layout(location = 1) in vec2 texCoord;
layout(location = 2) in vec4 vertexColor;
layout(location = 3) flat in vec4 material;
layout(location = 4) flat in float emission;
layout(location = 5) in vec4 rawColor;
layout(location = 0) out vec4 fragColor;

void main() {
    vec4 mask = texture(Sampler0, texCoord);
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
}
