package work.nekow.particledrawing.mixin;

import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.suggestion.Suggestion;
import com.mojang.brigadier.suggestion.Suggestions;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.CommandSuggestions;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.commands.SuggestionBox;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import work.nekow.particledrawing.core.client.ClientCommandSuggestions;

import java.util.List;
import java.util.concurrent.CompletableFuture;

@Mixin(CommandSuggestions.class)
public abstract class CommandSuggestionsMixin {
    @Shadow @Final private EditBox input;
    @Shadow @Final private Screen screen;
    @Shadow @Final private Font font;
    @Shadow @Final private boolean anchorToBottom;
    @Shadow @Final private List<FormattedCharSequence> commandUsage;
    @Shadow private int commandUsagePosition;
    @Shadow private int commandUsageWidth;
    @Shadow private boolean keepSuggestions;
    @Shadow private SuggestionBox.Result currentParse;
    @Shadow private CompletableFuture<Suggestions> pendingSuggestions;
    @Unique private boolean particledrawing$refreshColors;
    @Unique private SuggestionBox.Result particledrawing$previewAfterSuggestions;
    @Unique private static final FormattedCharSequence particledrawing$handledUsage = sink -> true;

    @Inject(method = "updateCommandInfo", at = @At("HEAD"))
    private void particledrawing$retainEditedColors(CallbackInfo callback) {
        particledrawing$previewAfterSuggestions = null;
        boolean changed = currentParse != null
            && ClientCommandSuggestions.retainEditedColors(currentParse.parseResults().getReader().getString(), input.getValue());
        particledrawing$refreshColors = keepSuggestions && changed;
    }

    @Inject(method = "updateCommandInfo", at = @At("RETURN"))
    private void particledrawing$queueFullPreview(CallbackInfo callback) {
        if (currentParse != null && ClientCommandSuggestions.hasPreviewArgument(currentParse.parseResults())
            && (particledrawing$refreshColors || input.getCursorPosition() < input.getValue().length())) {
            particledrawing$previewAfterSuggestions = currentParse;
        }
    }

    @Inject(method = "formatChat", at = @At("HEAD"), cancellable = true)
    private void particledrawing$format(String text, int offset, CallbackInfoReturnable<FormattedCharSequence> callback) {
        // The client suggestion provider can handle one request at a time. Let the caret request
        // complete before asking for a preview of the whole line.
        if (particledrawing$previewAfterSuggestions == currentParse && currentParse != null
            && (pendingSuggestions == null || pendingSuggestions.isDone())) {
            particledrawing$previewAfterSuggestions = null;
            currentParse.computeSuggestions();
        }
        FormattedCharSequence formatted = ClientCommandSuggestions.format(input.getValue(), text, offset);
        if (formatted != null) callback.setReturnValue(formatted);
    }

    @Inject(method = "updateUsageInfo", at = @At("HEAD"))
    private void particledrawing$showDiagnostic(ParseResults<?> parse, Suggestions suggestions, CallbackInfo callback) {
        String value = input.getValue();
        int cursor = input.getCursorPosition();
        Component diagnostic = cursor == value.length() ? ClientCommandSuggestions.diagnostic(value) : null;
        if (diagnostic == null) {
            if (ClientCommandSuggestions.usageStart(value) != null ||
                (cursor < value.length() && ClientCommandSuggestions.usageStart(value.substring(0, cursor)) != null)) {
                // Suppress vanilla's generic greedy argument usage for an already parsed field.
                commandUsage.add(particledrawing$handledUsage);
            }
            return;
        }
        int width = Math.max(1, Math.min(screen.width - 4, input.getInnerWidth()));
        List<FormattedCharSequence> lines = font.split(diagnostic, width);
        if (lines.size() > 3) {
            lines = List.of(lines.get(0), lines.get(1),
                FormattedCharSequence.forward("…", diagnostic.getStyle()));
        }
        commandUsage.addAll(anchorToBottom ? lines.reversed() : lines);
    }

    @Inject(method = "updateUsageInfo", at = @At("RETURN"))
    private void particledrawing$positionArgumentUsage(ParseResults<?> parse, Suggestions suggestions, CallbackInfo callback) {
        commandUsage.remove(particledrawing$handledUsage);
        String value = input.getValue();
        if (input.getCursorPosition() != value.length() || commandUsage.isEmpty()) return;
        Integer start = ClientCommandSuggestions.usageStart(value);
        if (start == null) return;
        commandUsageWidth = commandUsage.stream().mapToInt(font::width).max().orElse(0);
        commandUsagePosition = Math.max(0, Math.min(input.getScreenX(start), screen.width - commandUsageWidth - 1));
    }

    @Inject(method = "sortSuggestions", at = @At("RETURN"), cancellable = true)
    private void particledrawing$prepareSuggestions(Suggestions suggestions, CallbackInfoReturnable<List<Suggestion>> callback) {
        callback.setReturnValue(ClientCommandSuggestions.prepareForInput(input.getValue(), callback.getReturnValue()));
    }
}
