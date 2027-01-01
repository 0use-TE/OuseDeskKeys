package io.github.ouse.deskkeys;

import org.junit.Test;
import static org.junit.Assert.*;

public class UpdatePolicyTest {
    @Test public void backsOffOnlyAfterFailure() {
        assertEquals(86400000L, UpdatePolicy.delay(0));
        assertEquals(300000L, UpdatePolicy.delay(1));
        assertEquals(21600000L, UpdatePolicy.delay(99));
        assertEquals(0, UpdatePolicy.remaining(10, 20, 0));
        assertEquals(0, UpdatePolicy.remaining(300010, 10, 1));
    }

    @Test public void rejectsTruncatedOrUnrelatedRanges() {
        assertTrue(UpdatePolicy.resume(206, "bytes 10-99/100", 10, 100));
        assertFalse(UpdatePolicy.resume(200, null, 10, 100));
        assertFalse(UpdatePolicy.resume(206, "bytes 11-99/100", 10, 100));
        assertFalse(UpdatePolicy.resume(206, "bytes 10-90/100", 10, 100));
    }
}
