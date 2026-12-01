#moj_import <particledrawing:particle_gl_fog.glsl>
#moj_import <particledrawing:scene_particle_sample.glsl>

uniform sampler2D Sampler0;
uniform mat4 ProjMat;

in vec2 vertexDistance;
in vec2 texCoord0;
in vec4 vertexColor;
flat in vec2 material;
out vec4 fragColor;

void main() {
    vec4 mask = texture(Sampler0, texCoord0);
    vec4 color = mask * vertexColor;
    color = sampleParticleScene(mask, color, material, ProjMat, false);
    fragColor = material.y > 0.0 ? color : pdApplyFog(color, vertexDistance);
}
