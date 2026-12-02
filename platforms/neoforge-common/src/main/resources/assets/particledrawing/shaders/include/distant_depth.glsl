uniform sampler2D InSampler;

layout(std140) uniform PDDistantProjection {
    // Projection coefficients, DH reversal/range bits, and the world clip range.
    vec4 DistantProjection;
};

void mergeDistantDepth(vec2 uv) {
    float depth = texture(InSampler, uv).r;
    if (mod(DistantProjection.z, 2.0) > 0.5) depth = 1.0 - depth;
    if (depth >= 1.0) discard;

    float distantNdc = DistantProjection.z >= 2.0 ? depth : depth * 2.0 - 1.0;
    float viewDepth = DistantProjection.y / (distantNdc + DistantProjection.x);
    if (!(viewDepth > 0.0)) discard;
    float ndc = -ProjMat[2][2] + ProjMat[3][2] / viewDepth;
    float windowDepth = DistantProjection.w > 0.5 ? ndc : ndc * 0.5 + 0.5;
    if (windowDepth < 0.0 || windowDepth > 1.0) discard;
    gl_FragDepth = windowDepth;
}
