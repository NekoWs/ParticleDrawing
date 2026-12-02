package work.nekow.particledrawing.core.client

/** 光影重建最终颜色时，世界深度可能仍在纹理左下角的低分辨率区域。 */
object ShaderDepthViewport {
    internal data class Scale(val x: Float, val y: Float)
    internal val full = Scale(1f, 1f)

    fun scaleX(): Float = IrisParticlePrograms.viewport.x
    fun scaleY(): Float = IrisParticlePrograms.viewport.y
    internal fun scaled() = IrisParticlePrograms.viewport != full

    private const val NUMBER = """(?:\d+(?:\.\d*)?|\.\d+)"""
    private val downscale = Regex("""returnPosition\*($NUMBER)-\(1(?:\.0)?-\1\);""")
    private val perAxis = Regex("""gl_Position\.xy=gl_Position\.xy\*vec2\(($NUMBER),($NUMBER)\)\+vec2\(\1,\2\)\*gl_Position\.w-gl_Position\.w;""")

    // Iris 已展开 include、选项、预设和条件分支。只匹配地形程序实际使用的左下角裁剪变换。
    internal fun terrainScale(source: String): Scale {
        if (!source.contains("VertexDownscaling") && !source.contains("gl_Position.xy")) return full
        val shader = source.filterNot(Char::isWhitespace)
        val match = if ("VertexDownscaling(gl_Position);" in shader) downscale.find(shader) else null
        val factors = match ?: perAxis.find(shader) ?: return full
        val x = factors.groupValues[1].toFloatOrNull() ?: return full
        val y = if (match != null) x else factors.groupValues[2].toFloatOrNull() ?: return full
        return if (x > 0f && x <= 1f && y > 0f && y <= 1f) Scale(x, y) else full
    }
}
