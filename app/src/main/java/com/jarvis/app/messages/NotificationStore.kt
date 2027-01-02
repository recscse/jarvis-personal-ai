package com.jarvis.app.messages

import com.jarvis.core.messages.InboundMessage

/**
 * The most recent notifications seen by [JarvisNotificationListener], kept in memory only. Nothing is written to disk,
 * logged or sent anywhere; the list disappears when the process ends or the listener is switched off.
 */
object NotificationStore {
    private const val CAPACITY = 30
    private val lock = Any()
    private val items = ArrayDeque<InboundMessage>()

    @Volatile var listenerConnected: Boolean = false
        internal set

    fun add(message: InboundMessage) = synchronized(lock) {
        items.addFirst(message)
        while (items.size > CAPACITY) items.removeLast()
    }

    /** Newest first. */
    fun recent(limit: Int = CAPACITY): List<InboundMessage> = synchronized(lock) { items.take(limit) }

    fun clear() = synchronized(lock) { items.clear() }
}
