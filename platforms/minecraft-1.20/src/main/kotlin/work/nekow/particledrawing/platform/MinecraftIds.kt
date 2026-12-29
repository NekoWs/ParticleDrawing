package work.nekow.particledrawing.platform

import net.minecraft.resources.Identifier

internal fun minecraftId(namespace: String, path: String) = Identifier(namespace, path)
internal fun minecraftId(value: String) = Identifier(value)
