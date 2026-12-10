#ifndef PARTICLEDRAWING_SCENE_PARTICLE_SAMPLE
#define PARTICLEDRAWING_SCENE_PARTICLE_SAMPLE

uniform sampler2D SceneDepth;
uniform sampler2D SceneColor;

float particleViewDepth(float depth, mat4 projection, bool zeroToOne) {
    float ndc = zeroToOne ? depth : depth * 2.0 - 1.0;
    return projection[3][2] / (ndc + projection[2][2]);
}

float particleDepthFade(float distance, mat4 projection, bool zeroToOne) {
    if (distance <= 0.0) return 1.0;
    vec2 uv = gl_FragCoord.xy / vec2(textureSize(SceneDepth, 0));
    float sceneDepth = texture(SceneDepth, uv).r;
    float gap = particleViewDepth(sceneDepth, projection, zeroToOne)
              - particleViewDepth(gl_FragCoord.z, projection, zeroToOne);
    return smoothstep(0.0, distance, gap);
}

vec3 sampleRefraction(vec2 uv, vec2 offset, bool reversedDepth) {
    vec2 displaced = uv + offset;
    float displacedDepth = texture(SceneDepth, displaced).r;
    bool foreground = reversedDepth ? displacedDepth > gl_FragCoord.z : displacedDepth < gl_FragCoord.z;
    return texture(SceneColor, foreground ? uv : displaced).rgb;
}

vec4 sampleParticleScene(vec4 mask, vec4 color, vec4 material, vec3 tint, mat4 projection, bool zeroToOne) {
    color.a *= particleDepthFade(material.x, projection, zeroToOne);
    if (color.a <= 0.001) discard;
    if (material.y > 0.0) {
        vec2 size = vec2(textureSize(SceneDepth, 0));
        vec2 uv = gl_FragCoord.xy / size;
        vec2 offset = (mask.rg * 2.0 - 1.0) * material.y * mask.a / size;
        bool reversedDepth = projection[3][2] > 0.0;
        vec3 background = sampleRefraction(uv, offset, reversedDepth);
        if (material.z > 0.0) {
            background.r = sampleRefraction(uv, offset * (1.0 + material.z), reversedDepth).r;
            background.b = sampleRefraction(uv, offset * (1.0 - material.z), reversedDepth).b;
        }
        color.rgb = background * mix(vec3(1.0), tint, material.w);
    }
    return color;
}

vec4 particleEmission(vec4 mask, vec4 color, vec4 material, float emission, mat4 projection, bool zeroToOne, bool additive) {
    float alpha = mask.a * color.a * particleDepthFade(material.x, projection, zeroToOne);
    if (alpha <= 0.001) discard;
    // The red/green channels of a refractive texture encode direction.
    vec3 textureColor = material.y > 0.0 ? vec3(1.0) : mask.rgb;
    vec3 radiance = textureColor * color.rgb * emission;
    return additive ? vec4(radiance * alpha, 0.0) : vec4(radiance, alpha);
}

#endif
