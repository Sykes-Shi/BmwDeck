package io.github.shaonialife.cardeck.audio

import java.util.concurrent.atomic.AtomicBoolean

/** A consent result can start one audio attempt on the video session that requested it. */
internal class Id6AudioTrial(
    private val eventsReadable: () -> Boolean,
    private val videoReady: () -> Boolean,
) {
    private val attempted = AtomicBoolean(false)

    val hasAttempted: Boolean get() = attempted.get()

    fun hasLiveEvents(current: Id6AudioTrial?): Boolean = current === this && eventsReadable()

    fun canRequest(): Boolean = !hasAttempted && eventsReadable() && videoReady()

    fun claim(current: Id6AudioTrial?): Boolean =
        hasLiveEvents(current) && videoReady() && attempted.compareAndSet(false, true)
}
