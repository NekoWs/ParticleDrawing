#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:projection.glsl>
#include <particledrawing:distant_depth.glsl>

layout(location = 0) in vec2 texCoord;

void main() {
    mergeDistantDepth(texCoord);
}
