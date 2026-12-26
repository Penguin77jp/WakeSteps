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

    @Test fun guideDescribesExactlyTheSheetColumns() {
        val table = asset.lineSequence().dropWhile { !it.startsWith("| 列 |") }.drop(2)
            .takeWhile { it.startsWith("|") }.map { it.split("|")[1].trim().trim('`') }.toList()
        assertEquals(SheetLog.COLUMNS, table)
        listOf(
            "outdoor_goal", "total_success", "stumble_", "other_exercise_min", "steps_day", "week_active_min",
            "gym_count", "gym_end", "step_goal", "minutes_to_goal", "alarm_started_at", "freeze_used",
            "sleep_start", "steps_60min", "day_type", "source=", "ring_count", "gym_start"
        ).forEach { assertFalse("$it は log にない列です", asset.contains(it)) }
        assertFalse(Regex("\\brest_day\\b").containsMatchIn(asset))
        assertFalse(asset.contains("休止"))
    }

    @Test fun guideReflectsTheCurrentBehaviour() {
        assertTrue(asset.lineSequence().first().trim() == "guide_version: 10")
        assertTrue(asset.contains("05:00〜11:00"))
        assertTrue(asset.contains("睡眠の余裕"))
        assertTrue(asset.contains("phone_last_use"))
        assertTrue(asset.contains("自動で早めます"))
        assertTrue(asset.contains("止まりません"))
        // 廃止した項目は、提案しないよう伝える場面にしか出てこない。
        assertTrue(asset.lines().filter { it.contains("wake_steps") }.all { it.contains("廃止") })
    }
}
