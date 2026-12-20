package com.kingzcheung.xime.correction

/** 只在同步点击回调内交接一次，随后由对应的按键任务独占。 */
internal class CorrectionTap(
    val letter: Char,
    val x: Float,
    val y: Float,
    val schema: String,
    val epoch: Long,
) {
    fun accepts(current: String, generation: Long, allowed: Boolean): Boolean =
        allowed && letter in 'a'..'z' && current == schema && generation == epoch && !isFrostFlypy(current)

    companion object {
        private val pending = ThreadLocal<CorrectionTap>()

        fun dispatch(tap: CorrectionTap, click: () -> Unit) {
            val outer = pending.get()
            pending.set(tap)
            try {
                click()
            } finally {
                if (outer == null) pending.remove() else pending.set(outer)
            }
        }

        fun claim(key: String): CorrectionTap? {
            val current = pending.get() ?: return null
            pending.remove()
            return current.takeIf { key.singleOrNull()?.lowercaseChar() == it.letter }
        }
    }
}
