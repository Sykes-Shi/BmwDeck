package io.github.shaonialife.cardeck.airplay

/** A socket may still be open after the remote reader reached EOF. Observe only. */
internal class EventReaderState<T : Any> {
    private var owner: T? = null
    private var reading = false
    @Synchronized fun bind(next: T) { owner = next; reading = false }
    @Synchronized fun started(reader: T) { if (reader === owner) reading = true }
    @Synchronized fun ended(reader: T) { if (reader === owner) { owner = null; reading = false } }
    @Synchronized fun active(reader: T?) = reading && reader === owner
}
