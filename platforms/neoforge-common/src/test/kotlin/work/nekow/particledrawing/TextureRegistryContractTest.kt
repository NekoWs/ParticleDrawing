package work.nekow.particledrawing

import work.nekow.particledrawing.core.TextureRegistry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 贴图登记表的 id 段保护、冲突拒绝与同名声明的别名语义。 */
class TextureRegistryContractTest {
    @Test
    fun `内置 id 段不能被 declare 覆盖`() {
        val builtin = TextureRegistry.byId(1)
        assertNotNull(builtin)
        assertNull(TextureRegistry.declare(1, "bad:reserved"))
        assertSame(builtin, TextureRegistry.byId(1), "内置 id 映射必须保持不变")
    }

    @Test
    fun `同一 id 映射到不同名字时拒绝覆盖`() {
        val id = 900_001
        val first = TextureRegistry.declare(id, "test:first")
        assertNotNull(first)
        assertNull(TextureRegistry.declare(id, "test:second"))
        assertEquals("test:first", TextureRegistry.nameOf(id))
        assertSame(first, TextureRegistry.byId(id))
    }

    @Test
    fun `同一名字的不同 id 视为别名并指向同一 Entry`() {
        val name = "test:alias"
        val a = TextureRegistry.declare(900_002, name)
        val b = TextureRegistry.declare(900_003, name)
        assertNotNull(a)
        assertNotNull(b)
        assertSame(a, b)
        assertSame(a, TextureRegistry.byId(900_002))
        assertSame(a, TextureRegistry.byId(900_003))
    }

    @Test
    fun `本地 register 分配 id 时跳过已经声明的远端 id`() {
        val declaredId = 900_004
        assertNotNull(TextureRegistry.declare(declaredId, "test:remote"))
        val entry = assertNotNull(TextureRegistry.register("test:local-${System.nanoTime()}", byteArrayOf(1, 2, 3)))
        assertTrue(entry.id >= 100, "用户 id 从 100 起")
        assertTrue(entry.id != declaredId, "不能覆盖已声明的远端 id")
        assertNull(TextureRegistry.byId(entry.id)?.let { if (it.name == "test:remote") it else null })
    }
}
