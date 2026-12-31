package work.nekow.particledrawing.clienttest

import net.minecraft.client.Minecraft
import org.apache.logging.log4j.LogManager
import work.nekow.particledrawing.core.client.ClientParticleEngine
import work.nekow.particledrawing.core.network.ProgramCompletePayload
import work.nekow.particledrawing.platform.LoaderPlatform
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.UUID

/** 专服保持运行，两个客户端进程用同一测试目录核对补发的成员身份。 */
internal object DedicatedSyncSmoke {
    private val file = Path.of("pd-sync-ids.txt")
    private val logger = LogManager.getLogger("ParticleDrawing")
    private var started = false
    private var deleting = false

    fun tick(rejoin: Boolean): Boolean {
        val mc = Minecraft.getInstance()
        val player = mc.player ?: return false
        if (mc.level?.getEntity(player.id) !== player || player.tickCount < 25) return false
        val engine = checkNotNull(ClientParticleEngine.instance())
        check(LoaderPlatform.currentServer == null && LoaderPlatform.canSendToServer(ProgramCompletePayload(UUID(0, 0))))
        val count = engine.activeCount()
        if (!started) {
            started = true
            if (!rejoin) {
                check(count == 0 && Files.notExists(file)) { "Use a clean server and client profile" }
                logger.info("[PD-CLIENT-SELFTEST] READY FOR SYNC")
                return false
            }
            check(Files.isRegularFile(file)) { "Run sync with this profile first" }
        }
        if (deleting) return count == 0
        check(count <= 32) { "Unexpected particle count: $count" }
        if (count < 32) return false
        val ids = sortedSetOf<String>()
        engine.forEachParticleSample(1f) { ids.add(it.id.toString()) }
        check(ids.size == 32)
        if (!rejoin) {
            Files.write(file, ids, StandardOpenOption.CREATE_NEW)
            return true
        }
        check(ids.toList() == Files.readAllLines(file)) { "Replayed member IDs changed" }
        deleting = true
        logger.info("[PD-CLIENT-SELFTEST] READY FOR DELETE")
        return false
    }
}
