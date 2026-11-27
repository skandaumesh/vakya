package com.replybot.keyboard

import android.content.ClipboardManager
import android.content.Context
import com.replybot.data.ChatMsg
import com.replybot.data.Store
import com.replybot.jarvis.NotificationLog
import com.replybot.service.ChatReaderService

/**
 * Who the keyboard's ✨ Reply answers: the chat open on screen (when Vakya's Accessibility is on),
 * a message you just copied, or a recent message notification from the same app.
 */
data class ChatSource(
    val pkg: String,
    /** The person or group; null for copied text. */
    val title: String?,
    val messages: List<ChatMsg>,
    val from: From,
) {
    enum class From { SCREEN, COPIED, NOTIFICATIONS }

    /** Vakya's memory for this chat (relationship, notes, your past replies). */
    val key: String? get() = title?.let { Store.key(pkg, it) }

    val label: String get() = if (from == From.COPIED) "Copied message" else title.orEmpty()
}

object ChatSources {

    /** A message copied this recently is very likely the one to answer. */
    private const val JUST_COPIED_MS = 2 * 60_000L
    private const val COPIED_MS = 10 * 60_000L

    /** Every chat ✨ Reply can answer in [pkg], best first. Reads the screen: call off the main thread. */
    fun find(context: Context, pkg: String): List<ChatSource> {
        val out = ArrayList<ChatSource>()
        runCatching { ChatReaderService.running?.keyboardChat() }.getOrNull()
            ?.takeIf { (p, _, messages) -> p == pkg && messages.isNotEmpty() }
            ?.let { (p, title, messages) -> out += ChatSource(p, title, messages.takeLast(40), ChatSource.From.SCREEN) }
        val copied = copied(context)
        if (copied != null && copied.second <= JUST_COPIED_MS) out += copiedSource(pkg, copied.first)
        out += fromNotifications(context, pkg).filter { n -> out.none { it.title == n.title } }
        if (copied != null && copied.second > JUST_COPIED_MS) out += copiedSource(pkg, copied.first)
        return out
    }

    /** The open chat only (for ✍ Write, where a guess from notifications could be the wrong person). */
    fun onScreen(pkg: String): ChatSource? =
        runCatching { ChatReaderService.running?.keyboardChat() }.getOrNull()
            ?.takeIf { (p, _, _) -> p == pkg }
            ?.let { (p, title, messages) -> ChatSource(p, title, messages.takeLast(40), ChatSource.From.SCREEN) }

    private fun copiedSource(pkg: String, text: String) =
        ChatSource(pkg, null, listOf(ChatMsg(fromMe = false, text = text)), ChatSource.From.COPIED)

    /** (text, how long ago) of a message copied in the last few minutes. Never a code or password. */
    private fun copied(context: Context): Pair<String, Long>? {
        val cm = context.getSystemService(ClipboardManager::class.java) ?: return null
        val clip = runCatching { cm.primaryClip }.getOrNull() ?: return null
        val ago = System.currentTimeMillis() - clip.description.timestamp
        if (ago !in 0..COPIED_MS) return null
        val text = runCatching { clip.getItemAt(0)?.coerceToText(context)?.toString() }.getOrNull()?.trim().orEmpty()
        if (text.length !in 1..1500 || NotificationLog.isSecret(text)) return null
        return text to ago
    }

    /** The latest message conversations in [pkg], newest first, from what Friday saw in notifications. */
    private fun fromNotifications(context: Context, pkg: String): List<ChatSource> {
        val items = NotificationLog.get(context).recent(hours = 24, max = 200).filter { it.pkg == pkg && it.isMessage }
        val chats = LinkedHashMap<String, MutableList<NotificationLog.Item>>()
        for (item in items) {
            // "Group: sender" in a group; just the sender in a one-to-one chat.
            val chat = if (item.isGroup) item.who.substringBefore(": ").trim() else item.who.trim()
            if (chat.isNotEmpty()) chats.getOrPut(chat) { mutableListOf() } += item
        }
        return chats.entries.take(4).map { (chat, list) ->
            ChatSource(
                pkg, chat,
                list.sortedBy { it.time }.takeLast(12).map { i ->
                    val sender = i.who.substringAfter(": ", "").trim()
                    ChatMsg(fromMe = false, text = if (i.isGroup && sender.isNotEmpty()) "$sender: ${i.text}" else i.text)
                },
                ChatSource.From.NOTIFICATIONS,
            )
        }
    }
}
