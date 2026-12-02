#version 330

uniform sampler2D InSampler;
layout(std140) uniform PDDepthViewport { vec2 DepthScale; };

void main() {
    gl_FragDepth = texelFetch(InSampler, ivec2(gl_FragCoord.xy * DepthScale), 0).r;
}
