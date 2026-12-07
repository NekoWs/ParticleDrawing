package work.nekow.particledrawing

import work.nekow.particledrawing.core.client.ShaderDepthViewport
import work.nekow.particledrawing.core.client.ShaderDepthViewport.Scale
import work.nekow.particledrawing.core.client.IrisFinalParticles
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ShaderDepthViewportTest {
    @Test
    fun readsTheViewportUsedByTheActiveTerrainShader() {
        val transform = "vec2 ViewProjectionDownscaling(vec2 Position) { return Position * 0.75 - (1-0.75); }"
        assertEquals(Scale(1f, 1f), ShaderDepthViewport.terrainScale(transform))
        assertEquals(Scale(0.75f, 0.75f), ShaderDepthViewport.terrainScale(
            "$transform\nvoid main() { VertexDownscaling(gl_Position); }"))
    }

    @Test
    fun acceptsDifferentAxesOnlyWhenClipCoordinatesUseTheSameScaleAndOffset() {
        val clip = "gl_Position.xy = gl_Position.xy * vec2(.57, .83) + vec2(.57, .83) * gl_Position.w - gl_Position.w;"
        assertEquals(Scale(.57f, .83f), ShaderDepthViewport.terrainScale(clip))
        assertEquals(Scale(1f, 1f), ShaderDepthViewport.terrainScale(clip.replaceFirst(".57", ".25")))
        assertEquals(Scale(1f, 1f), ShaderDepthViewport.terrainScale(clip.replace(".57", "1.5")))
    }

    @Test
    fun readsActiveScaleAndJitterUniformsFromTheTerrainTransform() {
        val helper = """
            void FsrScaleVS(inout vec4 position, vec2 jitter) {
                position.xy /= position.w;
                position.xy = position.xy * fsrRenderScale + fsrRenderScale - 1.0;
                position.xy += jitter;
                position.xy *= position.w;
            }
        """.trimIndent()
        val terrain = "$helper\nvoid main() { FsrScaleVS(gl_Position, taaJitter); }"
        val uniforms = ShaderDepthViewport.Uniforms("fsrRenderScale", "taaJitter", scaleJitter = false)
        assertEquals(uniforms, ShaderDepthViewport.terrainUniforms(terrain))
        assertEquals(uniforms.copy(scaleJitter = true), ShaderDepthViewport.terrainUniforms(
            terrain.replace("+= jitter", "+= jitter * fsrRenderScale"),
        ))
        assertNull(ShaderDepthViewport.terrainUniforms(helper))
        assertNull(ShaderDepthViewport.terrainUniforms(terrain.replace("+ fsrRenderScale", "+ otherScale")))
    }

    @Test
    fun convertsClipJitterToDepthTextureOffsetUsingTheCurrentFrameScale() {
        val scale = Scale(.5f, .75f)
        val jitter = Scale(.002f, -.004f)
        assertEquals(ShaderDepthViewport.Mapping(scale, .001f, -.002f),
            ShaderDepthViewport.fromUniforms(scale, jitter, scaleJitter = false))
        assertEquals(ShaderDepthViewport.Mapping(scale, .0005f, -.0015f),
            ShaderDepthViewport.fromUniforms(scale, jitter, scaleJitter = true))
        assertEquals(ShaderDepthViewport.identity,
            ShaderDepthViewport.fromUniforms(Scale(0f, .5f), jitter, scaleJitter = false))
    }

    @Test
    fun findsTheSceneImageSampledByAllThreeLensChannels() {
        val rgb = """
            color.r = texture2D(colortex0, sampleRedUV).r;
            color.g = texture2D(colortex0, sampleFisheyeUV).g;
            color.b = texture2D(colortex0, sampleBlueUV).b;
        """.trimIndent()
        val source = "vec2 fisheyeUV = radial(uv);\n$rgb"
        assertEquals(0, IrisFinalParticles.lensColor(source))
        assertEquals(4, IrisFinalParticles.lensColor(source.replace("colortex0", "colortex4").replace("sampleFisheyeUV", "fisheyeUV")))
        assertEquals(-1, IrisFinalParticles.lensColor(source.replaceFirst("colortex0", "colortex3")))
        assertEquals(-1, IrisFinalParticles.lensColor(source.replace("sampleFisheyeUV", "texCoord")))
    }
}
