package app.megadownloader.core.download

import kotlinx.serialization.Serializable

/** 저장해 두었다가 이어받을 때 쓰는 구간 상태. [position] 앞까지 받았다. */
@Serializable
data class SegmentState(val start: Long, val end: Long, val position: Long)

/**
 * 파일을 여러 연결이 나눠 받도록 구간으로 관리한다.
 *
 * 처음에는 연결 수만큼 고르게 나누고, 먼저 끝난 연결은 아직 가장 많이 남은 구간의 뒤쪽 절반을 넘겨받는다.
 * 그래서 연결마다 속도가 달라도 끝까지 모든 연결을 쓴다.
 */
class Segments private constructor(val size: Long, private val list: MutableList<Segment>) {
    class Segment internal constructor(val start: Long, internal var end: Long, internal var position: Long) {
        internal var claimed = false
    }

    val downloaded: Long
        @Synchronized get() = list.sumOf { it.position - it.start }

    val isComplete: Boolean
        @Synchronized get() = list.all { it.position >= it.end }

    @Synchronized
    fun snapshot(): List<SegmentState> = list.map { SegmentState(it.start, it.end, it.position) }

    /** 받을 구간을 하나 맡는다. 더 나눌 만한 것이 없으면 null. */
    @Synchronized
    fun claim(): Segment? {
        list.firstOrNull { !it.claimed && it.position < it.end }?.let { return it.apply { claimed = true } }
        val largest = list.filter { it.claimed }.maxByOrNull { it.end - it.position } ?: return null
        val remaining = largest.end - largest.position
        if (remaining < 2 * MIN_SPLIT) return null
        val middle = align(largest.position + remaining / 2)
        val tail = Segment(middle, largest.end, middle).apply { claimed = true }
        largest.end = middle
        list.add(list.indexOf(largest) + 1, tail)
        return tail
    }

    @Synchronized
    fun release(segment: Segment) {
        segment.claimed = false
    }

    @Synchronized
    fun position(segment: Segment): Long = segment.position

    /** 다른 연결이 뒤쪽을 가져가면 도중에 줄어들 수 있다. */
    @Synchronized
    fun end(segment: Segment): Long = segment.end

    @Synchronized
    fun advance(segment: Segment, position: Long) {
        segment.position = position.coerceIn(segment.position, segment.end)
    }

    companion object {
        /** 이보다 작게 나누면 새 연결을 여는 비용이 더 크다. */
        private const val MIN_SPLIT = 1L shl 20
        private const val BLOCK = 16L

        fun create(size: Long, parts: Int): Segments {
            val count = (size / MIN_SPLIT).coerceIn(1, parts.toLong()).toInt()
            val step = align(size / count).coerceAtLeast(BLOCK)
            val list = ArrayList<Segment>()
            for (i in 0 until count) {
                val start = step * i
                val end = if (i == count - 1) size else step * (i + 1)
                list += Segment(start, end, start)
            }
            return Segments(size, list)
        }

        /** 저장된 상태가 이 크기의 파일을 빈틈없이 덮지 않으면 null. */
        fun restore(size: Long, states: List<SegmentState>): Segments? {
            val sorted = states.sortedBy { it.start }
            var expected = 0L
            for (state in sorted) {
                val aligned = state.position % BLOCK == 0L || state.position == state.end
                if (state.start != expected || state.start % BLOCK != 0L || state.end < state.start) return null
                if (state.position !in state.start..state.end || !aligned) return null
                expected = state.end
            }
            if (sorted.isEmpty() || expected != size) return null
            return Segments(size, sorted.mapTo(ArrayList()) { Segment(it.start, it.end, it.position) })
        }

        private fun align(value: Long) = value / BLOCK * BLOCK
    }
}
