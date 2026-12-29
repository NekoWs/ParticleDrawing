package work.nekow.particledrawing.platform

import net.minecraft.resources.Identifier

internal fun minecraftId(namespace: String, path: String): Identifier = Identifier.fromNamespaceAndPath(namespace, path)
internal fun minecraftId(value: String): Identifier = Identifier.parse(value)
