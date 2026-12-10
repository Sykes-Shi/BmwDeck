package io.github.shaonialife.cardeck.media

/** Players can publish the new song title and its artwork in separate metadata callbacks. */
internal data class ArtworkOwner(val track: PlayerTrackIdentity, val album: String?, val uri: String?) {
    fun canShareCoverWith(other: ArtworkOwner): Boolean =
        track == other.track ||
            (track.sessionIdentity == other.track.sessionIdentity &&
                !album.isNullOrBlank() && album.equals(other.album, ignoreCase = true))
}

/** One player's artwork. All changes occur on the service main thread; a queued job may check its ticket. */
internal class SessionArtwork<T : Any> {
    data class Accepted<T>(val owner: ArtworkOwner, val image: T)
    class Request<T>(val owner: ArtworkOwner, val previous: Accepted<T>?)

    private var owner: ArtworkOwner? = null
    private var lastAccepted: Accepted<T>? = null
    private var revision: Long? = null
    private var checkAfter = 0L
    @Volatile private var pending: Request<T>? = null
    var visible: T? = null
        private set

    fun sample(key: ArtworkOwner, metadataRevision: Long, now: Long): Request<T>? {
        if (owner != key) {
            if (owner?.track != key.track) visible = null
            owner = key
            revision = null
            pending = null
        }
        if (revision == metadataRevision && (pending != null || now < checkAfter)) return null
        revision = metadataRevision
        return Request(key, lastAccepted).also { pending = it }
    }

    fun current(request: Request<T>): Boolean = pending === request

    fun complete(request: Request<T>, image: T?, samePixels: Boolean, now: Long): Boolean {
        if (!current(request)) return false
        pending = null
        checkAfter = now + 1_000
        val previous = request.previous
        if (image == null) return false
        if (samePixels && previous != null && !request.owner.canShareCoverWith(previous.owner)) return false
        val accepted = if (samePixels && previous != null) previous.image else image
        val changed = visible !== accepted
        visible = accepted
        lastAccepted = Accepted(request.owner, accepted)
        // This also catches players that replace the contents behind a stable URI without a callback.
        checkAfter = now + 15_000
        return changed
    }
}
