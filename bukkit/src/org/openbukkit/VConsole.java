// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import org.bukkit.command.ConsoleCommandSender;

/** The server console as a {@link ConsoleCommandSender}: messages go to the log. */
public abstract class VConsole extends VServerSender implements ConsoleCommandSender {
    @Override
    public String getName() {
        return "CONSOLE";
    }

    final VConversations conversations = new VConversations();

    @Override
    public void sendRawMessage(String message) {
        sendMessage(message);
    }

    @Override
    public void sendRawMessage(java.util.UUID sender, String message) {
        java.util.Objects.requireNonNull(message, "message"); // as Paper: a NullPointerException
        sendMessage(message);
    }

    // ----- Conversations (VConversations)

    @Override
    public boolean isConversing() {
        return conversations.isConversing();
    }

    @Override
    public void acceptConversationInput(String input) {
        conversations.accept(input);
    }

    @Override
    public boolean beginConversation(org.bukkit.conversations.Conversation conversation) {
        return conversations.begin(conversation);
    }

    @Override
    public void abandonConversation(org.bukkit.conversations.Conversation conversation) {
        conversations.remove(conversation);
    }

    @Override
    public void abandonConversation(
            org.bukkit.conversations.Conversation conversation,
            org.bukkit.conversations.ConversationAbandonedEvent details) {
        conversations.abandon(conversation, details);
    }
}
