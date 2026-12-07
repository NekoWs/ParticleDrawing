#version 330

#include <particledrawing:viewport_depth.glsl>

uniform sampler2D InSampler;
layout(std140) uniform PDDepthViewport { vec4 DepthTransform; };

void main() {
    gl_FragDepth = sampleViewportDepth(InSampler, DepthTransform);
}
