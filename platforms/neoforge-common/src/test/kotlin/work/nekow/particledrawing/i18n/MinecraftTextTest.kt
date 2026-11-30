package work.nekow.particledrawing.i18n

import net.minecraft.locale.Language
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.FormattedText
import net.minecraft.network.chat.contents.TranslatableContents
import net.minecraft.util.FormattedCharSequence
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs

class MinecraftTextTest {
    @Test
    fun repliesFollowTheReceivingLanguage() {
        val group = translation("command.v2.draw", "cube", 12, "").component()
        assertEquals("cube", assertIs<TranslatableContents>(group.contents).args[0])
        val error = LocalizedArgumentException(
            translation("error.command.identifier", translation("field.variable_name"), "3x"),
        )
        val failure = error.failureComponent("error.command.particle_parameters")
        val contents = assertIs<TranslatableContents>(failure.contents)
        assertEquals("particledrawing.error.command.identifier", contents.key)
        assertIs<TranslatableContents>(assertIs<Component>(contents.args[0]).contents)

        val original = Language.getInstance()
        try {
            Language.inject(language("en_us"))
            assertEquals("Drew cube · 12 particles", group.string)
            assertEquals("Invalid variable name: 3x", failure.string)
            Language.inject(language("zh_cn"))
            assertEquals("已绘制 cube · 12 个粒子", group.string)
            assertEquals("变量名无效：3x", failure.string)
            Language.inject(language())
            assertEquals("Drew cube · 12 particles", group.string)
        } finally {
            Language.inject(original)
        }
    }

    @Test
    fun unlocalizedDetailsStayOutOfPlayerText() {
        val failure = RuntimeException("English internals").failureComponent("error.command.v2.failed")
        assertFalse(failure.string.contains("English internals"))
    }

    private fun language(locale: String? = null): Language {
        val entries = mutableMapOf<String, String>()
        if (locale != null) {
            checkNotNull(javaClass.getResourceAsStream("/assets/particledrawing/lang/$locale.json"))
                .use { Language.loadFromJson(it, entries::put) }
        }
        return object : Language() {
            override fun getOrDefault(key: String, fallback: String): String = entries[key] ?: fallback
            override fun has(key: String): Boolean = key in entries
            override fun isDefaultRightToLeft(): Boolean = false
            override fun getVisualOrder(text: FormattedText): FormattedCharSequence = FormattedCharSequence.EMPTY
        }
    }
}
