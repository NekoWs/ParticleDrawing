#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:fog.glsl>
#include <minecraft:dynamictransforms.glsl>
#include <minecraft:projection.glsl>
#include <minecraft:sample_lightmap.glsl>

#if PD_SCENE_INSTANCED
uniform usamplerBuffer PDSceneQuads;

uint quadWord(int index) {
    return texelFetch(PDSceneQuads, index / 4)[index % 4];
}

ivec2 quadShorts(uint value) {
    return ivec2(int(value << 16u) >> 16, int(value) >> 16);
}

vec3 ribbonNormalize(vec3 direction) {
    float lengthSquared = dot(direction, direction);
    return lengthSquared < 1e-8 ? vec3(0.0) : direction * inversesqrt(lengthSquared);
}

vec3 ribbonSide(vec3 tangent, vec3 view, bool mitered) {
    if (mitered && dot(tangent, tangent) < 1e-8) return vec3(0.0);
    vec3 side = ribbonNormalize(cross(tangent, view));
    if (any(notEqual(side, vec3(0.0)))) return side;
    vec3 basis = abs(tangent.y) < abs(tangent.x) ? vec3(0.0, 1.0, 0.0) : vec3(1.0, 0.0, 0.0);
    side = ribbonNormalize(cross(tangent, basis));
    if (mitered && all(equal(side, vec3(0.0)))) side = ribbonNormalize(cross(tangent, vec3(0.0, 0.0, 1.0)));
    return side;
}

vec3 ribbonAxis(vec3 incoming, vec3 outgoing, vec3 center, bool mitered) {
    if (!mitered) {
        vec3 tangent = incoming + outgoing;
        return ribbonSide(dot(tangent, tangent) < 1e-8 ? incoming : tangent, -center, false);
    }
    vec3 a = ribbonSide(incoming, -center, true);
    vec3 b = ribbonSide(outgoing, -center, true);
    if (all(equal(a, vec3(0.0)))) return b;
    if (all(equal(b, vec3(0.0)))) return a;
    vec3 bisector = ribbonNormalize(a + b);
    if (all(equal(bisector, vec3(0.0)))) return a;
    return bisector / max(0.5, dot(bisector, b));
}

layout(location = 6) flat out uint textureSlot;
#if PD_SCENE_PREMULTIPLIED
layout(location = 7) flat out uint addFlag;
#endif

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
    int corner = quadCorners[gl_VertexIndex % 6];
    uint descriptor = quadWord(quad * 2);
    int record = int(descriptor & 0x1fffffffu);
    textureSlot = (descriptor >> 29u) & 3u;
#if PD_SCENE_PREMULTIPLIED
    addFlag = descriptor >> 31u;
#endif
    uvec4 head = texelFetch(PDSceneQuads, record);
    vec3 Position;
    vec2 UV0;
    uint argb;
    uint light;
    if (head.w == 0u) {
        vec4 rotation = uintBitsToFloat(texelFetch(PDSceneQuads, record + 1));
        uvec4 style = texelFetch(PDSceneQuads, record + 2);
        vec4 uv = uintBitsToFloat(texelFetch(PDSceneQuads, record + 3));
        bool right = corner < 2;
        bool top = corner == 1 || corner == 2;
        vec2 sign = vec2(right ? 1.0 : -1.0, top ? 1.0 : -1.0);
        vec3 local = vec3(sign * uintBitsToFloat(style.xy), 0.0);
        vec3 axis = rotation.xyz;
        float w = rotation.w;
        Position = uintBitsToFloat(head.xyz) + (w * w - dot(axis, axis)) * local
            + 2.0 * (dot(axis, local) * axis + w * cross(axis, local));
        UV0 = vec2(right ? uv.y : uv.x, top ? uv.z : uv.w);
        argb = style.z;
        light = style.w;
    } else if (head.w == 4u) {
        // CPU-oriented trail. Corners are A-left, A-right, B-right, B-left.
        vec4 uv = uintBitsToFloat(texelFetch(PDSceneQuads, record + 4));
        Position = uintBitsToFloat(texelFetch(PDSceneQuads, record + corner).xyz);
        UV0 = vec2(corner < 2 ? uv.x : uv.y, (corner == 0 || corner == 3) ? uv.w : uv.z);
        argb = texelFetch(PDSceneQuads, record + (corner < 2 ? 1 : 2)).w;
        light = texelFetch(PDSceneQuads, record + 3).w;
    } else if (head.w == 2u || head.w == 3u) {
        bool start = corner < 2;
        bool left = corner == 0 || corner == 3;
        vec4 b = uintBitsToFloat(texelFetch(PDSceneQuads, record + 1));
        vec4 previous = uintBitsToFloat(texelFetch(PDSceneQuads, record + 2));
        vec3 along = uintBitsToFloat(texelFetch(PDSceneQuads, record + 3).xyz);
        vec3 next = uintBitsToFloat(texelFetch(PDSceneQuads, record + 4).xyz);
        vec3 center = start ? uintBitsToFloat(head.xyz) : b.xyz;
        vec3 axis = ribbonAxis(start ? previous.xyz : along, start ? along : next, center, head.w == 3u);
        Position = center + (left ? -1.0 : 1.0) * (start ? previous.w : b.w) * axis;
        vec3 uv = uintBitsToFloat(texelFetch(PDSceneQuads, record + 5).xyz);
        UV0 = vec2(uv.x, left ? uv.y : uv.z);
        uvec4 appearance = texelFetch(PDSceneQuads, record + 6);
        argb = start ? appearance.x : appearance.y;
        light = start ? appearance.z : appearance.w;
    } else {
        int base = 4 * (record + 1) + 7 * corner;
        Position = uintBitsToFloat(uvec3(quadWord(base), quadWord(base + 1), quadWord(base + 2)));
        UV0 = uintBitsToFloat(uvec2(quadWord(base + 3), quadWord(base + 4)));
        argb = quadWord(base + 5);
        light = quadWord(base + 6);
    }
    vec4 Color = vec4((argb >> 16u) & 255u, (argb >> 8u) & 255u, argb & 255u, argb >> 24u) / 255.0;
    ivec2 UV2 = quadShorts(light);
    ivec2 UV1 = quadShorts(quadWord(quad * 2 + 1));
#endif
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
    distances = vec2(fog_spherical_distance(Position), fog_cylindrical_distance(Position));
    texCoord = UV0;
    vertexColor = Color * sample_lightmap(Sampler2, UV2);
    rawColor = Color;
    unpackParticleMaterial(UV1, material, emission);
}
