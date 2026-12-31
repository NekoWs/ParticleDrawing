package work.nekow.particledrawing.core.network

import net.minecraft.network.Connection
import net.minecraft.network.FriendlyByteBuf
import net.minecraft.server.level.ServerPlayer

internal fun <T : CustomPacketPayload> payloadType(path: String) =
    PayloadType<T>(work.nekow.particledrawing.platform.minecraftId("particledrawing", path))

internal interface PayloadContext {
    val connection: Connection
    val player: ServerPlayer? get() = null
    fun enqueueWork(work: () -> Unit)
    fun reply(payload: CustomPacketPayload): Unit = error("Replies require a configuration context")
    fun finishConfiguration(): Unit = error("Only server configuration has a completion task")
}

internal interface PayloadRegistry {
    fun <T : CustomPacketPayload> playToClient(type: PayloadType<T>, codec: StreamCodec<in FriendlyByteBuf, T>, handler: (T, PayloadContext) -> Unit)
    fun <T : CustomPacketPayload> playToServer(type: PayloadType<T>, codec: StreamCodec<in FriendlyByteBuf, T>, handler: (T, PayloadContext) -> Unit)
    fun <T : CustomPacketPayload> configurationToClient(type: PayloadType<T>, codec: StreamCodec<in FriendlyByteBuf, T>, handler: (T, PayloadContext) -> Unit)
    fun <T : CustomPacketPayload> configurationToServer(type: PayloadType<T>, codec: StreamCodec<in FriendlyByteBuf, T>, handler: (T, PayloadContext) -> Unit)
}

/** 各加载器共用载荷集合、编解码器和运行时处理器。 */
internal object NetworkHandler {
    // SimpleChannel 的方向内编号按注册顺序生成。变更顺序、载荷或解码边界导致旧端无法读取时提升版本号。
    const val PROTOCOL = "71"

