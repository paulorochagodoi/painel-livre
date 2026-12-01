package br.painellivre.ui.aura

/** O primeiro toque sem leitura conserva o valor inicial da prévia 0.5.9. */
internal class ClimateAdjustment(previousRequests: Collection<String> = emptyList()) {
    private val requested = previousRequests.toMutableSet()

    fun requestedKeys() = ArrayList(requested)

    fun discard(key: String) {
        requested.add(key)
    }

    suspend fun readTarget(
        key: String, initial: Double, adjust: (Double) -> Double, read: suspend () -> Double?,
    ): Double? = target(key, read(), initial, adjust)

    fun target(key: String, observed: Double?, initial: Double, adjust: (Double) -> Double): Double? {
        val first = requested.add(key)
        val base = observed ?: initial.takeIf { first } ?: return null
        return adjust(base)
    }
}
