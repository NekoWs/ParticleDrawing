#moj_import <particledrawing:particle_gl_fog.glsl>
#moj_import <particledrawing:particle_oit.glsl>

uniform sampler2D Sampler0;

in vec2 vertexDistance;
in vec2 texCoord0;
in vec4 vertexColor;
out vec4 fragColor;

void main() {
    vec4 color = texture(Sampler0, texCoord0) * vertexColor;
    if (color.a <= 0.001) discard;
    fragColor = pd_accumulate_transparency(pdApplyFog(color, vertexDistance));
}
