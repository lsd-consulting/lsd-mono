package io.github.lsdconsulting.lsd.mono.jvm.live

/** Where [LiveCapture]'s exit hook is registered: the JVM's, except in tests. */
internal interface LiveExitHooks {
    fun add(hook: Thread)

    fun remove(hook: Thread)
}

internal object RuntimeExitHooks : LiveExitHooks {
    override fun add(hook: Thread) = Runtime.getRuntime().addShutdownHook(hook)

    override fun remove(hook: Thread) {
        Runtime.getRuntime().removeShutdownHook(hook)
    }
}

/**
 * A JVM shutdown hook that runs [run], registered only while [wanted] is true. [sync] makes the
 * registration match [wanted]; call it after anything [wanted] reads has changed. It recomputes
 * under a lock, so calls racing each other settle on the state [wanted] last reported. Nothing
 * but [hooks] is called under that lock, and none of it throws: a JVM that is already shutting
 * down accepts and removes no hooks, and a security manager may refuse them, so the run it
 * could not hook stays as it was.
 */
internal class ExitHookRegistration(
    private val hooks: LiveExitHooks,
    private val wanted: () -> Boolean,
    private val run: () -> Unit,
) {
    private val lock = Any()
    private var hook: Thread? = null // guarded by lock

    /** Whether the hook is registered now, for tests. */
    val registered: Boolean get() = synchronized(lock) { hook != null }

    fun sync() {
        synchronized(lock) {
            val want = wanted()
            val current = hook
            try {
                if (want && current == null) {
                    hook = Thread(run, NAME).also(hooks::add)
                } else if (!want && current != null) {
                    hook = null
                    hooks.remove(current)
                }
            } catch (_: IllegalStateException) {
                // The JVM is already shutting down.
            } catch (_: SecurityException) {
                // Not allowed to register one: a run killed partway stays cut off.
            }
        }
    }

    companion object {
        const val NAME = "lsd-studio-live-exit"
    }
}
