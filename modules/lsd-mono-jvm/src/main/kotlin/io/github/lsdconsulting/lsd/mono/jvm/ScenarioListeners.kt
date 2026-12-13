package io.github.lsdconsulting.lsd.mono.jvm

/**
 * The [ScenarioListener]s of one [LsdContext], as they were when it was made: a later change to the
 * caller's list does not reach them. [broadcast] tells each on its own, through [guard].
 */
internal class ScenarioListeners(
    listeners: List<ScenarioListener>,
    private val guard: CaptureGuard,
) {
    private val listeners: List<ScenarioListener> = listeners.toList()

    /**
     * The kind each listener's failure is warned about under, worked out once. Named per listener class,
     * so one failing listener's warning does not hide another's first failure.
     */
    private val kinds: List<String> =
        this.listeners.map { listener ->
            val name = listener.javaClass.let { it.simpleName.ifEmpty { it.name } }
            "listener $name"
        }

    /** Whether any listener has the JVM's shutdown hook registered, for tests. */
    val exitHookRegistered: Boolean get() = listeners.any { it.exitHookRegistered }

    /**
     * Tells every listener, each on its own: one that throws is warned about once and does not stop the
     * others or the capture. May be called with the report lock held (see [ScenarioListener]).
     */
    fun broadcast(event: (ScenarioListener) -> Unit) {
        listeners.forEachIndexed { index, listener ->
            guard.guarded(kinds[index], {}) { event(listener) }
        }
    }
}
