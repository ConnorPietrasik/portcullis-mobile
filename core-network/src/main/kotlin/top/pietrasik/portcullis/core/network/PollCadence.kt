package top.pietrasik.portcullis.core.network

data class PollCadence(val wifi: Long, val cellular: Long) {

    fun millis(metering: Metering): Long = when (metering) {
        Metering.Unmetered -> wifi
        Metering.Metered -> cellular
    }
}

val POLL_CHOICES: List<Long> = listOf(
    1_000L,
    2_000L,
    3_000L,
    4_000L,
    5_000L,
    10_000L,
    15_000L,
    30_000L,
    60_000L,
    120_000L,
    300_000L,
)
