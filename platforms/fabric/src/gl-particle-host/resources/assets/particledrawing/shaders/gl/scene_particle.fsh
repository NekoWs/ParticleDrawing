#moj_import <particledrawing:particle_gl_fog.glsl>
#moj_import <particledrawing:scene_particle_sample.glsl>

uniform sampler2D Sampler0;
uniform int PD_EmissionPass;
uniform mat4 ProjMat;

in vec2 vertexDistance;
in vec2 texCoord0;
in vec4 vertexColor;
flat in vec4 material;
flat in float emission;
in vec4 rawColor;
out vec4 fragColor;

void main() {
    vec4 mask = texture(Sampler0, texCoord0);
    vec4 color = mask * vertexColor;
    if (PD_EmissionPass != 0) {
        fragColor = particleEmission(mask, rawColor, material, emission, ProjMat, false, PD_EmissionPass == 2);
        return;
    }
    color = sampleParticleScene(mask, color, material, rawColor.rgb, ProjMat, false);
    fragColor = material.y > 0.0 ? color : pdApplyFog(color, vertexDistance);
}
