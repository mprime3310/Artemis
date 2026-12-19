package com.artemis.vcam.ui.components

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.input.KeyboardType
import com.artemis.vcam.model.FramingParameter
import com.artemis.vcam.R
import com.artemis.vcam.model.FramingState
import kotlin.math.roundToInt

@Composable
fun FramingSliders(
    state: State<FramingState>,
    enabled: Boolean,
    locks: Set<FramingParameter>,
    onToggleLock: (FramingParameter) -> Unit,
    onZoomChange: (Float) -> Unit,
    onRotationChange: (Float) -> Unit,
    onHorizontalChange: (Float) -> Unit,
    onVerticalChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val view = LocalView.current
    val zoom = state.select { it.zoom }
    val rotation = state.select { it.rotationDegrees }
    val horizontal = state.select { it.horizontal }
    val vertical = state.select { it.vertical }
    var wasSnapped by remember { mutableStateOf(FramingState.snapAngle(rotation.value).second) }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        CompactLabeledSlider(
            label = stringResource(R.string.slider_zoom),
            locked = FramingParameter.ZOOM in locks,
            onToggleLock = { onToggleLock(FramingParameter.ZOOM) },
            displayScale = 100f,
            unitSuffix = "%",
            valueState = zoom,
            valueRange = FramingState.MIN_ZOOM..FramingState.MAX_ZOOM,
            enabled = enabled,
            onValueChange = onZoomChange
        )
        CompactLabeledSlider(
            label = stringResource(R.string.slider_rotation),
            locked = FramingParameter.ROTATION in locks,
            onToggleLock = { onToggleLock(FramingParameter.ROTATION) },
            displayScale = 1f,
            onExactChange = onRotationChange,
            unitSuffix = "°",
            valueState = rotation,
            valueRange = 0f..360f,
            enabled = enabled,
            onValueChange = { raw ->
                val (snapped, isSnapped) = FramingState.snapAngle(raw, threshold = 3.5f)
                if (isSnapped && !wasSnapped) {
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                }
                wasSnapped = isSnapped
                onRotationChange(snapped)
            }
        )
        CompactLabeledSlider(
            label = stringResource(R.string.slider_horizontal),
            locked = FramingParameter.HORIZONTAL in locks,
            onToggleLock = { onToggleLock(FramingParameter.HORIZONTAL) },
            displayScale = 100f,
            unitSuffix = "%",
            valueState = horizontal,
            valueRange = -1f..1f,
            enabled = enabled,
            onValueChange = onHorizontalChange
        )
        CompactLabeledSlider(
            label = stringResource(R.string.slider_vertical),
            locked = FramingParameter.VERTICAL in locks,
            onToggleLock = { onToggleLock(FramingParameter.VERTICAL) },
            displayScale = 100f,
            unitSuffix = "%",
            valueState = vertical,
            valueRange = -1f..1f,
            enabled = enabled,
            onValueChange = onVerticalChange
        )
    }
}

@Composable
private fun CompactLabeledSlider(
    label: String,
    unitSuffix: String,
    valueState: State<Float>,
    valueRange: ClosedFloatingPointRange<Float>,
    enabled: Boolean,
    locked: Boolean,
    onToggleLock: () -> Unit,
    displayScale: Float,
    onExactChange: ((Float) -> Unit)? = null,
    onValueChange: (Float) -> Unit
) {
    var editing by remember { mutableStateOf(false) }
    var input by remember { mutableStateOf("") }
    if (editing && !locked && enabled) {
        val parsed = input.trim().replace(',', '.').toFloatOrNull()?.div(displayScale)
        val valid = parsed != null && parsed.isFinite() && parsed in valueRange
        AlertDialog(
            onDismissRequest = { editing = false },
            title = { Text(label) },
            text = {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    singleLine = true,
                    label = { Text(label) },
                    keyboardOptions = KeyboardOptions(keyboardType = if (valueRange.start < 0f) KeyboardType.Text else KeyboardType.Decimal),
                    isError = !valid,
                    supportingText = { Text(stringResource(R.string.framing_input_range,
                        (valueRange.start * displayScale).roundToInt(),
                        (valueRange.endInclusive * displayScale).roundToInt())) }
                )
            },
            confirmButton = {
                TextButton(enabled = valid, onClick = {
                    parsed?.let { (onExactChange ?: onValueChange)(it) }
                    editing = false
                }) { Text(stringResource(R.string.framing_apply)) }
            },
            dismissButton = {
                TextButton(onClick = { editing = false }) { Text(stringResource(android.R.string.cancel)) }
            }
        )
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(enabled = enabled && !locked, onClick = {
                    input = java.math.BigDecimal((valueState.value * displayScale).toString())
                        .setScale(2, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
                    editing = true
                }) {
                    val scaled = (valueState.value * displayScale).roundToInt()
                    Text("${if (unitSuffix == "°") scaled % 360 else scaled}$unitSuffix")
                }
                IconToggleButton(checked = locked, onCheckedChange = { onToggleLock() }) {
                    Icon(if (locked) Icons.Rounded.Lock else Icons.Rounded.LockOpen,
                        contentDescription = stringResource(
                            if (locked) R.string.framing_unlock else R.string.framing_lock, label))
                }
            }
        }
        Slider(
            value = valueState.value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onValueChange,
            valueRange = valueRange,
            enabled = enabled && !locked,
            modifier = Modifier.height(34.dp)
        )
    }
}
