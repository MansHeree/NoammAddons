package com.github.noamm9.interfaces;

import net.minecraft.client.multiplayer.chat.GuiMessage;
import net.minecraft.network.chat.Component;

import java.util.List;

public interface IChatComponent {
    List<GuiMessage.Line> getVisibleMessages();

    double getLineIndex();

    boolean replaceMessage(Component current, Component replacement);

    /** Every message in chat, newest first. */
    List<GuiMessage> getAllChatMessages();

    /** Takes these messages (the same objects) out of chat. */
    void removeChatMessages(List<GuiMessage> messages);
}
