#version 150

#moj_import <fog.glsl>

in vec3 Position;
in vec2 UV0;
in vec4 Color;
in ivec2 UV2;
in ivec2 UV1;

uniform sampler2D Sampler2;
uniform mat4 ModelViewMat;
uniform mat4 ProjMat;
uniform int FogShape;

out float vertexDistance;
out vec2 texCoord;
out vec4 vertexColor;
#moj_import <particledrawing:scene_particle_material.glsl>
flat out vec4 material;
flat out float emission;
out vec4 rawColor;

void main() {
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
    vertexDistance = fog_distance(ModelViewMat, Position, FogShape);
    texCoord = UV0;
    vertexColor = Color * texelFetch(Sampler2, UV2 / 16, 0);
    rawColor = Color;
    unpackParticleMaterial(UV1, material, emission);
}
