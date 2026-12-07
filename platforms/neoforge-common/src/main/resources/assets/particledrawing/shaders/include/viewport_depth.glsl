float sampleViewportDepth(sampler2D depthTexture, vec4 transform) {
    vec2 size = vec2(textureSize(depthTexture, 0));
    vec2 samplePixel = gl_FragCoord.xy * transform.xy + size * transform.zw;
    ivec2 lastPixel = max(ivec2(round(size * transform.xy)) - 1, ivec2(0));
    return texelFetch(depthTexture, clamp(ivec2(floor(samplePixel)), ivec2(0), lastPixel), 0).r;
}
