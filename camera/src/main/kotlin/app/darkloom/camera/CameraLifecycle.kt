package app.darkloom.camera

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry

/** Opens and closes the camera with [screen], except that [keepOpen] holds it open while the screen is hidden. */
internal class CameraLifecycle(private val screen: Lifecycle) : LifecycleOwner, AutoCloseable {
    private val registry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = registry

    var keepOpen = false
        set(value) {
            field = value
            follow()
        }

    private val follower = LifecycleEventObserver { _, _ -> follow() }

    init {
        screen.addObserver(follower)
    }

    private fun follow() {
        // A lifecycle that has ended can never start again.
        if (registry.currentState == Lifecycle.State.DESTROYED) return
        val state = screen.currentState
        registry.currentState = if (keepOpen && state == Lifecycle.State.CREATED) Lifecycle.State.STARTED else state
    }

    override fun close() {
        screen.removeObserver(follower)
        if (registry.currentState.isAtLeast(Lifecycle.State.CREATED)) registry.currentState = Lifecycle.State.DESTROYED
    }
}
