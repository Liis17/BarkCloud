package com.barkfluff.BarkCloud.ui.files

import org.junit.Assert.*
import org.junit.Test

class CloudGridDurationTest {
    @Test fun knownDurationOnly() {
        for (n in listOf(null, 0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY)) assertNull(gridDuration(n))
        assertEquals("0:09", gridDuration(9.75))
        assertEquals("1:02", gridDuration(62.2))
        assertEquals("1:00:02", gridDuration(3602.0))
    }
}
