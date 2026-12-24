/*
 * Aura AI — planner interface used by the agent loop.
 * Origin: adapted from SpaceJump's Planner.kt (Apache-2.0). The OpenRouter-only planner is
 * replaced by the provider system in the ai package. See THIRD_PARTY_NOTICES.md.
 */
package com.aura.ai.model

import com.aura.ai.ai.AIProvider
import com.aura.ai.ai.ProviderException
import kotlinx.coroutines.CancellationException

class PlannerException(message: String) : Exception(message)

interface Planner {
    val name: String
    suspend fun plan(request: PlanRequest, onMove: suspend (Move) -> Unit)

    /** Optional head start before the first request. */
    suspend fun warm() {}

    /** Cancels the native call that is in flight. */
    fun cancel() {}
}

/** Turns any [AIProvider] into a planner for the agent loop. */
class ProviderPlanner(private val provider: AIProvider) : Planner {
    override val name: String get() = provider.displayName

    override suspend fun plan(request: PlanRequest, onMove: suspend (Move) -> Unit) {
        try {
            provider.planActions(request, onMove)
        } catch (e: CancellationException) {
            throw e
        } catch (e: PlannerException) {
            throw e
        } catch (e: ProviderException) {
            throw PlannerException(e.message ?: "${provider.displayName} failed")
        }
    }

    override fun cancel() = provider.cancel()
}

/** Uses [main]; if it fails before producing any move, asks [backup] instead. */
class BackedUpPlanner(
    private val main: Planner,
    private val backup: Planner?,
    private val note: (String) -> Unit = {},
) : Planner {
    override val name: String get() = main.name

    override suspend fun warm() = main.warm()

    override fun cancel() {
        main.cancel()
        backup?.cancel()
    }

    override suspend fun plan(request: PlanRequest, onMove: suspend (Move) -> Unit) {
        var produced = false
        try {
            main.plan(request) { produced = true; onMove(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (produced || backup == null) throw e
            // The backup uses the same provider account, so a bad key or empty credit can't be fixed by it.
            val why = e.message.orEmpty()
            if (why.contains("invalid API key", ignoreCase = true) || why.contains("credit is too low", ignoreCase = true)) throw e
            val reason = e.message?.substringAfter(": ", e.message.orEmpty())?.take(80).orEmpty()
            note("Main model ${main.name} failed ($reason), asking the backup ${backup.name}")
            backup.plan(request, onMove)
        }
    }
}
