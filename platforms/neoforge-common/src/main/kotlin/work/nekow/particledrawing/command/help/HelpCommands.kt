package work.nekow.particledrawing.command.help

import work.nekow.particledrawing.command.v2.ParticleCommandsV2

/**
 * 帮助里的一条命令：单独一页，参数逐条解释。
 *
 * `id` 同时用作页面地址与语言键后缀；`usage` 是纯命令文本，点击可填进聊天框；
 * 参数名为展示文本（如 `<名称>`），效果说明与标题、简介一起放在语言文件里。
 */
internal data class HelpParam(val name: String, val effectKey: String)

internal data class HelpExample(val noteKey: String, val command: String)

internal data class HelpExampleGroup(val titleKey: String, val entries: List<HelpExample>)

internal data class HelpCommand(
    val id: String,
    val topic: String,
    val usage: String,
    val params: List<HelpParam> = emptyList(),
) {
    val titleKey: String get() = "command.help.cmd.$id.title"
    val summaryKey: String get() = "command.help.cmd.$id.summary"
    val topicTitleKey: String get() = "command.help.$topic.title"
}

internal object HelpCommands {
    private fun command(id: String, topic: String, usage: String, vararg params: HelpParam) =
        HelpCommand(id, topic, usage, params.toList())

    private val particleHelp = mapOf(
        "draw" to ("particle" to listOf(
            HelpParam("<shape>", "command.help.cmd.draw.p1"),
            HelpParam("as", "command.help.cmd.draw.p2"),
            HelpParam("also", "command.help.cmd.draw.p3"),
            HelpParam("then", "command.help.cmd.draw.p4"),
            HelpParam("stagger", "command.help.cmd.draw.stagger"),
            HelpParam("look emission 1.6 bloom auto", "command.help.cmd.draw.bloom"),
            HelpParam("enter", "command.help.cmd.draw.enter"),
            HelpParam("edges", "command.help.cmd.draw.edges"),
            HelpParam("curve / path", "command.help.cmd.draw.curve_path"),
            HelpParam("formula", "command.help.formula_functions"),
        )),
        "compose" to ("particle" to listOf(
            HelpParam("repeat / along path", "command.help.cmd.compose.p1"),
            HelpParam("draw / look", "command.help.cmd.compose.p2"),
            HelpParam("formula", "command.help.formula_functions"),
            HelpParam("look { emission 2; bloom custom }", "command.help.cmd.compose.material"),
        )),
        "emitter" to ("emitter" to listOf(
            HelpParam("at", "command.help.cmd.emitter.p1"),
            HelpParam("sample", "command.help.cmd.emitter.p2"),
            HelpParam("spawn", "command.help.cmd.emitter.p3"),
            HelpParam("move", "command.help.cmd.emitter.p4"),
            HelpParam("let / both", "command.help.cmd.emitter.assignments"),
            HelpParam("formula", "command.help.formula_functions"),
            HelpParam("look", "command.help.cmd.emitter.p5"),
            HelpParam("with on contact", "command.help.cmd.emitter.contact"),
            HelpParam("list / inspect / edit / apply / remove_selected", "command.help.cmd.emitter.operations"),
            HelpParam("motion", "command.help.cmd.emitter.motion"),
            HelpParam("impulse", "command.help.cmd.emitter.impulse"),
        )),
        "template" to ("emitter" to listOf(
            HelpParam("from emitter", "command.help.cmd.template.p1"),
        )),
        "use" to ("emitter" to listOf(
            HelpParam("as", "command.help.cmd.use.p1"),
            HelpParam("without", "command.help.cmd.use.p2"),
        )),
        "start" to ("emitter" to listOf(
            HelpParam("instanced", "command.help.cmd.start.p1"),
            HelpParam("synced", "command.help.cmd.start.p2"),
        )),
        "burst" to ("emitter" to listOf(
            HelpParam("gpu", "command.help.cmd.burst.p1"),
        )),
        "bind" to ("emitter" to listOf()),
        "unbind" to ("emitter" to listOf()),
        "stop" to ("emitter" to listOf()),
        "clear" to ("particle" to listOf(
            HelpParam("emitter", "command.help.cmd.clear.p1"),
            HelpParam("group", "command.help.cmd.clear.p2"),
        )),
        "delete" to ("particle" to listOf(
            HelpParam("emitter", "command.help.cmd.delete.p1"),
            HelpParam("group", "command.help.cmd.delete.p2"),
            HelpParam("template", "command.help.cmd.delete.p3"),
        )),
        "group" to ("particle" to listOf(
            HelpParam("list / status", "command.help.cmd.group.p1"),
            HelpParam("create / reset / append", "command.help.cmd.group.p2"),
            HelpParam("program / morph", "command.help.cmd.group.p3"),
        )),
        "pointset" to ("particle" to listOf(
            HelpParam("define", "command.help.cmd.pointset.p1"),
            HelpParam("list", "command.help.cmd.pointset.p2"),
            HelpParam("inspect", "command.help.cmd.pointset.p3"),
            HelpParam("delete", "command.help.cmd.pointset.p4"),
        )),
        "program" to ("particle" to listOf(
            HelpParam("define", "command.help.cmd.program.p1"),
            HelpParam("list", "command.help.cmd.program.p2"),
            HelpParam("inspect", "command.help.cmd.program.p3"),
            HelpParam("delete", "command.help.cmd.program.p4"),
        )),
    )

