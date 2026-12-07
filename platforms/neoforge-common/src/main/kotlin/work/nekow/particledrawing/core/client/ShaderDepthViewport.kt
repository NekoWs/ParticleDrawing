package work.nekow.particledrawing.core.client

/** 光影重建最终颜色时，世界深度可能仍在纹理左下角的低分辨率区域。 */
object ShaderDepthViewport {
    internal data class Scale(val x: Float, val y: Float)
    internal data class Mapping(val scale: Scale, val offsetX: Float = 0f, val offsetY: Float = 0f)
    internal data class Uniforms(val scale: String, val jitter: String, val scaleJitter: Boolean)

    internal val full = Scale(1f, 1f)
    internal val identity = Mapping(full)

    internal fun current(): Mapping = IrisParticlePrograms.depthMapping()

    private const val NUMBER = """(?:\d+(?:\.\d*)?|\.\d+)"""
    private val downscale = Regex("""returnPosition\*($NUMBER)-\(1(?:\.0)?-\1\);""")
    private val perAxis = Regex("""gl_Position\.xy=gl_Position\.xy\*vec2\(($NUMBER),($NUMBER)\)\+vec2\(\1,\2\)\*gl_Position\.w-gl_Position\.w;""")
    private const val IDENTIFIER = "[A-Za-z_][A-Za-z_0-9]*"
    private val uniformTransform = Regex(
        """void\s+($IDENTIFIER)\s*\(\s*inout\s+vec4\s+($IDENTIFIER)\s*,\s*vec2\s+($IDENTIFIER)\s*\)\s*\{\s*""" +
            """\2\.xy\s*/=\s*\2\.w\s*;\s*\2\.xy\s*=\s*\2\.xy\s*\*\s*($IDENTIFIER)\s*\+\s*\4\s*-\s*1(?:\.0)?\s*;\s*""" +
            """\2\.xy\s*\+=\s*\3(\s*\*\s*\4)?\s*;\s*\2\.xy\s*\*=\s*\2\.w\s*;""",
    )

    internal fun terrainUniforms(source: String): Uniforms? {
        val transform = uniformTransform.find(source) ?: return null
        val (function, _, _, scale, scaledJitter) = transform.destructured
        val call = Regex("""\b$function\s*\(\s*gl_Position\s*,\s*($IDENTIFIER)\s*\)\s*;""").find(source)
            ?: return null
        return Uniforms(scale, call.groupValues[1], scaledJitter.isNotEmpty())
    }

    internal fun fromUniforms(scale: Scale, jitter: Scale, scaleJitter: Boolean): Mapping {
        if (!validScale(scale.x, scale.y) || !jitter.x.isFinite() || !jitter.y.isFinite()) return identity
        // The vertex shader adds jitter in NDC. Converting [-1, 1] to UV halves that offset.
        return if (scaleJitter) Mapping(scale, jitter.x * scale.x * .5f, jitter.y * scale.y * .5f)
        else Mapping(scale, jitter.x * .5f, jitter.y * .5f)
    }

    // Iris 已展开 include、选项、预设和条件分支。只匹配地形程序实际使用的左下角裁剪变换。
    internal fun terrainScale(source: String): Scale {
        if (!source.contains("VertexDownscaling") && !source.contains("gl_Position.xy")) return full
        val shader = source.filterNot(Char::isWhitespace)
        val match = if ("VertexDownscaling(gl_Position);" in shader) downscale.find(shader) else null
        val factors = match ?: perAxis.find(shader) ?: return full
        val x = factors.groupValues[1].toFloatOrNull() ?: return full
        val y = if (match != null) x else factors.groupValues[2].toFloatOrNull() ?: return full
        return if (validScale(x, y)) Scale(x, y) else full
    }

    private fun validScale(x: Float, y: Float) = x > 0f && x <= 1f && y > 0f && y <= 1f
}
