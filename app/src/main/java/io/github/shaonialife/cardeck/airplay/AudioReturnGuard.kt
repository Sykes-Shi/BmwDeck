package io.github.shaonialife.cardeck.airplay

/**
 * Passive veto for retrying a previously RECORDed stream. IDC23 does not use the
 * MGU-50-P arbitration rules. Never send modesChanged or claim a resource here.
 * Updates run under the client's mode lock. UI reads only the published result.
 */
internal class AudioReturnGuard {
    private class Holds {
        val loans = mutableSetOf<String>()
        var taken = false
        var call = false
        var speech = false
    }

    private val held = Holds()
    private var pendingRelease: Holds? = null
    private var unidentifiedLoan = false
    @Volatile var available = true
        private set
    @Volatile var mainAudioRequestPending = false
        private set

    fun changing(params: Map<*, *>?): Boolean {
        pendingRelease = null
        val states = params?.get("appStates") as? List<*>
        val resources = params?.get("resources") as? List<*>
        if (states.orEmpty().size > 32 || resources.orEmpty().size > 32) {
            available = false
            unidentifiedLoan = true
            return true
        }
        val relevant = states.orEmpty().any { integer((it as? Map<*, *>)?.get("appStateID"))?.let { id -> id in 1L..2L } == true } ||
            resources.orEmpty().any { integer((it as? Map<*, *>)?.get("resourceID")) == 2L }
        if (!relevant) return false
        available = false
        // A hold wins over a conflicting release in the same batch, regardless of row order.
        val begin = Holds()
        val end = Holds()
        for (entry in states.orEmpty()) {
            val row = entry as? Map<*, *> ?: continue
            when (integer(row["appStateID"])) {
                2L -> if (row["state"] == false) end.call = true else begin.call = true
                1L -> if (integer(row["speechMode"]) == -1L) end.speech = true else begin.speech = true
            }
        }
        for (entry in resources.orEmpty()) {
            val row = entry as? Map<*, *> ?: continue
            if (integer(row["resourceID"]) != 2L) continue
            val id = (row["borrowID"] as? String)?.takeIf { it.isNotBlank() && it.length <= 128 }
            when (integer(row["transferType"])) {
                1L -> begin.taken = true
                2L -> end.taken = true
                3L -> if (id != null) begin.loans.add(id) else unidentifiedLoan = true
                4L -> if (id != null) end.loans.add(id)
                else -> unidentifiedLoan = true
            }
        }
        if (begin.call) held.call = true
        if (begin.speech) held.speech = true
        if (begin.taken) held.taken = true
        for (id in begin.loans) {
            if (held.loans.size < 16 || id in held.loans) held.loans.add(id) else unidentifiedLoan = true
        }
        end.call = end.call && !begin.call
        end.speech = end.speech && !begin.speech
        end.taken = end.taken && !begin.taken
        end.loans.removeAll(begin.loans)
        pendingRelease = end
        mainAudioRequestPending = held.taken || held.loans.isNotEmpty()
        return true
    }

    fun replied(accepted: Boolean) {
        // Consume only this command's releases. A later unrelated ACK cannot confirm them.
        val end = pendingRelease ?: return
        pendingRelease = null
        if (!accepted) return
        if (end.call) held.call = false
        if (end.speech) held.speech = false
        if (end.taken) held.taken = false
        held.loans.removeAll(end.loans)
        mainAudioRequestPending = held.taken || held.loans.isNotEmpty()
        available = !held.call && !held.speech && !unidentifiedLoan && !mainAudioRequestPending
    }

    private fun integer(value: Any?): Long? = when (value) {
        is Byte, is Short, is Int, is Long -> (value as Number).toLong()
        else -> null
    }
}
