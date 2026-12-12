package com.lockwallet.app

import kotlinx.coroutines.CompletableDeferred

// Shared waiting helpers for tests that drive AppController on a background coroutine scope.

/** Default upper bound for a single wait. Generous on purpose: shared CI runners can be much slower than a laptop. */
internal const val TEST_WAIT_TIMEOUT_MS = 20_000L

private const val POLL_INTERVAL_MS = 10L

/** Gives an operation that is launched indirectly (from another coroutine) time to raise [AppController.busy]. */
private const val SETTLE_MS = 30L

/**
 * Waits until the controller's current operation finishes ([AppController.busy] is false) and fails the test if it
 * is still running after [timeoutMs].
 */
internal fun AppController.awaitIdle(timeoutMs: Long = TEST_WAIT_TIMEOUT_MS) {
    val end = System.currentTimeMillis() + timeoutMs
    Thread.sleep(SETTLE_MS)
    while (busy && System.currentTimeMillis() < end) Thread.sleep(POLL_INTERVAL_MS)
    if (busy) throw AssertionError("operation still running after $timeoutMs ms")
}

/** Polls [condition] until it holds and fails the test with [what] if it does not hold within [timeoutMs]. */
internal fun awaitUntil(what: String, timeoutMs: Long = TEST_WAIT_TIMEOUT_MS, condition: () -> Boolean) {
    val end = System.currentTimeMillis() + timeoutMs
    while (!condition()) {
        if (System.currentTimeMillis() >= end) throw AssertionError("timed out after $timeoutMs ms waiting for $what")
        Thread.sleep(POLL_INTERVAL_MS)
    }
}

/**
 * Reproduces the app's main-thread ordering for calls that start asynchronous work and then inspect its state.
 *
 * In the app, AppController runs on the Activity's main-thread lifecycleScope, so a coroutine launched by a call can
 * only resume after that call has returned. Tests run the controller on Dispatchers.Default, where the coroutine may
 * finish first on a slow runner. For example, a fake sign-in that completes before
 * [AppController.startCloudOnboarding] checks the connection state makes the call discard the draft it just created.
 * Fakes call [await] before doing their work; tests wrap the call in [run] so the fakes wait until it has returned.
 */
internal class UiTurn {
    @Volatile private var turn: CompletableDeferred<Unit> = CompletableDeferred(Unit)

    suspend fun await() = turn.await()

    fun <T> run(block: () -> T): T {
        val current = CompletableDeferred<Unit>()
        turn = current
        try {
            return block()
        } finally {
            current.complete(Unit)
        }
    }
}