    fun register(registrar: PayloadRegistry) {
        registrar.playToClient(ParticleKeyframesPayload.TYPE, ParticleKeyframesPayload.CODEC) { payload, context ->
            context.enqueueWork { work.nekow.particledrawing.core.client.ClientParticleKeyframes.receive(payload) }
        }

        registrar.playToClient(ParticleFieldSnapshot.TYPE, ParticleFieldSnapshot.CODEC) { payload, context ->
            context.enqueueWork { work.nekow.particledrawing.core.client.ClientParticleFields.replace(payload.fields) }
        }
        registrar.playToClient(ParticleRecipePayload.TYPE, ParticleRecipePayload.STREAM_CODEC, ClientPayloadHandler::handleRecipe)
        registrar.playToClient(ParticleRecipeImpulsePayload.TYPE, ParticleRecipeImpulsePayload.CODEC) { payload, context ->
            context.enqueueWork { work.nekow.particledrawing.core.client.ClientParticleSources.impulse(payload) }
        }
        registrar.playToClient(ParticleRecipeStatePayload.TYPE, ParticleRecipeStatePayload.CODEC, ClientPayloadHandler::handleRecipeState)

        registrar.playToClient(ParticleSpawnPayload.TYPE, ParticleSpawnPayload.STREAM_CODEC, ClientPayloadHandler::handleSpawn)
        registrar.playToClient(ParticleSpawnBatchPayload.TYPE, ParticleSpawnBatchPayload.STREAM_CODEC, ClientPayloadHandler::handleSpawnBatch)
        registrar.playToClient(ParticleUpdatePayload.TYPE, ParticleUpdatePayload.STREAM_CODEC, ClientPayloadHandler::handleUpdate)
        registrar.playToClient(ParticleDestroyPayload.TYPE, ParticleDestroyPayload.STREAM_CODEC, ClientPayloadHandler::handleDestroy)
        registrar.playToClient(ParticleExitWatchPayload.TYPE, ParticleExitWatchPayload.STREAM_CODEC, ClientPayloadHandler::handleExitWatch)
        registrar.playToClient(AnimationProgramPayload.TYPE, AnimationProgramPayload.STREAM_CODEC, ClientPayloadHandler::handleProgram)
        registrar.playToClient(AnimationProgramAppendPayload.TYPE, AnimationProgramAppendPayload.STREAM_CODEC, ClientPayloadHandler::handleProgramAppend)
        registrar.playToClient(SetProgramVarPayload.TYPE, SetProgramVarPayload.STREAM_CODEC, ClientPayloadHandler::handleSetProgramVar)
        registrar.playToClient(SetProgramVarEasePayload.TYPE, SetProgramVarEasePayload.STREAM_CODEC, ClientPayloadHandler::handleSetProgramVarEase)
        registrar.playToClient(ProgramAnchorPayload.TYPE, ProgramAnchorPayload.STREAM_CODEC, ClientPayloadHandler::handleProgramAnchor)
        registrar.playToClient(StopAnimationProgramPayload.TYPE, StopAnimationProgramPayload.STREAM_CODEC, ClientPayloadHandler::handleStopProgram)
        registrar.playToClient(ParticleVelocityPayload.TYPE, ParticleVelocityPayload.STREAM_CODEC, ClientPayloadHandler::handleVelocity)
        registrar.playToClient(ParticleVelocityBatchPayload.TYPE, ParticleVelocityBatchPayload.STREAM_CODEC, ClientPayloadHandler::handleVelocityBatch)
        registrar.playToClient(ParticleForcePayload.TYPE, ParticleForcePayload.STREAM_CODEC, ClientPayloadHandler::handleForce)
        registrar.playToClient(ParticleForceBatchPayload.TYPE, ParticleForceBatchPayload.STREAM_CODEC, ClientPayloadHandler::handleForceBatch)
        registrar.playToClient(ParticleTrackPayload.TYPE, ParticleTrackPayload.STREAM_CODEC, ClientPayloadHandler::handleTrack)
        registrar.playToClient(ParticleTrackBatchPayload.TYPE, ParticleTrackBatchPayload.STREAM_CODEC, ClientPayloadHandler::handleTrackBatch)
        registrar.playToClient(ParticleAttachPayload.TYPE, ParticleAttachPayload.STREAM_CODEC, ClientPayloadHandler::handleAttach)
        registrar.playToClient(ParticleRotationPayload.TYPE, ParticleRotationPayload.STREAM_CODEC, ClientPayloadHandler::handleRotation)
        registrar.playToClient(ParticleTranslatePayload.TYPE, ParticleTranslatePayload.STREAM_CODEC, ClientPayloadHandler::handleTranslate)
        registrar.playToClient(ParticleSetPositionPayload.TYPE, ParticleSetPositionPayload.STREAM_CODEC, ClientPayloadHandler::handleSetPosition)
        registrar.playToClient(ParticleLightLevelPayload.TYPE, ParticleLightLevelPayload.STREAM_CODEC, ClientPayloadHandler::handleLightLevel)
        registrar.playToClient(ParticleLightIntensityPayload.TYPE, ParticleLightIntensityPayload.STREAM_CODEC, ClientPayloadHandler::handleLightIntensity)
        registrar.playToClient(ParticleLightShapePayload.TYPE, ParticleLightShapePayload.STREAM_CODEC, ClientPayloadHandler::handleLightShape)
        registrar.playToClient(CameraPosePayload.TYPE, CameraPosePayload.STREAM_CODEC, ClientPayloadHandler::handleCameraPose)
        registrar.playToClient(ParticleTexturePayload.TYPE, ParticleTexturePayload.STREAM_CODEC, ClientPayloadHandler::handleTexture)
        registrar.playToClient(PlayAnimationPayload.TYPE, PlayAnimationPayload.STREAM_CODEC, ClientPayloadHandler::handlePlayAnimation)
        registrar.playToClient(PlayAnimationDataPayload.TYPE, PlayAnimationDataPayload.STREAM_CODEC, ClientPayloadHandler::handlePlayAnimationData)
        registrar.playToClient(VariableUpdatePayload.TYPE, VariableUpdatePayload.STREAM_CODEC, ClientPayloadHandler::handleVariableUpdate)
        registrar.playToClient(StopAnimationPayload.TYPE, StopAnimationPayload.STREAM_CODEC, ClientPayloadHandler::handleStopAnimation)

        // 特效 API：按 key 播放 + 可移动锚点 + 播放时钟 + 资源按需下发
        registrar.playToClient(PlayEffectPayload.TYPE, PlayEffectPayload.STREAM_CODEC, ClientPayloadHandler::handlePlayEffect)
        registrar.playToClient(AnchorUpdateBatchPayload.TYPE, AnchorUpdateBatchPayload.STREAM_CODEC, ClientPayloadHandler::handleAnchorUpdates)
        registrar.playToClient(ClockSyncPayload.TYPE, ClockSyncPayload.STREAM_CODEC, ClientPayloadHandler::handleClockSync)
        registrar.playToClient(EffectDataPayload.TYPE, EffectDataPayload.STREAM_CODEC, ClientPayloadHandler::handleEffectData)
        registrar.playToServer(EffectRequestPayload.TYPE, EffectRequestPayload.STREAM_CODEC, ServerPayloadHandler::handleEffectRequest)
        // 编排动画的完成信号（客户端 → 服务端）：销毁与「视觉真正到零」对齐
        registrar.playToServer(ProgramCompletePayload.TYPE, ProgramCompletePayload.STREAM_CODEC, ServerPayloadHandler::handleProgramComplete)
        registrar.playToServer(ParticleExitCompletePayload.TYPE, ParticleExitCompletePayload.STREAM_CODEC, ServerPayloadHandler::handleExitComplete)

        // 运行时发射器：声明一次 + 变更时更新（发射在客户端逐渲染帧发生）
        registrar.playToClient(EmitterSpawnPayload.TYPE, EmitterSpawnPayload.STREAM_CODEC, ClientPayloadHandler::handleEmitterSpawn)
        registrar.playToClient(EmitterUpdatePayload.TYPE, EmitterUpdatePayload.STREAM_CODEC, ClientPayloadHandler::handleEmitterUpdate)
        registrar.playToClient(EmitterStopPayload.TYPE, EmitterStopPayload.STREAM_CODEC, ClientPayloadHandler::handleEmitterStop)

        registrar.playToClient(ParticleRegionPayload.TYPE, ParticleRegionPayload.CODEC) { payload, context ->
            context.enqueueWork { work.nekow.particledrawing.core.client.ClientParticleSources.region(payload) }
        }

        registrar.playToClient(ParticleExitChannelsPayload.TYPE, ParticleExitChannelsPayload.CODEC) { payload, context ->
            context.enqueueWork {
                work.nekow.particledrawing.core.client.ClientParticleEngine.instance()?.handleExitChannels(payload)
            }
        }

        // 动画文件同步（配置阶段）：客户端请求 → 服务器下发文件块 → 完成信号
        registrar.configurationToServer(AnimationSyncRequestPayload.TYPE, AnimationSyncRequestPayload.STREAM_CODEC, ServerPayloadHandler::handleSyncRequest)
        registrar.configurationToClient(AnimationSyncBeginPayload.TYPE, AnimationSyncBeginPayload.STREAM_CODEC, ClientPayloadHandler::handleSyncBegin)
        registrar.configurationToClient(AnimationSyncFilePayload.TYPE, AnimationSyncFilePayload.STREAM_CODEC, ClientPayloadHandler::handleSyncFile)
        registrar.configurationToClient(AnimationSyncDonePayload.TYPE, AnimationSyncDonePayload.STREAM_CODEC, ClientPayloadHandler::handleSyncDone)
    }
}
