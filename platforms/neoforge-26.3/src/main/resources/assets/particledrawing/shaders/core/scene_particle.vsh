#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:fog.glsl>
#include <minecraft:dynamictransforms.glsl>
#include <minecraft:projection.glsl>
#include <minecraft:sample_lightmap.glsl>

#if PD_SCENE_INSTANCED
layout(std140) uniform PDSceneQuads {
    uvec4 quadWords[896];
    uint quadMaterial;
};

uint quadWord(int index) {
    return quadWords[index / 4][index % 4];
}

ivec2 quadShorts(uint value) {
    return ivec2(int(value << 16u) >> 16, int(value) >> 16);
}

const int quadCorners[6] = int[6](0, 1, 2, 2, 3, 0);
#else
layout(location = 0) in vec3 Position;
layout(location = 1) in vec2 UV0;
layout(location = 2) in vec4 Color;
layout(location = 3) in ivec2 UV2;
layout(location = 4) in ivec2 UV1;
#endif

uniform sampler2D Sampler2;
layout(location = 0) out vec2 distances;
layout(location = 1) out vec2 texCoord;
layout(location = 2) out vec4 vertexColor;
#include <particledrawing:scene_particle_material.glsl>
layout(location = 3) flat out vec4 material;
layout(location = 4) flat out float emission;
layout(location = 5) out vec4 rawColor;

void main() {
#if PD_SCENE_INSTANCED
    int quad = gl_VertexIndex / 6 + gl_InstanceIndex;
    int base = 28 * quad + 7 * quadCorners[gl_VertexIndex % 6];
    vec3 Position = uintBitsToFloat(uvec3(quadWord(base), quadWord(base + 1), quadWord(base + 2)));
    vec2 UV0 = uintBitsToFloat(uvec2(quadWord(base + 3), quadWord(base + 4)));
    uint argb = quadWord(base + 5);
    vec4 Color = vec4((argb >> 16u) & 255u, (argb >> 8u) & 255u, argb & 255u, argb >> 24u) / 255.0;
    ivec2 UV2 = quadShorts(quadWord(base + 6));
    ivec2 UV1 = quadShorts(quadMaterial);
#endif
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
    distances = vec2(fog_spherical_distance(Position), fog_cylindrical_distance(Position));
    texCoord = UV0;
    vertexColor = Color * sample_lightmap(Sampler2, UV2);
    rawColor = Color;
    unpackParticleMaterial(UV1, material, emission);
}