    private val entries = ParticleCommandsV2.usages.map { (id, usage) ->
        val (topic, params) = particleHelp.getValue(id)
        HelpCommand(id, topic, "/pdraw particle $usage", params)
    } + listOf(
        command(
            "animation.list", "animation",
            "/pdraw animation list",
        ),
        command(
            "animation.play", "animation",
            "/pdraw animation play <name> [pos]",
            HelpParam("<name>", "command.help.cmd.animation.play.p1"),
            HelpParam("[pos]", "command.help.cmd.animation.play.p2"),
        ),
        command(
            "animation.stop", "animation",
            "/pdraw animation stop",
        ),
        command(
            "camera.pos", "camera",
            "/pdraw camera pos <x> <y> <z> <yaw> <pitch> [fov] [smooth]",
            HelpParam("<x> <y> <z>", "command.help.cmd.camera.pos.p1"),
            HelpParam("<yaw> <pitch>", "command.help.cmd.camera.pos.p2"),
            HelpParam("[fov]", "command.help.cmd.camera.pos.p3"),
            HelpParam("[smooth]", "command.help.cmd.camera.pos.p4"),
        ),
        command(
            "camera.look", "camera",
            "/pdraw camera look <x> <y> <z> <target x> <target y> <target z> [fov] [smooth]",
            HelpParam("<x> <y> <z>", "command.help.cmd.camera.look.p1"),
            HelpParam("<target>", "command.help.cmd.camera.look.p2"),
            HelpParam("[fov] [smooth]", "command.help.cmd.camera.look.p3"),
        ),
        command(
            "camera.stop", "camera",
            "/pdraw camera stop",
        ),
        command(
            "texture.reload", "texture",
            "/pdraw texture reload",
        ),
        command(
            "light.probe", "light",
            "/pdraw light",
        ),
        command(
            "animation.keyframes.play", "animation",
            "/pdraw animation keyframes play <asset>",
            HelpParam("<asset>", "command.help.cmd.animation.keyframes.play.p1"),
        ),
        command(
            "animation.keyframes.stop", "animation",
            "/pdraw animation keyframes stop",
        ),
        command(
            "animation.camera", "animation",
            "/pdraw animation camera <name> | /pdraw animation camera stop",
            HelpParam("<name>", "command.help.cmd.animation.camera.p1"),
        ),
        command(
            "animation.debug", "animation",
            "/pdraw animation debug",
        ),
        command(
            "animation.var", "animation",
            "/pdraw animation var <name> <value>",
            HelpParam("<name> <value>", "command.help.cmd.animation.var.p1"),
        ),
        command(
            "runtime", "runtime",
            "/pdraw runtime <instance|definition|instantiate|query|sample|event|guard|visibility|lod|budget|metrics|snapshot> ...",
        ),
        command(
            "field", "field",
            "/pdraw particle field <wind|attract|vortex|turbulence> <id> <radius> <strength> [direction] [falloff <exponent>] [seed <int>]",
        ),
    )

    val commands: List<HelpCommand> = entries

    private val byId = entries.associateBy(HelpCommand::id)

    fun get(id: String): HelpCommand? = byId[id.lowercase()]

    fun ofTopic(topic: String): List<HelpCommand> = entries.filter { it.topic == topic }

    fun ids(): List<String> = entries.map(HelpCommand::id)

    val firstDrawing = listOf(
        HelpExample("command.help.quickstart.circle", "/pdraw draw circle"),
        HelpExample("command.help.quickstart.customize", "/pdraw draw circle radius 2 look color gold life 200"),
    )

    val exampleGroups: List<HelpExampleGroup> = listOf(
        HelpExampleGroup(
            "command.help.examples.section.instant",
            listOf(
                HelpExample("command.help.examples.sin",
                    "pdraw particle draw sin at ~ ~1 ~ width 8 height 1 cycles 1 count 32 life 100"),
                HelpExample("command.help.examples.cube",
                    "pdraw particle draw cuboid at ~ ~1.5 ~ size 2 density 7 edges life 200"),
            ),
        ),
        HelpExampleGroup(
            "command.help.examples.section.follow",
            listOf(
                HelpExample("command.help.examples.follow_ring",
                    "pdraw particle draw circle as ex_ring at ~ ~1 ~ radius 3 count 64 then spin 1 1 0 2"),
                HelpExample("command.help.examples.follow_step",
                    "pdraw particle emitter ex_emitter at ~ ~1 ~ move vec3(0,0.04,0) life 20 rate 1 start"),
            ),
        ),
        HelpExampleGroup(
            "command.help.examples.section.morph",
            listOf(
                HelpExample("command.help.examples.morph_text",
                    "pdraw particle draw text as ex_word at ~ ~2 ~ text \"HI\" size 2 count 64 look color gold " +
                        "then delay 10 then morph target text \"OK\" size 2 ticks 20 space local"),
            ),
        ),
        HelpExampleGroup(
            "command.help.examples.section.program",
            listOf(
                HelpExample(
                    "command.help.examples.program_def",
                    "pdraw particle program define ex_wave with rx 5 then delay {rx} then morph target text \"W\" size 2 ticks 20",
                ),
            ),
        ),
        HelpExampleGroup(
            "command.help.examples.section.cleanup",
            listOf(
                HelpExample("command.help.examples.cleanup_emitter", "pdraw particle delete emitter ex_emitter"),
                HelpExample("command.help.examples.cleanup_group", "pdraw particle delete group ex_ring"),
            ),
        ),
    )
}
