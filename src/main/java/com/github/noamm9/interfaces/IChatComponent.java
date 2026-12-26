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

    /** Takes the newest {@code count} messages out of chat. */
    void removeNewestMessages(int count);
}
