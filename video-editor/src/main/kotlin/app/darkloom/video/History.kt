package app.darkloom.video

/** Undo and redo. Each entry is a whole edit, which is small because edits hold settings only. */
data class History<T>(
    val now: T,
    private val past: List<T> = emptyList(),
    private val future: List<T> = emptyList(),
    private val gesture: Any? = null,
) {
    val canUndo get() = past.isNotEmpty()
    val canRedo get() = future.isNotEmpty()

    /**
     * Changes with the same [gesture] in a row, such as one drag of a slider, undo in one step.
     * Call [endGesture] when the finger lifts.
     */
    fun change(new: T, gesture: Any? = null): History<T> = when {
        new == now -> this
        gesture != null && gesture == this.gesture -> copy(now = new)
        else -> History(new, (past + now).takeLast(LIMIT), gesture = gesture)
    }

    fun endGesture() = copy(gesture = null)

    fun undo() = if (canUndo) History(past.last(), past.dropLast(1), future + now) else this

    fun redo() = if (canRedo) History(future.last(), past + now, future.dropLast(1)) else this

    private companion object {
        const val LIMIT = 100
    }
}
