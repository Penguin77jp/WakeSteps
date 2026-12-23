package com.wakesteps.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.wakesteps.SleepQuestion
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId

/* 夜の画面と朝の質問の見た目を確かめるプレビュー（debug ビルドだけ）。端末の記録は読まない。 */

private val previewNow = LocalDate.of(2026, 12, 10).atTime(1, 30).atZone(ZoneId.systemDefault()).toInstant()

@Preview(name = "夜・決める画面", widthDp = 360, heightDp = 640, fontScale = 1.3f)
@Composable
private fun NightAskPreview() = NightAskScreen(
    previewNow, previewNow.plus(Duration.ofMinutes(510)), 30, 60, onFree = {}, onPlan = {}, onSkip = {}
)

@Preview(name = "夜・終わりの声かけ", widthDp = 360, heightDp = 640)
@Composable
private fun NightStopPreview() = NightStopScreen(4_000, onQuit = {}, onExtend = {})

@Preview(name = "夜・おやすみなさい", widthDp = 360, heightDp = 640, fontScale = 1.3f)
@Composable
private fun GoodnightPreview() = GoodnightScreen(onUndo = {})

@Preview(name = "朝の1問", widthDp = 360)
@Composable
private fun SleepQuestionPreview() = SleepQuestionCard(
    SleepQuestion.of(
        LocalDate.of(2026, 12, 10), previewNow.plus(Duration.ofHours(2)), previewNow.plus(Duration.ofMinutes(510)),
        previewNow.plus(Duration.ofMinutes(140)), Duration.ZERO, 30
    ), DayPalette, onAnswer = {}
)
