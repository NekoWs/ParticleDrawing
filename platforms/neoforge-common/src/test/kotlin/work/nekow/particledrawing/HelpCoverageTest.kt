package work.nekow.particledrawing

import work.nekow.particledrawing.command.help.HelpBook
import work.nekow.particledrawing.command.help.HelpCommands
import work.nekow.particledrawing.i18n.translation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 帮助目录、命令页与语言文件必须同步：新增命令/参数却漏翻时在 CI 直接失败，而不是让玩家看到键名。
 */
class HelpCoverageTest {
    @Test
    fun `每个帮助主题都有标题与简介`() {
        for (topic in HelpBook.topicIds()) {
            assertTrue(hasKey("command.help.$topic.title"), "missing command.help.$topic.title")
            assertTrue(hasKey("command.help.$topic.summary"), "missing command.help.$topic.summary")
        }
    }

    @Test
    fun `每条帮助命令都有标题简介与参数说明且 id 唯一`() {
        val ids = HelpCommands.commands.map { it.id }
        assertEquals(ids.size, ids.toSet().size, "duplicate help command id")
        for (command in HelpCommands.commands) {
            assertTrue(command.usage.startsWith("/pdraw "), "usage must start with /pdraw: ${command.id}")
            assertTrue(hasKey(command.titleKey), "missing ${command.titleKey}")
            assertTrue(hasKey(command.summaryKey), "missing ${command.summaryKey}")
            for (param in command.params) {
                assertTrue(hasKey(param.effectKey), "missing ${param.effectKey} (${command.id})")
            }
        }
    }

    @Test
    fun `帮助主题覆盖所有已注册帮助命令`() {
        val topics = HelpBook.topicIds().toSet()
        for (command in HelpCommands.commands) {
            assertTrue(command.topic in topics, "command ${command.id} has unknown topic ${command.topic}")
        }
        for (topic in topics - "examples") {
            assertTrue(HelpCommands.ofTopic(topic).isNotEmpty(), "topic $topic has no help command")
        }
    }

    private fun hasKey(key: String): Boolean = translation(key).englishTemplate() != "particledrawing.$key"
}
