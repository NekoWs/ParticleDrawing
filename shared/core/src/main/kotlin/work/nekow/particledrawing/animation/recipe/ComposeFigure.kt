package work.nekow.particledrawing.animation.recipe

import work.nekow.particledrawing.animation.recipe.ParticleBlockReader.Token
import work.nekow.particledrawing.api.ParticleSeed
import work.nekow.particledrawing.api.ProceduralSamples
import work.nekow.particledrawing.math.Vec3
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Geometry sampled once in local coordinates and reused for each compose copy. */
class ComposeFigure private constructor(
    val shape: String,
    private val origin: Vec3,
    private val end: Vec3,
    private val dimensions: Map<String, Double>,
    private val plane: String,
    private val hollow: Boolean,
    private val edges: Boolean,
    private val text: String?,
    private val facing: String,
    val pointset: String?,
    private val grid: ProceduralSamples.Grid? = null,
    private val parameters: List<Double>? = null,
    private val copyParameters: List<DoubleArray>? = null,
) {
    internal val gridSize: Int? get() = grid?.size
    internal val isAdaptiveCurve: Boolean get() = parameters != null || copyParameters != null
    internal val hasCopyParameters: Boolean get() = copyParameters != null

    fun seeds(samples: Int, count: Int, resolvePointSet: (String) -> List<Vec3>): List<ParticleSeed> {
        copyParameters?.let { return ProceduralSamples.AdaptiveCopies(it) }
        require(count in 1..ParticleComposition.MAX_SAMPLES && samples in 1..count && count % samples == 0)
        parameters?.let { values ->
            require(samples == values.size)
            return List(count) { index -> ParticleSeed(Vec3.ZERO, u = values[index % samples], localIndex = index) }
        }
        grid?.let {
            require(samples == it.size)
            return if (count == samples) it else ProceduralSamples.Selection(it, count)
        }
        val geometry = points(samples, resolvePointSet)
        val selected = if (geometry.size <= samples) geometry else List(samples) {
            geometry[(progress(it, samples) * (geometry.size - 1)).roundToInt()]
        }
        return ProceduralSamples.Geometry(selected, samples, count)
    }

    private fun points(samples: Int, resolvePointSet: (String) -> List<Vec3>): List<Vec3> {
        val points = ArrayList<Vec3>()
        fun place(point: Vec3) {
            val position = origin.add(point)
            require(points.size < ParticleComposition.MAX_SAMPLES) { "$shape exceeds the geometry sample limit" }
            require(position.x.isFinite() && position.y.isFinite() && position.z.isFinite()) { "invalid $shape position" }
            points += position
        }
        fun dimension(name: String) = dimensions.getValue(name)
        when (shape) {
            "dot", "field" -> place(Vec3.ZERO)
            "line", "beam" -> repeat(samples) { place(end.subtract(origin).scale(progress(it, samples))) }
            "helix" -> repeat(samples) {
                val u = progress(it, samples)
                val angle = TAU * dimension("turns") * u
                val radius = dimension("radius")
                place(Vec3(radius * cos(angle), dimension("height") * (u - .5), radius * sin(angle)))
            }
            "sphere" -> repeat(samples) {
                val y = 1 - 2 * progress(it, samples)
                val radius = dimension("radius")
                val ring = radius * sqrt(1 - y * y)
                val angle = PI * (3 - sqrt(5.0)) * it
                place(Vec3(ring * cos(angle), radius * y, ring * sin(angle)))
            }
            "sin" -> repeat(samples) {
                val u = progress(it, samples)
                place(inPlane((u - .5) * dimension("width"), sin(u * TAU * dimension("cycles")) * dimension("height")))
            }
            "disc" -> {
                val radius = dimension("radius")
                val layers = dimension("layers").toInt()
                for (layer in 0..layers) {
                    val r = radius * (layer.toDouble() / layers)
                    val count = maxOf(if (layer == 0) 1 else 0, floor(dimension("perimeter") * r / maxOf(.001, radius)).toInt())
                    repeat(count) {
                        val angle = TAU * it / count
                        place(inPlane(r * cos(angle), r * sin(angle)))
                    }
                }
            }
            "triangle", "hexagram" -> {
                val segments = dimension("segments").toInt()
                val radius = dimension("radius")
                repeat(if (shape == "triangle") 1 else 2) { rotation ->
                    repeat(3) { edge ->
                        val a = TAU * edge / 3 + rotation * PI / 3
                        val b = a + TAU / 3
                        val from = inPlane(radius * cos(a), radius * sin(a))
                        val to = inPlane(radius * cos(b), radius * sin(b))
                        repeat(segments) { place(from.lerp(to, it.toDouble() / segments)) }
                    }
                }
            }
            "rect", "cuboid" -> box(::place)
            "text" -> {
                val direction = when (facing) {
                    "north" -> Vec3(-1.0, 0.0, 0.0)
                    "east" -> Vec3(0.0, 0.0, -1.0)
                    "west" -> Vec3(0.0, 0.0, 1.0)
                    else -> Vec3(1.0, 0.0, 0.0)
                }
                for (point in ComposeTextSampler.sample(checkNotNull(text), samples, dimension("size"))) {
                    place(direction.scale(point.x).add(0.0, point.y, 0.0))
                }
            }
            "pointset" -> resolvePointSet(checkNotNull(pointset)).forEach(::place)
            else -> error("Unknown compose geometry: $shape")
        }
        require(points.isNotEmpty()) { "$shape has no geometry samples" }
        return points
    }

    private fun box(place: (Vec3) -> Unit) {
        val width = dimensions.getValue("width")
        val height = dimensions.getValue("height")
        val depth = dimensions["depth"] ?: 0.0
        val density = dimensions.getValue("density").toInt()
        if (edges) {
            val half = Vec3(width / 2, height / 2, depth / 2)
            val dimensions = Vec3(width, height, depth)
            val seen = HashSet<Int>()
            for ((a, b) in BOX_EDGES) repeat(density) { i ->
                val corner = when (i) { 0 -> a; density - 1 -> b; else -> null }
                if (corner == null || seen.add(corner)) {
                    place(BOX_CORNERS[a].lerp(BOX_CORNERS[b], progress(i, density)).multiply(dimensions).subtract(half))
                }
            }
            return
        }
        val step = maxOf(width, height, depth) / (density - 1)
        require(step > 0) { "invalid $shape spacing" }
        val nx = floor(width / step).toInt() + 1
        val ny = floor(height / step).toInt() + 1
        val nz = if (shape == "rect") 0 else floor(depth / step).toInt() + 1
        for (x in 0..nx) {
            val interiorColumn = hollow && x in 1 until nx
            val yStride = if (interiorColumn && shape == "rect") maxOf(1, ny) else 1
            for (y in 0..ny step yStride) {
                val interior = interiorColumn && y in 1 until ny
                val a = x * step - width / 2
                val b = y * step - height / 2
                for (z in 0..nz step if (interior && nz > 0) nz else 1) {
                    place(if (shape == "rect") inPlane(a, b) else Vec3(a, b, z * step - depth / 2))
                }
            }
        }
    }

    private fun inPlane(a: Double, b: Double) = when (plane) {
        "xy" -> Vec3(a, b, 0.0)
        "yz" -> Vec3(0.0, a, b)
        else -> Vec3(a, 0.0, b)
    }

    companion object {
        internal fun adaptiveCurve(shape: String, parameters: List<Double>): ComposeFigure = ComposeFigure(
            shape, Vec3.ZERO, Vec3.ZERO, emptyMap(), "xz", false, false, null, "south", null, parameters = parameters,
        )

        internal fun adaptiveCopies(shape: String, parameters: List<DoubleArray>): ComposeFigure = ComposeFigure(
            shape, Vec3.ZERO, Vec3.ZERO, emptyMap(), "xz", false, false, null, "south", null, copyParameters = parameters,
        )

        val shapes = listOf("dot", "field", "line", "beam", "helix", "circle", "disc", "triangle", "hexagram",
            "rect", "sphere", "cuboid", "text", "sin", "expr", "pointset", "curve", "path")

        private const val TAU = 2 * PI
        private val decimal = Regex("[+-]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)(?:[eE][+-]?\\d+)?")
        private val integer = Regex("[+-]?\\d+")
        private val name = Regex("[A-Za-z0-9_.:-]{1,64}")
        private val planes = setOf("xy", "xz", "yz")
        private val facingDirections = setOf("north", "south", "east", "west")
        private val planeShapes = setOf("disc", "triangle", "hexagram", "rect", "sin")
        private val BOX_CORNERS = listOf(Vec3.ZERO, Vec3(1.0, 0.0, 0.0), Vec3(1.0, 0.0, 1.0), Vec3(0.0, 0.0, 1.0),
            Vec3(0.0, 1.0, 0.0), Vec3(1.0, 1.0, 0.0), Vec3(1.0, 1.0, 1.0), Vec3(0.0, 1.0, 1.0))
        private val BOX_EDGES = listOf(0 to 1, 1 to 2, 2 to 3, 3 to 0, 0 to 4, 1 to 5, 2 to 6, 3 to 7, 4 to 5, 5 to 6, 6 to 7, 7 to 4)

        private fun progress(i: Int, count: Int) = i.toDouble() / maxOf(1, count - 1)

        internal fun parse(shape: String, reader: ParticleBlockReader): ComposeFigure = with(reader) {
            fun number(label: String, minimum: Double = Double.NEGATIVE_INFINITY): Double {
                val raw = value(Token.NUMBER)
                val value = raw.toDoubleOrNull()
                if (!decimal.matches(raw) || value == null || !value.isFinite() || value < minimum) fail("invalid $label")
                return value
            }
            fun vector() = Vec3(number("position"), number("position"), number("position"))
            if (shape == "grid") {
                expect("from")
                val min = vector()
                expect("to")
                val max = vector()
                expect("step")
                val grid = ProceduralSamples.Grid(min, max, number("step", Double.MIN_VALUE))
                return ComposeFigure(shape, Vec3.ZERO, Vec3.ZERO, emptyMap(), "xz", false, false, null, "south", null, grid)
            }
            val dimensions = LinkedHashMap<String, Double>()
            fun size(key: String, fallback: Double, min: Double = 0.0) {
                dimensions[key] = if (take(key)) number(key, min) else fallback
            }
            fun subdivisions(key: String, fallback: Int, min: Int = 1) {
                val raw = if (take(key)) value(Token.NUMBER) else fallback.toString()
                val count = raw.toIntOrNull()
                if (!integer.matches(raw) || count == null || count !in min..ParticleComposition.MAX_SAMPLES) fail("invalid $key")
                dimensions[key] = count.toDouble()
            }
            val pointset = if (shape == "pointset") value().also { if (!name.matches(it)) fail("invalid pointset name") } else null
            val segment = shape == "line" || shape == "beam"
            val origin = if (segment) { expect("from"); vector() } else if (take("at")) vector() else Vec3.ZERO
            val end = if (segment) { expect("to"); vector() } else Vec3.ZERO
            var text: String? = null
            var facing = "south"
            when (shape) {
                "helix" -> { size("radius", 1.0); size("height", 2.0); size("turns", 2.0, Double.NEGATIVE_INFINITY) }
                "sphere" -> size("radius", 1.5)
                "sin" -> { size("width", 3.0); size("height", .75); size("cycles", 1.0, Double.NEGATIVE_INFINITY) }
                "disc" -> { size("radius", 1.5); subdivisions("perimeter", 48); subdivisions("layers", 6) }
                "triangle", "hexagram" -> { size("radius", 1.5); subdivisions("segments", 12) }
                "rect", "cuboid" -> {
                    if (shape == "cuboid" && take("size")) {
                        val side = number("size", Double.MIN_VALUE)
                        for (key in listOf("width", "height", "depth")) dimensions[key] = side
                    } else {
                        size("width", 2.0); size("height", 2.0)
                        if (shape == "cuboid") size("depth", 2.0)
                    }
                    if (dimensions.values.all { it == 0.0 }) fail("expected nonzero size")
                    subdivisions("density", if (shape == "rect") 10 else 5, 2)
                }
                "text" -> {
                    expect("text")
                    text = value()
                    size("size", 2.0, Double.MIN_VALUE)
                    if (take("facing")) facing = word().also { if (it !in facingDirections) fail("invalid text facing") }
                }
            }
            val plane = if (shape in planeShapes && take("axis")) word().also { if (it !in planes) fail("invalid axis") }
                else if (shape == "sin") "xy" else "xz"
            val edges = shape == "cuboid" && take("edges")
            if (edges && listOf("width", "height", "depth").any { dimensions.getValue(it) <= 0 }) fail("expected positive edge size")
            val hollow = !edges && shape in setOf("rect", "cuboid") && take("hollow") && !take("false")
            if (hollow) take("true")
            ComposeFigure(shape, origin, end, dimensions, plane, hollow, edges, text, facing, pointset)
        }
    }
}
