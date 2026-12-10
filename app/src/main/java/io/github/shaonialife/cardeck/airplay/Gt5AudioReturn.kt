package io.github.shaonialife.cardeck.airplay

/**
 * Passive veto for retrying a previously RECORDed stream. IDC23 does not use the
 * MGU-50-P arbitration rules. Never send modesChanged or claim a resource here.
 * Updates run under the client's mode lock. UI reads only the published result.
 */
internal class Gt5AudioReturn {
    private val loans = mutableSetOf<String>()
    private var unidentifiedLoan = false
    private var taken = false
    private var call = false
    private var speech = false
    @Volatile var available = true
        private set
    @Volatile var mainAudioRequestPending = false
        private set

    fun changing(params: Map<*, *>?): Boolean {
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
        for (entry in states.orEmpty()) {
            val row = entry as? Map<*, *> ?: continue
            when (integer(row["appStateID"])) {
                2L -> call = row["state"] as? Boolean ?: true
                1L -> speech = integer(row["speechMode"]) != -1L
            }
        }
        for (entry in resources.orEmpty()) {
            val row = entry as? Map<*, *> ?: continue
            if (integer(row["resourceID"]) != 2L) continue
            val id = (row["borrowID"] as? String)?.takeIf { it.isNotBlank() && it.length <= 128 }
            when (integer(row["transferType"])) {
                1L -> taken = true
                2L -> taken = false
                3L -> if (id != null && (loans.size < 16 || id in loans)) loans.add(id) else unidentifiedLoan = true
                4L -> if (id != null) loans.remove(id)
                else -> unidentifiedLoan = true
            }
        }
        return true
    }

    fun replied(accepted: Boolean) {
        // Publish only observed main-audio requests. A failed return response cannot clear the notice.
        mainAudioRequestPending = taken || loans.isNotEmpty() || (!accepted && mainAudioRequestPending)
        available = accepted && !call && !speech && !taken && !unidentifiedLoan && loans.isEmpty()
    }

    private fun integer(value: Any?): Long? = when (value) {
        is Byte, is Short, is Int, is Long -> (value as Number).toLong()
        else -> null
    }
}
