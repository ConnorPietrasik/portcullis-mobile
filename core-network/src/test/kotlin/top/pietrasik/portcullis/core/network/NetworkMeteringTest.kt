package top.pietrasik.portcullis.core.network

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * The decision itself. [NetworkMetering] is a callback around this, so the rule is worth pinning on
 * its own terms rather than only through a device.
 */
class NetworkMeteringTest {

    // The whole point of consulting both signals: a link claiming NOT_METERED over a radio still
    // spends a data cap, so the transport wins whatever the capability says.
    @Test
    fun `cellular is metered whatever the capability claims`() {
        assertEquals(Metering.Metered, meteringOf(cellular = true, unmetered = true))
        assertEquals(Metering.Metered, meteringOf(cellular = true, unmetered = false))
    }

    @Test
    fun `everything else follows the capability`() {
        assertEquals(Metering.Unmetered, meteringOf(cellular = false, unmetered = true))
        // A tethered hotspot and a link of unknown capability both bill, and both answer the same.
        assertEquals(Metering.Metered, meteringOf(cellular = false, unmetered = false))
    }
}
