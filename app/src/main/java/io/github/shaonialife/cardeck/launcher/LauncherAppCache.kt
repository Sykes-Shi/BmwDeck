package io.github.shaonialife.cardeck.launcher

/** Main-thread requests share one asynchronous scan. A package change invalidates even an in-flight result. */
internal class LauncherAppCache<T> {
    var entries: List<T>? = null
        private set
    private var revision = 0L
    private var loading = false
    private val waiting = mutableListOf<(List<T>?) -> Unit>()

    fun invalidate() {
        revision++
        entries = null
    }

    fun load(scan: ((List<T>?) -> Unit) -> Unit, onReady: (List<T>?) -> Unit) {
        entries?.let { onReady(it); return }
        waiting.add(onReady)
        if (!loading) start(scan)
    }

    private fun start(scan: ((List<T>?) -> Unit) -> Unit) {
        loading = true
        val requested = revision
        scan { result ->
            if (revision != requested) {
                start(scan)
            } else {
                loading = false
                entries = result
                val callbacks = waiting.toList()
                waiting.clear()
                callbacks.forEach { it(result) }
            }
        }
    }
}
