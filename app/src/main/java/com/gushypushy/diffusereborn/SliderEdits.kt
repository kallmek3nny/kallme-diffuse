package com.gushypushy.diffusereborn

/** Keep the displayed count current while sharing one preference edit per preview frame. */
internal class SliderEdits {
    private val modified = mutableSetOf<String>()
    private val pending = linkedMapOf<String, Int>()

    val count get() = modified.size
    val hasPending get() = pending.isNotEmpty()
    fun isModified(key: String) = key in modified

    /** Returns true only when the count needs to be redrawn. */
    fun observe(key: String, value: Int, default: Int): Boolean =
        if (value == default) modified.remove(key) else modified.add(key)

    fun queue(key: String, value: Int, default: Int): Boolean {
        pending[key] = value
        return observe(key, value, default)
    }

    fun drain(write: (String, Int) -> Unit) {
        for ((key, value) in pending) write(key, value)
        pending.clear()
    }
}
