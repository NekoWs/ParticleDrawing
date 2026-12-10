#moj_import <particledrawing:particle_gl_fog.glsl>
uniform sampler2D Sampler0;
in vec2 distances;
in vec2 texCoord;
in vec4 vertexColor;
out vec4 fragColor;

void main() {
    vec4 color = texture(Sampler0, texCoord) * vertexColor;
    if (color.a <= 0.001) discard;
    fragColor = pdApplyFog(color, distances);
}
