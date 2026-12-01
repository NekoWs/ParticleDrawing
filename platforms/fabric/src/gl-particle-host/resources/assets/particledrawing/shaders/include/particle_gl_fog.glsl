#ifdef PD_FOG_BUFFER
layout(std140) uniform Fog {
    vec4 FogColor;
    float FogEnvironmentalStart;
    float FogEnvironmentalEnd;
    float FogRenderDistanceStart;
    float FogRenderDistanceEnd;
    float FogSkyEnd;
    float FogCloudsEnd;
};
#else
uniform vec4 FogColor;
uniform float FogStart;
uniform float FogEnd;
uniform int FogShape;
#endif

vec2 pdFogDistance(vec3 p) {
    return vec2(length(p), max(length(p.xz), abs(p.y)));
}

float pdLinearFog(float distance, float start, float end) {
    if (distance <= start) return 0.0;
    if (distance >= end) return 1.0;
    return (distance - start) / (end - start);
}

vec4 pdApplyFog(vec4 color, vec2 distance) {
#ifdef PD_FOG_BUFFER
    float fog = max(pdLinearFog(distance.x, FogEnvironmentalStart, FogEnvironmentalEnd),
                    pdLinearFog(distance.y, FogRenderDistanceStart, FogRenderDistanceEnd));
#else
    float d = FogShape == 0 ? distance.x : distance.y;
    float fog = d <= FogStart ? 0.0 : d >= FogEnd ? 1.0 : smoothstep(FogStart, FogEnd, d);
#endif
    return vec4(mix(color.rgb, FogColor.rgb, fog * FogColor.a), color.a);
}
