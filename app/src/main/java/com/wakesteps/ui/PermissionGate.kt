package com.wakesteps.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wakesteps.Need

/** 起動時の許可の画面。すべて済むまでアプリの他の画面は出さない。次の1つを大きく、残りを下に並べる。 */
@Composable
internal fun PermissionGate(
    items: List<Pair<Need, Boolean>>,
    palette: Palette,
    onAllow: (Need) -> Unit,
    onAppInfo: () -> Unit
) {
    val next = items.firstOrNull { !it.second }?.first ?: return
    val left = items.count { !it.second }
    val scroll = rememberScrollState()
    LaunchedEffect(next) { scroll.animateScrollTo(0) }
    Box(Modifier.fillMaxSize().background(palette.background)) {
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(scroll).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text("あと${left}つの許可で使えます", color = palette.text, fontSize = 26.sp, fontWeight = FontWeight.Bold)
            Text("朝、確実に鳴らして起床を判定するために使います。", color = palette.muted, fontSize = 14.sp)
            Panel(palette, Modifier.fillMaxWidth()) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(next.label, color = palette.text, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    Text(next.why, color = palette.text, fontSize = 15.sp)
                    Text(next.how, color = palette.muted, fontSize = 13.sp)
                    Button(
                        onClick = { onAllow(next) }, modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp),
                        shape = RoundedCornerShape(18.dp), colors = accentButton(palette)
                    ) { Text("許可する", fontSize = 16.sp, fontWeight = FontWeight.Bold) }
                    if (next.restrictable) {
                        Text(
                            "オンにできないときは、アプリ情報の右上「︙」から「制限付き設定を許可」を選ぶと、オンにできます。",
                            color = palette.muted, fontSize = 12.sp
                        )
                        TextButton(onClick = onAppInfo) { Text("アプリ情報を開く", color = palette.highlight) }
                    }
                }
            }
            Column(Modifier.padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items.filter { it.first != next }.forEach { (need, granted) ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(
                            Modifier.size(24.dp).clip(CircleShape).background(if (granted) palette.accent else palette.track),
                            contentAlignment = Alignment.Center
                        ) {
                            if (granted) Icon(CheckIcon, contentDescription = "許可済み", tint = palette.onAccent, modifier = Modifier.size(16.dp))
                        }
                        Text(need.label, color = if (granted) palette.muted else palette.text, fontSize = 15.sp)
                    }
                }
            }
        }
    }
}
