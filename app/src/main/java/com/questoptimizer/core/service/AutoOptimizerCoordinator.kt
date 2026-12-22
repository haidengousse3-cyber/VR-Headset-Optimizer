package com.questoptimizer.core.service

import com.questoptimizer.contract.GameProfile
import com.questoptimizer.contract.OptimizerEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class AutoOptimizerPhase {
    STOPPED, WATCHING, APPLYING, APPLIED, DISCONNECTED, RESTORING, ERROR,
}

data class AutoOptimizerState(
    val phase: AutoOptimizerPhase = AutoOptimizerPhase.STOPPED,
    val foregroundPackage: String? = null,
    val appliedProfile: GameProfile? = null,
    val restorationPending: Boolean = false,
    val error: String? = null,
    val isRunning: Boolean = false,
)

/** Records whether this coordinator may have changed device settings during its own operation. */
interface AutoOptimizerRecoveryStore {
    fun isRestorationPending(): Boolean
    fun setRestorationPending(pending: Boolean)
}

private class MemoryRecoveryStore : AutoOptimizerRecoveryStore {
    private var pending = false

    override fun isRestorationPending(): Boolean = pending

    override fun setRestorationPending(pending: Boolean) {
        this.pending = pending
    }
}

/**
 * Runs one automatic optimization loop at a time. The caller supplies profile storage and foreground
 * detection, allowing this component to operate independently of the UI and data packages.
 *
 * A manual profile apply/reset should wait until this coordinator has stopped and restored any
 * automatic profile. The shared engine API does not distinguish callers' ownership of settings.
 */
