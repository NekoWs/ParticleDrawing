#version 330
#extension GL_ARB_separate_shader_objects : require
#include <particledrawing:particle_bloom.glsl>

uniform sampler2D InSampler;
layout(location = 0) in vec2 texCoord;
layout(location = 0) out vec4 fragColor;

void main() {
#if PD_BLOOM_PASS == 0
    fragColor = vec4(particleBloomBlur(InSampler, texCoord, vec2(2.0, 0.0)), 0.0);
#elif PD_BLOOM_PASS == 1
    fragColor = vec4(particleBloomBlur(InSampler, texCoord, vec2(0.0, 1.0)), 0.0);
#else
    fragColor = vec4(texture(InSampler, texCoord).rgb, 0.0);
#endif
}
