package com.wakesteps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppUpdatesTest {
    @Test fun acceptsOnlyNumberedApkReleaseTags() {
        assertEquals(101, AppUpdates.releaseVersion("apk-101"))
        assertNull(AppUpdates.releaseVersion("v1.0.101"))
        assertNull(AppUpdates.releaseVersion("apk-0101"))
        assertNull(AppUpdates.releaseVersion("apk-101/beta"))
        assertNull(AppUpdates.releaseVersion("apk-99999999999"))
    }
}
