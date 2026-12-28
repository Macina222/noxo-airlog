package pl.mzych.noxoairlog

import org.junit.Assert.assertEquals
import org.junit.Test

class TypedLimitTest {
    /** Deleting "45" goes through "4", which must not stay. */
    @Test fun emptyFieldKeepsTheLimitFromBefore() {
        assertEquals(4.0, typedLimit("4", 45.0), 0.0)
        for (nothing in listOf("", "0", "-1", ".", "abc")) assertEquals(45.0, typedLimit(nothing, 45.0), 0.0)
        assertEquals(0.05, typedLimit("0,05", 45.0), 0.0)
    }
}
