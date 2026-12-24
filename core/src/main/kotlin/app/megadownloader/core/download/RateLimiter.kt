package app.megadownloader.core.download

/**
 * 초당 바이트 수를 제한한다. 여러 연결이 하나를 나눠 쓰면 합계가 제한된다.
 *
 * 받은 만큼 다음 차례를 뒤로 미루는 방식이라 별도의 타이머 스레드가 필요 없다.
 */
class RateLimiter(bytesPerSecond: Long = 0) {
    /** 0이면 제한하지 않는다. */
    @Volatile
    var bytesPerSecond: Long = bytesPerSecond
        set(value) {
            synchronized(this) {
                field = value
                nextFree = System.nanoTime()
            }
        }

    private var nextFree = System.nanoTime()

    /** [bytes]를 쓴 대가로 기다린다. [cancelled]가 참이 되거나 제한이 풀리면 바로 돌아온다. */
    fun acquire(bytes: Int, cancelled: () -> Boolean) {
        var wait = reserve(bytes)
        while (wait > 0 && bytesPerSecond > 0 && !cancelled()) {
            val slice = minOf(wait, MAX_SLICE_NANOS)
            Thread.sleep(slice / 1_000_000, (slice % 1_000_000).toInt())
            wait -= slice
        }
    }

    @Synchronized
    private fun reserve(bytes: Int): Long {
        val rate = bytesPerSecond
        if (rate <= 0) return 0
        val now = System.nanoTime()
        if (nextFree - now < 0) nextFree = now
        nextFree += (bytes * 1_000_000_000.0 / rate).toLong()
        return nextFree - now
    }

    private companion object {
        const val MAX_SLICE_NANOS = 100_000_000L
    }
}
