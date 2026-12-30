package com.rx8.dash.ui.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rx8.dash.ui.theme.LocalDashColors

@Composable
fun FuelRemainingReadout(levelPercent: Double?, litres: Double?, modifier: Modifier = Modifier) {
    val c = LocalDashColors.current
    val text = if (levelPercent == null || litres == null) {
        "FUEL REMAINING  --"
    } else {
        "FUEL REMAINING  ~${Fmt.num(litres, 1)} L  ·  ${Fmt.num(levelPercent, 0)}%"
    }
    Text(
        text = text,
        color = if (levelPercent != null && levelPercent <= LOW_FUEL_PERCENT) c.warning else c.textDim,
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

private const val LOW_FUEL_PERCENT = 10.0
