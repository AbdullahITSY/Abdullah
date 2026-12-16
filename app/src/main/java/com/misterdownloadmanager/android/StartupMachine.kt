package com.misterdownloadmanager.android

class StartupMachine(
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    private val beganAt: Long = 0L,
) {
    enum class State {
        INITIALIZING,
        NATIVE_LIBRARY,
        ENGINE_STARTING,
        UI_INITIALIZING,
        FIRST_FRAME,
        READY,
        RECOVERING,
        FAILED,
    }

    var state: State = State.INITIALIZING
        private set

    var stage: String = nameOf(State.INITIALIZING)
        private set

    var reason: String? = null
        private set

    var failedAt: Long? = null
        private set

    var readyAt: Long? = null
        private set

    val isReady: Boolean get() = state == State.READY
    val hasFailed: Boolean get() = state == State.FAILED || state == State.RECOVERING
    val allowsFirstDraw: Boolean get() = isReady || hasFailed

    fun reach(to: State, at: Long = 0L) {
        if (isReady || hasFailed) return
        if (to == State.READY) {
            firstFrame(at)
            return
        }
        if (to == State.FAILED || to == State.RECOVERING) return
        if (to.ordinal <= state.ordinal) return
        state = to
        stage = nameOf(to)
    }

    fun firstFrame(at: Long = 0L): Boolean {
        if (isReady) return false
        readyAt = at
        stage = nameOf(State.FIRST_FRAME)
        return if (hasFailed) {
            state = State.RECOVERING
            true
        } else {
            state = State.READY
            stage = nameOf(State.READY)
            false
        }
    }

    fun ready() {
        state = State.READY
        stage = nameOf(State.READY)
    }

    fun fail(why: String, at: Long = 0L, stage: String = this.stage) {
        if (isReady) return
        this.stage = stage
        reason = why
        failedAt = at
        state = State.FAILED
    }

    fun timedOut(now: Long): Boolean = !isReady && !hasFailed && now - beganAt >= timeoutMs
    fun remaining(now: Long): Long = (beganAt + timeoutMs - now).coerceAtLeast(0L)

    companion object {
        const val DEFAULT_TIMEOUT_MS = 20_000L

        fun nameOf(state: State): String = when (state) {
            State.INITIALIZING -> "initializing"
            State.NATIVE_LIBRARY -> "native-library"
            State.ENGINE_STARTING -> "engine-starting"
            State.UI_INITIALIZING -> "ui-initializing"
            State.FIRST_FRAME -> "first-frame"
            State.READY -> "ready"
            State.RECOVERING -> "recovering"
            State.FAILED -> "failed"
        }

        fun stateOf(name: String): State? = State.entries.firstOrNull { nameOf(it) == name }
    }
}
