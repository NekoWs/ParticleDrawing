package work.nekow.particledrawing.dev

import com.mojang.blaze3d.platform.NativeImage
import com.mojang.logging.LogUtils
import net.minecraft.client.Minecraft
import net.minecraft.commands.CommandSource
import net.minecraft.commands.CommandResultCallback
import net.minecraft.network.chat.Component
import net.neoforged.fml.ModList
import net.neoforged.api.distmarker.Dist
import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.fml.common.EventBusSubscriber
import net.neoforged.neoforge.client.event.RenderFrameEvent
import work.nekow.particledrawing.core.client.ShaderCompat
import work.nekow.particledrawing.perf.ParticlePerf
import java.io.BufferedWriter
import java.io.PrintWriter
import java.io.StringWriter
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.function.Consumer

/** 从游戏自己的帧缓冲录制 RGBA。设置 PD_CAPTURE_FPS=0 时读取每个渲染帧。 */
@EventBusSubscriber(modid = "particledrawing", value = [Dist.CLIENT])
object RecordingCapture {
    private val logger = LogUtils.getLogger()
    private val directory = System.getenv("PD_CAPTURE_DIR")?.takeIf(String::isNotBlank)?.let(Path::of)
    private val timingOnly = System.getenv("PD_CAPTURE_TIMING") == "1"
    private val automation = System.getenv("PD_CAPTURE_AUTOMATION") == "1"
    private val diagnostics = System.getenv("PD_CAPTURE_DIAGNOSTICS") == "1"
    private val requireShader = System.getenv("PD_CAPTURE_REQUIRE_SHADER") == "1"
    private val fps = System.getenv("PD_CAPTURE_FPS")?.toDoubleOrNull()?.takeIf { it == 0.0 || it in 1.0..240.0 } ?: 30.0
    private val interval = if (fps == 0.0) 0L else (1_000_000_000.0 / fps).toLong()
    private val pollInterval = TimeUnit.MILLISECONDS.toNanos(25)

    private var nextPoll = 0L
    private var setup: CompletableFuture<Unit>? = null
    private var scene: CompletableFuture<Unit>? = null
    private var take: Take? = null
    private var failed = false
    private var frameStart = 0L

    @SubscribeEvent
    @JvmStatic
    fun beforeFrame(event: RenderFrameEvent.Pre) {
        if (timingOnly && ParticlePerf.enabled) frameStart = System.nanoTime()
    }

    @SubscribeEvent
    @JvmStatic
    fun onFrame(event: RenderFrameEvent.Post) {
        val dir = directory ?: return
        if (failed) return
        val client = Minecraft.getInstance()
        try {
            val now = System.nanoTime()
            if (now - nextPoll >= 0L) {
                nextPoll = now + pollInterval
                poll(dir, client)
            }
            val current = take ?: return
            if (current.stopping && current.inFlight == 0) {
                current.finish()
                take = null
                if (automation) client.stop()
            } else if (timingOnly && !current.stopping && client.level != null) {
                current.markFrame(now, frameStart, client.level?.gameTime ?: -1L)
            } else if (!current.stopping && client.level != null && now >= current.nextFrame) {
                current.nextFrame = if (current.nextFrame + interval * 2 < now) now + interval else current.nextFrame + interval
                current.inFlight++
                Framebuffer.capture(client) { image ->
                    try {
                        image.use { current.write(it, now) }
                    } catch (error: Exception) {
                        fail(dir, client, error)
                    } finally {
                        current.inFlight--
                    }
                }
            }
        } catch (error: Exception) {
            fail(dir, client, error)
        }
    }

    private fun poll(dir: Path, client: Minecraft) {
        if (automation && client.level != null && client.player != null && !client.isPaused) {
            if (setup == null) {
                // Quick Play 安装 ClientLevel 时，首批区块可能还在途。此时执行 fill
                // 会让服务端布景成功，客户端却继续显示进场时的旧区块。
                val player = client.player ?: return
                val level = client.level ?: return
                if (player.tickCount < 20 || level.getEntity(player.id) !== player) return
                val center = player.chunkPosition()
                for (x in center.x - 1..center.x + 1) for (z in center.z - 1..center.z + 1) {
                    if (!level.chunkSource.hasChunk(x, z)) return
                }
                hideHud(client)
                setup = commands(dir.resolve("setup.mcfunction"), client)
            }
            if (setup?.isDone == true && !Files.exists(dir.resolve("capture.ready"))) {
                setup?.join()
                if (requireShader) {
                    check(ModList.get().isLoaded("iris")) { "Shader recording requires Iris" }
                    if (!ShaderCompat.shaderpackActive()) return
                    // IrisApi only reports whether shaders are active. Some versions also
                    // expose the selected name on Iris itself. Publish it before ready.
                    val pack = try {
                        Class.forName("net.irisshaders.iris.Iris").getMethod("getCurrentPackName").invoke(null) as? String
                    } catch (_: ReflectiveOperationException) {
                        null
                    }
                    if (!pack.isNullOrBlank()) Files.writeString(dir.resolve("capture.shaderpack"), pack)
                    logger.info("PD recording confirmed an active Iris shader pack ({})", pack ?: "name unavailable")
                }
                Files.createFile(dir.resolve("capture.ready"))
            }
            if (take != null && Files.deleteIfExists(dir.resolve("capture.scene"))) {
                scene = commands(dir.resolve("scene.mcfunction"), client)
            }
            if (scene?.isDone == true && !Files.exists(dir.resolve("capture.scene-done"))) {
                scene?.join()
                Files.createFile(dir.resolve("capture.scene-done"))
            }
        }
        if (requireShader && (take != null || Files.exists(dir.resolve("capture.start")))) {
            check(ShaderCompat.shaderpackActive()) { "Iris shader pack is no longer active" }
        }
        if (take == null && Files.deleteIfExists(dir.resolve("capture.start"))) {
            Files.deleteIfExists(dir.resolve("frames.meta"))
            take = Take(dir)
            logger.info("PD recording started at {} -> {}", if (fps == 0.0) "every rendered frame" else "$fps fps", dir)
        }
        if (take != null && Files.deleteIfExists(dir.resolve("capture.stop"))) take?.stopping = true
    }

