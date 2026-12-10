#version 150

#moj_import <fog.glsl>
#moj_import <particledrawing:scene_particle_sample.glsl>

uniform sampler2D Sampler0;
uniform int PD_EmissionPass;
uniform mat4 ProjMat;
uniform vec4 ColorModulator;
uniform float FogStart;
uniform float FogEnd;
uniform vec4 FogColor;

in float vertexDistance;
in vec2 texCoord;
in vec4 vertexColor;
flat in vec4 material;
flat in float emission;
in vec4 rawColor;
out vec4 fragColor;

void main() {
    vec4 mask = texture(Sampler0, texCoord);
    vec4 color = mask * vertexColor * ColorModulator;
    if (PD_EmissionPass != 0) {
        fragColor = particleEmission(mask, rawColor, material, emission, ProjMat, false, PD_EmissionPass == 2);
        return;
    }
    color = sampleParticleScene(mask, color, material, rawColor.rgb, ProjMat, false);
    fragColor = material.y > 0.0 ? color : linear_fog(color, vertexDistance, FogStart, FogEnd, FogColor);
}
