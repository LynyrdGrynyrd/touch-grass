package com.andebugulin.nfcguard.ui.schedules

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import java.util.Locale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.andebugulin.nfcguard.R
import com.andebugulin.nfcguard.ui.GrassPalette.Cream
import com.andebugulin.nfcguard.ui.GrassPalette.Fog
import com.andebugulin.nfcguard.ui.GrassPalette.Lime
import com.andebugulin.nfcguard.ui.GrassPalette.Moss
import com.andebugulin.nfcguard.ui.GrassPalette.Night
import com.andebugulin.nfcguard.ui.GrassPalette.Panel
import com.andebugulin.nfcguard.ui.TestTags
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

@Composable
fun ModernTimePickerDialog(
    initialHour: Int,
    initialMinute: Int,
    onDismiss: () -> Unit,
    onConfirm: (Int, Int) -> Unit
) {
    var hour by rememberSaveable { mutableIntStateOf(initialHour) }
    var minute by rememberSaveable { mutableIntStateOf(initialMinute) }
    var selectingHour by rememberSaveable { mutableStateOf(true) }

    fun step(delta: Int) {
        if (selectingHour) hour = (hour + delta + 24) % 24
        else minute = (minute + delta + 60) % 60
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                onClick = { onConfirm(hour, minute) },
                modifier = Modifier.testTag(TestTags.TimePicker.SET)
            ) {
                Text(stringResource(R.string.sched_set), fontWeight = FontWeight.Bold, letterSpacing = 1.sp, color = Lime)
            }
        },
        dismissButton = {
            TextButton(
                modifier = Modifier.testTag(TestTags.TimePicker.CANCEL), onClick = onDismiss
            ) {
                Text(stringResource(R.string.home_cancel), color = Fog, letterSpacing = 1.sp)
            }
        },
        title = {
            Text(
                if (selectingHour) stringResource(R.string.sched_select_hour) else stringResource(R.string.sched_select_minute),
                fontWeight = FontWeight.Bold,
                color = Cream, fontSize = 18.sp
            )
        },
        text = {
            // Precise single-step adjustments are also available to keyboard and TalkBack users.
            val scale = LocalDensity.current.fontScale
            val digitSize = (34 / scale.coerceAtLeast(1f)).sp
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        onClick = { selectingHour = true },
                        modifier = Modifier.heightIn(min = 48.dp).testTag(TestTags.TimePicker.HOUR_FIELD).semantics {
                            selected = selectingHour
                            liveRegion = LiveRegionMode.Polite
                        },
                        color = if (selectingHour) Lime else Moss,
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Text(
                            String.format(Locale.getDefault(Locale.Category.FORMAT), "%02d", hour),
                            fontSize = digitSize,
                            fontWeight = FontWeight.Bold,
                            color = if (selectingHour) Night else Cream,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                        )
                    }
                    Text(":", fontSize = digitSize, modifier = Modifier.padding(horizontal = 8.dp))
                    Surface(
                        onClick = { selectingHour = false },
                        modifier = Modifier.heightIn(min = 48.dp).testTag(TestTags.TimePicker.MINUTE_FIELD).semantics {
                            selected = !selectingHour
                            liveRegion = LiveRegionMode.Polite
                        },
                        color = if (!selectingHour) Lime else Moss,
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Text(
                            String.format(Locale.getDefault(Locale.Category.FORMAT), "%02d", minute),
                            fontSize = digitSize,
                            fontWeight = FontWeight.Bold,
                            color = if (!selectingHour) Night else Cream,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                        )
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    IconButton(onClick = { step(-1) }) {
                        Icon(Icons.Default.Remove, stringResource(R.string.schedule_earlier), tint = Lime)
                    }
                    IconButton(onClick = { step(1) }) {
                        Icon(Icons.Default.Add, stringResource(R.string.schedule_later), tint = Lime)
                    }
                }
                if (selectingHour) {
                    ClockFace(
                        value = hour,
                        maxValue = 23,
                        onValueChange = { hour = it }
                    )
                } else {
                    ClockFace(
                        value = minute,
                        maxValue = 59,
                        onValueChange = { minute = it },
                        displayStep = 5
                    )
                }
            }
        },
        containerColor = Panel,
        tonalElevation = 0.dp,
        shape = RoundedCornerShape(24.dp)
    )
}

/**
 * The clock value at [position] within a face of [size].
 *
 * Rounds to the nearest mark rather than truncating, so each number's
 * catchment is centred on its own label. Truncating put the band between a
 * label and the next one — harmless while the face was drag-only, because the
 * indicator snaps and the user keeps adjusting, but wrong the moment a tap
 * commits in one shot: a press on "3" would have set 2.
 */
private fun valueForPosition(position: Offset, size: IntSize, maxValue: Int): Int {
    val x = position.x - size.width / 2f
    val y = position.y - size.height / 2f

    var angle = atan2(y, x) * 180 / PI + 90
    if (angle < 0) angle += 360

    val slots = maxValue + 1
    return ((angle / 360.0) * slots).roundToInt() % slots
}

@Composable
fun ClockFace(
    value: Int,
    maxValue: Int,
    onValueChange: (Int) -> Unit,
    displayStep: Int = 1
) {
    val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    Box(
        modifier = Modifier
            .size(220.dp)
            // Tapping a number is what most people try first, so the face
            // accepts a tap as well as a drag. Two pointerInput blocks: a
            // single block runs one detector, which would swallow the gesture.
            .pointerInput(maxValue) {
                detectTapGestures { position ->
                    onValueChange(valueForPosition(position, size, maxValue))
                }
            }
            .pointerInput(maxValue) {
                detectDragGestures { change, _ ->
                    onValueChange(valueForPosition(change.position, size, maxValue))
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(220.dp)
                .clip(CircleShape)
                .background(Moss)
        )

        (0..maxValue step displayStep).forEach { num ->
            val angle = (num.toDouble() / (maxValue + 1)) * 360 - 90
            val radius = 90.0
            val x = (cos(angle * PI / 180) * radius).toFloat()
            val y = (sin(angle * PI / 180) * radius).toFloat()

            Box(
                modifier = Modifier.absoluteOffset(x.dp, y.dp).testTag(TestTags.TimePicker.mark(num)),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    num.toString(),
                    fontSize = (14 / scale).sp,
                    color = if (num == value) Cream else Fog,
                    fontWeight = if (num == value) FontWeight.Bold else FontWeight.Normal
                )
            }
        }

        val selectedAngle = (value.toDouble() / (maxValue + 1)) * 360 - 90
        val indicatorRadius = 80.0
        val indicatorX = (cos(selectedAngle * PI / 180) * indicatorRadius).toFloat()
        val indicatorY = (sin(selectedAngle * PI / 180) * indicatorRadius).toFloat()

        Box(
            modifier = Modifier
                .absoluteOffset(indicatorX.dp, indicatorY.dp)
                .size(40.dp)
                .clip(CircleShape)
                .background(Lime),
            contentAlignment = Alignment.Center
        ) {
            Text(
                value.toString(),
                fontSize = (16 / scale).sp,
                fontWeight = FontWeight.Bold,
                color = Night
            )
        }
    }
}
