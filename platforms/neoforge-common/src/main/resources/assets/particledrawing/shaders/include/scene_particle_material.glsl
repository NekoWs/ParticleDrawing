#ifndef PARTICLEDRAWING_SCENE_PARTICLE_MATERIAL
#define PARTICLEDRAWING_SCENE_PARTICLE_MATERIAL

void unpackParticleMaterial(ivec2 encoded, out vec4 material, out float emission) {
    if (encoded.y >= 0) {
        material = vec4(vec2(encoded) / 256.0, 0.0, 0.0);
        emission = 0.0;
        return;
    }
    int high = encoded.y & 65535;
    material = vec4(float(encoded.x & 255) * (16.0 / 255.0),
                    float((encoded.x >> 8) & 255) * (32.0 / 255.0),
                    float(high & 31) / 31.0,
                    float((high >> 5) & 31) / 31.0);
    float level = float((high >> 10) & 31) / 31.0;
    emission = 8.0 * level * level;
}

#endif
