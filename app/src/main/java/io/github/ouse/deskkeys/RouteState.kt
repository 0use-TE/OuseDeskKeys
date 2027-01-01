package io.github.ouse.deskkeys

// Serialized by the service. Readers only need the immutable snapshot.
class RouteState<T : Any> {
    data class Snapshot(val mode: Int, val display: Int) {
        val remote get() = mode > 0
    }
    var owner: T? = null
        private set
    @Volatile var snapshot = Snapshot(-1, -1)
        private set

    fun update(token: T, mode: Int, display: Int) {
        if (owner != token || snapshot.mode != mode || snapshot.display != display)
            snapshot = Snapshot(mode, display)
        owner = token
    }

    fun release(token: T): Boolean {
        if (owner != token) return false
        owner = null
        snapshot = Snapshot(-1, -1)
        return true
    }
}
