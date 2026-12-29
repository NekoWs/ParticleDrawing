package work.nekow.particledrawing.command.help

import net.minecraft.network.chat.ClickEvent
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.HoverEvent

internal object HelpEvents {
    fun click(kind: HelpClick, value: String): ClickEvent = when (kind) {
        HelpClick.RUN -> ClickEvent.RunCommand(value)
        HelpClick.SUGGEST -> ClickEvent.SuggestCommand(value)
    }

    fun hover(text: Component): HoverEvent = HoverEvent.ShowText(text)
}