    private fun commands(path: Path, client: Minecraft): CompletableFuture<Unit> {
        if (!Files.exists(path)) return CompletableFuture.completedFuture(Unit)
        val lines = Files.readAllLines(path).map(String::trim).filter { it.isNotEmpty() && !it.startsWith("#") }
        val server = checkNotNull(client.singleplayerServer) { "Recording commands require a singleplayer world" }
        val playerId = checkNotNull(client.player).uuid
        val completion = CompletableFuture<Unit>()
        server.execute {
            try {
                val player = checkNotNull(server.playerList.getPlayer(playerId))
                for (line in lines) {
                    // 每条命令重新取玩家位置，前一条命令可能刚传送过玩家。
                    val playerSource = player.createCommandSourceStack()
                    val messages = mutableListOf<String>()
                    val failureMessages = mutableListOf<String>()
                    var callbackSuccess = false
                    var callbackResult = 0
                    var callbackCount = 0
                    val output = object : CommandSource {
                        override fun sendSystemMessage(message: Component) {
                            messages += message.string
                            // sendFailure applies Minecraft's red style before it reaches the source.
                            if (message.style.color?.value == 0xFF5555) failureMessages += message.string
                        }
                        override fun acceptsSuccess() = true
                        override fun acceptsFailure() = true
                        override fun shouldInformAdmins() = false
                    }
                    val source = requireNotNull(server.createCommandSourceStack()).withSource(output).withEntity(player)
                        .withPosition(playerSource.position).withRotation(playerSource.rotation).withLevel(playerSource.level)
                        .withCallback(CommandResultCallback { ok, result ->
                            callbackSuccess = callbackSuccess || ok
                            callbackResult = result
                            callbackCount++
                        })
                    server.commands.performPrefixedCommand(source, line)
                    if (diagnostics) {
                        val detail = messages.joinToString(" | ").ifBlank { "no command output" }.take(1200)
                        logger.info(
                            "[PD-record] {} -> callbackSuccess={}, callbackResult={}, callbacks={}, commandFailed={}, output={}",
                            line.take(600), callbackSuccess, callbackResult, callbackCount, failureMessages.isNotEmpty(), detail
                        )
                    }
                    // Minecraft commands can report a successful boolean with a negative result
                    // (for example weather clear), so only the callback success flag is decisive.
                    if (!callbackSuccess || failureMessages.isNotEmpty()) {
                        val detail = messages.joinToString(" | ").ifBlank { "no command output" }.take(1200)
                        val error = IllegalStateException(
                            "Recording command failed in ${path.fileName}: ${line.take(600)} " +
                                "(callbackSuccess=$callbackSuccess, callbackResult=$callbackResult, " +
                                "callbacks=$callbackCount, failureMessages=${failureMessages.size}, output=$detail)"
                        )
                        logger.error("{}", error.message)
                        throw error
                    }
                }
                completion.complete(Unit)
            } catch (error: Exception) {
                completion.completeExceptionally(error)
            }
        }
        return completion
    }

    private fun hideHud(client: Minecraft) {
        val options = client.options
        val legacy = options.javaClass.fields.firstOrNull { it.name == "hideGui" }
        if (legacy != null) {
            legacy.setBoolean(options, true)
        } else {
            val hud = client.gui.javaClass.getField("hud").get(client.gui)
            if (hud.javaClass.getMethod("isHidden").invoke(hud) == false) hud.javaClass.getMethod("toggle").invoke(hud)
        }
    }

    private fun fail(dir: Path, client: Minecraft, error: Exception) {
        if (failed) return
        failed = true
        logger.error("PD recording failed", error)
        runCatching { take?.close() }
        runCatching {
            val details = StringWriter()
            error.printStackTrace(PrintWriter(details))
            Files.writeString(dir.resolve("capture.error"), details.toString())
        }
        if (automation) client.stop()
    }

