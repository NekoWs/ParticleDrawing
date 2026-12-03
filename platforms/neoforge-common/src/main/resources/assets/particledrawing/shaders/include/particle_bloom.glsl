vec3 particleBloomBlur(sampler2D source, vec2 uv, vec2 axis) {
    vec2 pixel = axis / vec2(textureSize(source, 0));
    vec3 center = texture(source, uv).rgb * 0.227027;
    vec3 nearField = texture(source, uv - pixel * 1.384615).rgb + texture(source, uv + pixel * 1.384615).rgb;
    vec3 middle = texture(source, uv - pixel * 3.230769).rgb + texture(source, uv + pixel * 3.230769).rgb;
    vec3 farField = texture(source, uv - pixel * 6.0).rgb + texture(source, uv + pixel * 6.0).rgb;
    return center + nearField * 0.276216 + middle * 0.085270 + farField * 0.025;
}
