#version 330

#moj_import <minecraft:projection.glsl>
#moj_import <particledrawing:distant_depth.glsl>

in vec2 texCoord;

void main() {
    mergeDistantDepth(texCoord);
}
