package com.wakesteps

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class GuideTest {
    private val asset = File("src/main/assets/muse_guide.md").readText(Charsets.UTF_8)
    private val url = "https://script.google.com/macros/s/abc/exec"

    @Test fun fillsEverySyncUrlPlaceholder() {
        val filled = WakeSheet.fillGuide(asset, url)
        assertFalse(filled.contains("{{SYNC_URL}}"))
        assertTrue(filled.contains("$url?action=read"))
        assertTrue(filled.contains("$url?action=propose"))
    }

    @Test fun dropsTrailingSeparatorsSoQueriesStayValid() {
        assertEquals("$url?action=read", WakeSheet.fillGuide("{{SYNC_URL}}?action=read", " $url/ "))
        assertEquals("$url?action=read", WakeSheet.fillGuide("{{SYNC_URL}}?action=read", "$url?"))
    }

    @Test fun guideStartsWithItsVersion() {
        assertTrue(asset.lineSequence().first().startsWith("guide_version:"))
    }

    @Test fun guideFitsInOneSheetCell() {
        // スプレッドシートの1セルは5万文字まで。
        assertTrue(WakeSheet.fillGuide(asset, url).length < 50_000)
    }
}
