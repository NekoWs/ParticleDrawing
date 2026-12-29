package work.nekow.particledrawing.command.help

import net.minecraft.network.chat.ClickEvent
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.HoverEvent

internal object HelpEvents {
    fun click(kind: HelpClick, value: String): ClickEvent = ClickEvent(
        when (kind) {
            HelpClick.RUN -> ClickEvent.Action.RUN_COMMAND
            HelpClick.SUGGEST -> ClickEvent.Action.SUGGEST_COMMAND
        },
        value,
    )

    fun hover(text: Component) = HoverEvent(HoverEvent.Action.SHOW_TEXT, text)
}