class AutoOptimizerCoordinator(
    private val engine: OptimizerEngine,
    private val foregroundPackage: suspend () -> Result<String?>,
    private val profileLookup: suspend (String) -> GameProfile?,
    private val recoveryStore: AutoOptimizerRecoveryStore = MemoryRecoveryStore(),
    private val pollIntervalMillis: Long = 1_500,
) {
    init {
        require(pollIntervalMillis > 0) { "Polling interval must be positive" }
    }

    private val lifetime = Mutex()
    private val mutableState = MutableStateFlow(
        try {
            AutoOptimizerState(restorationPending = recoveryStore.isRestorationPending())
        } catch (failure: Exception) {
            AutoOptimizerState(
                phase = AutoOptimizerPhase.ERROR,
                restorationPending = true,
                error = "Could not read restoration state: ${describe(failure)}",
            )
        },
    )
    val state: StateFlow<AutoOptimizerState> = mutableState.asStateFlow()

    /** Runs until cancelled, then attempts to restore any settings applied by the loop. */
    suspend fun run(): Unit = lifetime.withLock {
        withContext(Dispatchers.IO) {
            var needsRestore = false
            var restoreBeforeApply = false
            var applied: GameProfile? = null
            var observedPackage: String? = null
            var stableSamples = 0
            var consecutiveFailures = 0
            var failedProfile: GameProfile? = null
            var profileAttempts = 0
            var profileError: String? = null
            var running = true
            var endedWithFailure = false
            var readRecoveryState = false

            fun publish(phase: AutoOptimizerPhase, error: String? = null) {
                mutableState.value = AutoOptimizerState(phase, observedPackage, applied, needsRestore, error, running)
            }

            suspend fun restore() {
                if (!needsRestore) return
                publish(AutoOptimizerPhase.RESTORING)
                engine.resetToDefault().getOrThrow()
                recoveryStore.setRestorationPending(false)
                needsRestore = false
                restoreBeforeApply = false
                applied = null
            }

            try {
                needsRestore = recoveryStore.isRestorationPending()
                readRecoveryState = true
                restoreBeforeApply = needsRestore
                publish(AutoOptimizerPhase.WATCHING)

                while (true) {
                    currentCoroutineContext().ensureActive()
                    try {
                        if (!engine.isAdbConnected()) {
                            restoreBeforeApply = needsRestore
                            observedPackage = null
                            stableSamples = 0
                            consecutiveFailures++
                            publish(AutoOptimizerPhase.DISCONNECTED)
                        } else {
                            if (restoreBeforeApply) restore()

                            val currentPackage = foregroundPackage().getOrThrow()
                            if (stableSamples == 0 || currentPackage != observedPackage) {
                                observedPackage = currentPackage
                                stableSamples = 1
                            } else if (stableSamples < STABLE_SAMPLES) {
                                stableSamples++
                            }

                            // Wait for consecutive observations before applying a new app's settings.
                            // Uncertain foreground detection is handled by the failure path below.
                            if (stableSamples < STABLE_SAMPLES) {
                                publish(AutoOptimizerPhase.WATCHING)
                            } else {
                                val desired = currentPackage?.let { profileLookup(it) }
                                require(desired == null || desired.packageName == currentPackage) {
                                    "Profile lookup returned settings for a different application"
                                }

                                if (failedProfile != desired) {
                                    failedProfile = null
                                    profileAttempts = 0
                                    profileError = null
                                }

                                if (desired != applied) {
                                    // Reset before switching between profiles, including when leaving a game.
                                    restore()
                                    if (desired != null && profileAttempts < MAX_PROFILE_ATTEMPTS) {
                                        // Write recovery intent before the first device mutation. A process kill or
                                        // failed call leaves evidence for the next automatic session to restore.
                                        recoveryStore.setRestorationPending(true)
                                        needsRestore = true
                                        restoreBeforeApply = true
                                        publish(AutoOptimizerPhase.APPLYING)
                                        try {
                                            engine.applyProfile(desired).getOrThrow()
                                            applied = desired
                                            restoreBeforeApply = false
                                            failedProfile = null
                                            profileAttempts = 0
                                            profileError = null
                                        } catch (cancelled: CancellationException) {
                                            throw cancelled
                                        } catch (failure: Exception) {
                                            failedProfile = desired
                                            profileAttempts++
                                            profileError = describe(failure)
                                            throw failure
                                        }
                                    }
                                }

                                if (desired != null && desired != applied && profileAttempts >= MAX_PROFILE_ATTEMPTS) {
                                    publish(AutoOptimizerPhase.ERROR, profileError)
                                } else {
                                    publish(if (applied == null) AutoOptimizerPhase.WATCHING else AutoOptimizerPhase.APPLIED)
                                }
                            }
                            consecutiveFailures = 0
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        restoreBeforeApply = needsRestore
                        observedPackage = null
                        stableSamples = 0
                        consecutiveFailures++
                        publish(AutoOptimizerPhase.ERROR, describe(failure))
                    }
                    delay(retryDelay(consecutiveFailures))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                endedWithFailure = true
                publish(AutoOptimizerPhase.ERROR, describe(failure))
            } finally {
                withContext(NonCancellable) {
                    val previousError = mutableState.value.error
                    if (!readRecoveryState) {
                        // The saved state is unknown. Do not guess whether a restoration belongs
                        // to this coordinator, and surface that uncertainty to the caller.
                        mutableState.value = AutoOptimizerState(
                            phase = AutoOptimizerPhase.ERROR,
                            restorationPending = true,
                            error = previousError ?: "Could not read restoration state",
                        )
                    } else if (!needsRestore) {
                        running = false
                        publish(if (endedWithFailure) AutoOptimizerPhase.ERROR else AutoOptimizerPhase.STOPPED, previousError)
                    } else {
                        try {
                            val completed = withTimeoutOrNull(RESTORE_TIMEOUT_MILLIS) {
                                restore()
                                true
                            } ?: false
                            check(completed) { "Automatic profile restoration timed out" }
                            running = false
                            publish(AutoOptimizerPhase.STOPPED)
                        } catch (failure: Exception) {
                            running = false
                            publish(AutoOptimizerPhase.ERROR, "Profile restoration pending: ${describe(failure)}")
                        }
                    }
                }
            }
        }
    }

    /** Allows an explicit retry after an unsuccessful stop, without applying any new profile. */
    suspend fun restorePending(): Result<Unit> = lifetime.withLock {
        withContext(Dispatchers.IO) {
            try {
                if (recoveryStore.isRestorationPending()) {
                    mutableState.value = AutoOptimizerState(AutoOptimizerPhase.RESTORING, restorationPending = true)
                    val completed = withTimeoutOrNull(RESTORE_TIMEOUT_MILLIS) {
                        engine.resetToDefault().getOrThrow()
                        recoveryStore.setRestorationPending(false)
                        true
                    } ?: false
                    check(completed) { "Automatic profile restoration timed out" }
                }
                mutableState.value = AutoOptimizerState()
                Result.success(Unit)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                mutableState.value = AutoOptimizerState(
                    AutoOptimizerPhase.ERROR,
                    restorationPending = true,
                    error = "Profile restoration pending: ${describe(failure)}",
                )
                Result.failure(failure)
            }
        }
    }

    private fun retryDelay(failures: Int): Long {
        if (failures == 0) return pollIntervalMillis
        return (pollIntervalMillis.coerceAtMost(MAX_RETRY_DELAY_MILLIS) * (1L shl failures.coerceAtMost(5)))
            .coerceAtMost(MAX_RETRY_DELAY_MILLIS)
    }

    private companion object {
        const val STABLE_SAMPLES = 2
        const val MAX_PROFILE_ATTEMPTS = 3
        const val MAX_RETRY_DELAY_MILLIS = 30_000L
        const val RESTORE_TIMEOUT_MILLIS = 45_000L

        fun describe(failure: Exception): String = failure.message ?: failure.javaClass.simpleName
    }
}
