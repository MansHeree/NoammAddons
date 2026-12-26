package com.github.noamm9.mixin;

import com.github.noamm9.NoammAddons;
import com.github.noamm9.event.EventBus;
import com.github.noamm9.event.impl.PrintMessageEvent;
import com.github.noamm9.interfaces.IChatComponent;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.multiplayer.chat.GuiMessage;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.*;

import java.util.List;

@Mixin(ChatComponent.class)
public abstract class MixinChatComponent implements IChatComponent {
    @Shadow @Final private List<GuiMessage> allMessages;
    @Shadow @Final private List<GuiMessage.Line> trimmedMessages;
    @Shadow private int chatScrollbarPos;

    @Shadow public abstract boolean isChatFocused();
    @Shadow protected abstract int getWidth();
    @Shadow protected abstract double getScale();
    @Shadow public abstract int getLinesPerPage();
    @Shadow protected abstract int getLineHeight();
    @Shadow private void refreshTrimmedMessages() {}

    @WrapMethod(method = "addServerSystemMessage")
    private void onAddServerSystemMessage(Component message, Operation<Void> original) {
        var event = new PrintMessageEvent(message);
        if (EventBus.post(event)) return;
        original.call(event.getComponent());
    }

    @Override
    public List<GuiMessage.Line> getVisibleMessages() {
        return this.trimmedMessages;
    }

    @Override
    public double getLineIndex() {
        if (! isChatFocused()) return - 1;
        var mx = screenToChatX(NoammAddons.getMc().mouseHandler.getScaledXPos(NoammAddons.getMc().getWindow()));
        var my = screenToChatY(NoammAddons.getMc().mouseHandler.getScaledYPos(NoammAddons.getMc().getWindow()));
        var maxX = Math.floor(getWidth() / getScale());

        if (mx < - 4.0) return - 1;
        if (mx > maxX) return - 1;

        var maxLines = Math.min(getLinesPerPage(), trimmedMessages.size());
        if (my >= 0 && my < maxLines) {
            int index = (int) Math.floor(my + chatScrollbarPos);
            if (index >= 0 && index < trimmedMessages.size()) return index;
        }

        return - 1;
    }

    @Override
    public boolean replaceMessage(Component current, Component replacement) {
        for (int index = 0; index < allMessages.size(); index++) {
            var message = allMessages.get(index);
            if (message.content() != current) continue;
            allMessages.set(index, new GuiMessage(
                message.addedTime(),
                replacement,
                message.signature(),
                message.source(),
                message.tag()
            ));
            refreshTrimmedMessages();
            return true;
        }
        return false;
    }

    @Override
    public List<GuiMessage> getAllChatMessages() {
        return this.allMessages;
    }

    @Override
    public void removeChatMessages(List<GuiMessage> messages) {
        if (messages.isEmpty()) return;
        if (allMessages.removeIf(message -> messages.stream().anyMatch(it -> it == message))) refreshTrimmedMessages();
    }

    @Unique
    private double screenToChatX(double x) {
        return (x / getScale()) - 4.0;
    }

    @Unique
    private double screenToChatY(double y) {
        double scaledHeight = NoammAddons.getMc().getWindow().getGuiScaledHeight();
        double yFromBottom = scaledHeight - y - 40.0;
        return yFromBottom / (getScale() * getLineHeight());
    }
}