    private class Take(private val dir: Path) : AutoCloseable {
        private val index: BufferedWriter = Files.newBufferedWriter(dir.resolve("frames.index"))
        private val stages = if (timingOnly && ParticlePerf.enabled) StageIndex(dir) else null
        private val raw: FileChannel = try {
            FileChannel.open(dir.resolve("frames.raw"), StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                StandardOpenOption.TRUNCATE_EXISTING)
        } catch (error: Exception) {
            index.close()
            throw error
        }
        var nextFrame = System.nanoTime()
        var stopping = false
        var inFlight = 0
        private var frames = 0
        private var first = 0L
        private var last = 0L
        private var width = 0
        private var height = 0

        fun write(image: NativeImage, stamp: Long) {
            if (failed) return
            if (frames == 0) {
                width = image.width
                height = image.height
            }
            check(image.width == width && image.height == height && (frames == 0 || stamp > last)) {
                "Recording frame size or order changed"
            }
            val pixels = Framebuffer.pixels(image)
            check(pixels.remaining().toLong() == width.toLong() * height * 4L) { "Invalid RGBA frame size" }
            while (pixels.hasRemaining()) raw.write(pixels)
            markFrame(stamp)
        }

        fun markFrame(stamp: Long, started: Long = stamp, gameTick: Long = -1L) {
            if (frames == 0) first = stamp
            last = stamp
            stages?.frame(stamp - first, (stamp - started).coerceAtLeast(0L), gameTick)
            index.write("${++frames} ${stamp - first} $width $height\n")
            if (frames == 1 && automation) Files.createFile(dir.resolve("capture.active"))
        }

        fun finish() {
            close()
            val metadata = dir.resolve("frames.meta.next")
            Files.writeString(metadata, "width=$width\nheight=$height\nformat=${if (timingOnly) "timing" else "rgba"}\nframes=$frames\n" +
                "firstNanos=$first\nlastNanos=$last\nfps=$fps\n")
            Files.move(metadata, dir.resolve("frames.meta"), StandardCopyOption.ATOMIC_MOVE)
            logger.info("PD recording stopped: {} frames", frames)
        }

        override fun close() {
            try {
                index.close()
            } finally {
                try { raw.close() } finally { stages?.close() }
            }
        }
    }

    private class StageIndex(dir: Path) : AutoCloseable {
        private val stream = java.io.DataOutputStream(Files.newOutputStream(dir.resolve("stages.bin")).buffered(65536))
        private val stages = LongArray(ParticlePerf.names.size)
        private val allocation = java.lang.management.ManagementFactory.getThreadMXBean() as? com.sun.management.ThreadMXBean
        private val threadId = Thread.currentThread().id
        private var lastBytes = bytes()

        init {
            Files.writeString(dir.resolve("stages.names"),
                (listOf("stamp", "allocated", "draws", "render_event", "game_tick") + ParticlePerf.names).joinToString(" "))
            ParticlePerf.attach()
        }

        private fun bytes() = allocation?.getThreadAllocatedBytes(threadId) ?: -1L

        fun frame(stamp: Long, renderEventTime: Long, gameTick: Long) {
            val current = bytes()
            ParticlePerf.drain(stages)
            stream.writeLong(stamp)
            stream.writeLong(if (current >= 0L && lastBytes >= 0L) current - lastBytes else -1L)
            stream.writeLong(ParticlePerf.drainDraws())
            stream.writeLong(renderEventTime)
            stream.writeLong(gameTick)
            for (stage in stages) stream.writeLong(stage)
            lastBytes = current
        }

        override fun close() = stream.close()
    }

    private object Framebuffer {
        private val screenshots = Class.forName("net.minecraft.client.Screenshot").methods
            .filter { it.name == "takeScreenshot" }
        private val asynchronous = screenshots.firstOrNull { it.parameterTypes.lastOrNull() == Consumer::class.java && it.parameterCount == 2 }
        private val synchronous = screenshots.firstOrNull { it.parameterCount == 1 }
        private val legacyTarget = Minecraft::class.java.methods.firstOrNull { it.name == "getMainRenderTarget" }
        private val bytes = NativeImage::class.java.methods.firstOrNull { it.name == "getPixelBytes" }
        private val packed = NativeImage::class.java.methods.firstOrNull { it.name in setOf("getPixelsABGR", "getPixelsRGBA") }

        fun capture(client: Minecraft, save: Consumer<NativeImage>) {
            val target = if (legacyTarget != null) legacyTarget.invoke(client) else {
                val renderer = Minecraft::class.java.getField("gameRenderer").get(client)
                renderer.javaClass.getMethod("mainRenderTarget").invoke(renderer)
            }
            if (asynchronous != null) asynchronous.invoke(null, target, save)
            else save.accept(checkNotNull(synchronous).invoke(null, target) as NativeImage)
        }

        fun pixels(image: NativeImage): ByteBuffer {
            if (bytes != null) return (bytes.invoke(image) as ByteBuffer).duplicate()
            val pixels = checkNotNull(packed).invoke(image) as IntArray
            val output = ByteBuffer.allocate(pixels.size * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            output.asIntBuffer().put(pixels)
            return output
        }
    }
}
