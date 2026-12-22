package com.rawsmusic.ui.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.rawsmusic.R
import com.rawsmusic.core.common.ui.AppNoticeBus
import com.rawsmusic.core.common.ui.AppNoticeIcon
import com.rawsmusic.module.player.dsp.GraphicEQController
import com.rawsmusic.module.player.dsp.PEQFilter
import top.yukonga.miuix.kmp.basic.DropdownEntry
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.SliderDefaults
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.VerticalSlider
import top.yukonga.miuix.kmp.preference.SliderPreference
import com.rawsmusic.core.ui.widget.RawWindowDropdownPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.abs
import kotlin.math.roundToInt

private val graphicEqBandCounts = listOf(10, 31, 40)
private const val GRAPHIC_EQ_MIN_GAIN = -12f
private const val GRAPHIC_EQ_MAX_GAIN = 12f

/**
 * MIUIX graphic equalizer content shared by the workspace and the legacy route.
 *
 * Band-count and preset selectors use window-level MIUIX dropdown preferences so
 * they work inside the pager workspace without a MIUIX Scaffold overlay host. The
 * frequency bands remain one horizontally scrollable bank of vertical sliders.
 */
@Composable
internal fun GraphicEqualizerSettingsContent(
    controller: GraphicEQController?,
    showSectionHeader: Boolean = true
) {
    if (showSectionHeader) {
        SectionHeader(stringResource(R.string.settings_effects_graphic_eq_title))
    }

    if (controller == null) {
        SettingsCard {
            SwitchPreference(
                title = stringResource(R.string.settings_effects_graphic_eq_title),
                summary = stringResource(R.string.settings_graphic_eq_engine_unavailable),
                checked = false,
                enabled = false,
                onCheckedChange = {}
            )
        }
        return
    }

    val context = LocalContext.current
    val enabled by controller.isEnabled.collectAsState()
    val bandCount by controller.bandCount.collectAsState()
    val preampDb by controller.preamp.collectAsState()
    val autoHeadroomReduction by controller.autoHeadroomReduction.collectAsState()
    val gains by controller.gains.collectAsState()
    val presetName by controller.presetName.collectAsState()
    val presets by controller.presets.collectAsState()
    val userPresets by controller.userPresets.collectAsState()
    val frequencies = PEQFilter.defaultFreqsForCount(bandCount).toList()
    var showSavePresetDialog by remember { mutableStateOf(false) }
    var showManagePresetsDialog by remember { mutableStateOf(false) }

    SettingsCard {
        SwitchPreference(
            title = stringResource(R.string.settings_effects_graphic_eq_title),
            summary = stringResource(
                R.string.settings_graphic_eq_summary,
                bandCount,
                localizedGraphicPresetName(presetName)
            ),
            checked = enabled,
            onCheckedChange = controller::setEnabled
        )

        ExpandableEffectContent(enabled = enabled) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp)
            ) {
                EqSliderPreference(
                    title = stringResource(R.string.settings_peq_preamp),
                    summary = if (autoHeadroomReduction > 0.05f) {
                        stringResource(R.string.settings_peq_auto_headroom_active, autoHeadroomReduction)
                    } else {
                        stringResource(R.string.settings_graphic_eq_preamp_desc)
                    },
                    valueText = stringResource(
                        R.string.settings_db_value_signed_one_decimal,
                        preampDb
                    ),
                    value = preampDb.coerceIn(GRAPHIC_EQ_MIN_GAIN, GRAPHIC_EQ_MAX_GAIN),
                    onValueChange = controller::setPreamp,
                    valueRange = GRAPHIC_EQ_MIN_GAIN..GRAPHIC_EQ_MAX_GAIN,
                    steps = 47,
                    hapticEffect = SliderDefaults.SliderHapticEffect.Step,
                    inputInitialText = String.format(java.util.Locale.US, "%.1f", preampDb),
                    inputUnit = "dB",
                    inputMin = GRAPHIC_EQ_MIN_GAIN,
                    inputMax = GRAPHIC_EQ_MAX_GAIN,
                    onDirectValueConfirm = controller::setPreamp,
                )

                GraphicEqDropdownPreference(
                    title = stringResource(R.string.settings_peq_band_count),
                    summary = stringResource(R.string.settings_graphic_eq_band_count_dropdown_desc),
                    entries = graphicEqBandCounts.map { count ->
                        GraphicEqDropdownEntry(
                            key = "bands-$count",
                            title = stringResource(R.string.settings_peq_band_count_value, count),
                            selected = bandCount == count,
                            onClick = { controller.setBandCount(count) }
                        )
                    }
                )

                GraphicEqDropdownPreference(
                    title = stringResource(R.string.settings_graphic_eq_presets),
                    summary = stringResource(
                        R.string.settings_graphic_eq_preset_dropdown_desc,
                        localizedGraphicPresetName(presetName)
                    ),
                    entries = presets.map { preset ->
                        GraphicEqDropdownEntry(
                            key = "preset-${if (preset.isBuiltIn) "builtin" else "user"}-${preset.name}",
                            title = if (preset.isBuiltIn) localizedGraphicPresetName(preset.name) else preset.name,
                            summary = if (preset.isBuiltIn) {
                                stringResource(
                                    R.string.settings_peq_band_count_value,
                                    preset.bandCount
                                )
                            } else {
                                stringResource(
                                    R.string.settings_eq_user_preset_badge,
                                    preset.bandCount
                                )
                            },
                            selected = presetName == preset.name,
                            onClick = { controller.applyPreset(preset) }
                        )
                    }
                )

                SectionHeader(stringResource(R.string.settings_graphic_eq_frequency_bands))
                GraphicEqVerticalBandBank(
                    frequencies = frequencies,
                    gains = gains,
                    onGainChange = controller::setGain,
                    onResetBand = controller::resetBand
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (userPresets.isNotEmpty()) {
                        TextButton(
                            text = stringResource(R.string.settings_eq_manage_user_presets),
                            onClick = { showManagePresetsDialog = true }
                        )
                    }
                    TextButton(
                        text = stringResource(R.string.settings_eq_save_user_preset),
                        onClick = { showSavePresetDialog = true }
                    )
                    TextButton(
                        text = stringResource(R.string.settings_graphic_eq_reset_flat),
                        onClick = controller::resetToFlat
                    )
                }
            }
        }
    }

    if (showSavePresetDialog) {
        SaveUserEqPresetDialog(
            initialName = if (presetName != "Custom" && presetName != "Normal") presetName else "",
            onSave = { name ->
                if (controller.saveUserPreset(name)) {
                    AppNoticeBus.post(
                        message = context.getString(R.string.settings_eq_user_preset_saved, name.trim()),
                        icon = AppNoticeIcon.EQUALIZER,
                    )
                }
                showSavePresetDialog = false
            },
            onDismiss = { showSavePresetDialog = false },
        )
    }

    if (showManagePresetsDialog) {
        ManageUserEqPresetsDialog(
            items = userPresets.map { preset ->
                UserEqPresetListItem(
                    name = preset.name,
                    summary = stringResource(R.string.settings_eq_user_preset_badge, preset.bandCount),
                )
            },
            onApply = { name ->
                val target = userPresets.firstOrNull { it.name == name }
                if (target != null) {
                    controller.applyPreset(target)
                    AppNoticeBus.post(
                        message = context.getString(R.string.settings_eq_user_preset_applied, target.name),
                        icon = AppNoticeIcon.EQUALIZER,
                    )
                }
                showManagePresetsDialog = false
            },
            onDelete = { name ->
                if (controller.deleteUserPreset(name)) {
                    AppNoticeBus.post(
                        message = context.getString(R.string.settings_eq_user_preset_deleted, name),
                        icon = AppNoticeIcon.EQUALIZER,
                    )
                }
            },
            onDismiss = { showManagePresetsDialog = false },
        )
    }
}

internal data class UserEqPresetListItem(
    val name: String,
    val summary: String,
)

@Composable
internal fun SaveUserEqPresetDialog(
    initialName: String,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val dialogShape = RoundedCornerShape(22.dp)
    var text by remember(initialName) { mutableStateOf(initialName) }

    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .widthIn(min = 300.dp, max = 420.dp)
                .clip(dialogShape)
                .background(colors.surface)
                .border(0.6.dp, colors.outline.copy(alpha = 0.22f), dialogShape)
                .padding(horizontal = 20.dp, vertical = 18.dp),
        ) {
            Text(
                text = stringResource(R.string.settings_eq_save_user_preset),
                color = colors.onSurface,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.settings_eq_save_user_preset_summary),
                color = colors.onSurfaceVariantSummary,
                fontSize = 12.sp,
            )
            Spacer(Modifier.height(14.dp))
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                singleLine = true,
                placeholder = {
                    Text(
                        text = stringResource(R.string.settings_eq_preset_name_hint),
                        color = colors.onSurfaceVariantSummary,
                        fontSize = 14.sp,
                    )
                },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(16.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    text = stringResource(R.string.settings_eq_dialog_cancel),
                    onClick = onDismiss,
                )
                Spacer(Modifier.width(8.dp))
                TextButton(
                    text = stringResource(R.string.settings_eq_dialog_save),
                    enabled = text.trim().isNotEmpty(),
                    onClick = { onSave(text.trim()) },
                )
            }
        }
    }
}

@Composable
internal fun ManageUserEqPresetsDialog(
    items: List<UserEqPresetListItem>,
    onApply: (String) -> Unit,
    onDelete: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val dialogShape = RoundedCornerShape(22.dp)

    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .widthIn(min = 310.dp, max = 440.dp)
                .clip(dialogShape)
                .background(colors.surface)
                .border(0.6.dp, colors.outline.copy(alpha = 0.22f), dialogShape)
                .padding(horizontal = 20.dp, vertical = 18.dp),
        ) {
            Text(
                text = stringResource(R.string.settings_eq_manage_user_presets),
                color = colors.onSurface,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(12.dp))
            if (items.isEmpty()) {
                Text(
                    text = stringResource(R.string.settings_eq_user_presets_empty),
                    color = colors.onSurfaceVariantSummary,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(vertical = 16.dp),
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items.forEach { item ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(colors.onSurface.copy(alpha = 0.045f))
                                .clickable { onApply(item.name) }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.name,
                                    color = colors.onSurface,
                                    fontSize = 14.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = item.summary,
                                    color = colors.onSurfaceVariantSummary,
                                    fontSize = 11.5.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            TextButton(
                                text = stringResource(R.string.settings_eq_dialog_delete),
                                onClick = { onDelete(item.name) },
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(
                    text = stringResource(R.string.settings_eq_dialog_close),
                    onClick = onDismiss,
                )
            }
        }
    }
}

private data class GraphicEqDropdownEntry(
    val key: String,
    val title: String,
    val summary: String? = null,
    val selected: Boolean = false,
    val onClick: () -> Unit
)

@Composable
private fun GraphicEqDropdownPreference(
    title: String,
    summary: String,
    entries: List<GraphicEqDropdownEntry>
) {
    val dropdownEntry = remember(entries) {
        DropdownEntry(
            items = entries.map { item ->
                DropdownItem(
                    text = item.title,
                    summary = item.summary,
                    selected = item.selected,
                    onClick = item.onClick
                )
            }
        )
    }

    RawWindowDropdownPreference(
        entry = dropdownEntry,
        title = title,
        summary = summary,
        enabled = entries.isNotEmpty(),
        showValue = entries.any { it.selected },
        maxHeight = 430.dp,
        collapseOnSelection = true
    )
}

@Composable
private fun GraphicEqVerticalBandBank(
    frequencies: List<Float>,
    gains: List<Float>,
    onGainChange: (Int, Float) -> Unit,
    onResetBand: (Int) -> Unit
) {
    val colors = MiuixTheme.colorScheme
    val guideColor = colors.outline.copy(alpha = 0.18f)

    // Keep the slider bank directly on the page instead of wrapping it in another
    // surface card. This leaves more horizontal room for bands while retaining the
    // shared dB scale and zero-reference guide.
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(278.dp)
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(204.dp)
                .padding(start = 34.dp, end = 4.dp, top = 47.dp)
        ) {
            drawLine(
                color = guideColor,
                start = Offset(0f, size.height / 2f),
                end = Offset(size.width, size.height / 2f),
                strokeWidth = 1.dp.toPx()
            )
        }

        Row(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .width(34.dp)
                    .height(238.dp)
                    .padding(top = 41.dp, bottom = 17.dp),
                verticalArrangement = Arrangement.SpaceBetween,
                horizontalAlignment = Alignment.End
            ) {
                Text(
                    text = "+12",
                    color = colors.onSurfaceVariantSummary,
                    fontSize = 9.sp,
                    modifier = Modifier.padding(end = 2.dp)
                )
                Text(
                    text = "0",
                    color = colors.onSurfaceVariantSummary,
                    fontSize = 9.sp,
                    modifier = Modifier.padding(end = 2.dp)
                )
                Text(
                    text = "-12",
                    color = colors.onSurfaceVariantSummary,
                    fontSize = 9.sp,
                    modifier = Modifier.padding(end = 2.dp)
                )
            }

            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(278.dp),
                contentPadding = PaddingValues(start = 0.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(0.dp),
                verticalAlignment = Alignment.Top
            ) {
                itemsIndexed(
                    items = gains,
                    key = { index, _ -> index }
                ) { index, gain ->
                    GraphicEqVerticalBand(
                        frequency = frequencies.getOrElse(index) { 1000f },
                        gain = gain,
                        onGainChange = { onGainChange(index, it) },
                        onReset = { onResetBand(index) }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GraphicEqVerticalBand(
    frequency: Float,
    gain: Float,
    onGainChange: (Float) -> Unit,
    onReset: () -> Unit
) {
    val colors = MiuixTheme.colorScheme
    var showInputDialog by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier.width(44.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = stringResource(R.string.settings_db_value_signed_one_decimal, gain),
            color = if (abs(gain) >= 0.05f) colors.primary else colors.onSurfaceVariantSummary,
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
            maxLines = 1,
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(
                    onClick = onReset,
                    onDoubleClick = { showInputDialog = true },
                )
                .padding(vertical = 4.dp)
        )

        VerticalSlider(
            value = gain.coerceIn(GRAPHIC_EQ_MIN_GAIN, GRAPHIC_EQ_MAX_GAIN),
            onValueChange = onGainChange,
            modifier = Modifier.height(196.dp),
            valueRange = GRAPHIC_EQ_MIN_GAIN..GRAPHIC_EQ_MAX_GAIN,
            steps = 47,
            width = 26.dp,
            hapticEffect = SliderDefaults.SliderHapticEffect.Step,
            showKeyPoints = false
        )

        Text(
            text = graphicFrequencyLabel(frequency),
            color = colors.onSurfaceVariantSummary,
            fontSize = 10.sp,
            lineHeight = 12.sp,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp)
        )
    }

    if (showInputDialog) {
        EqNumericInputDialog(
            title = "${graphicFrequencyLabel(frequency)} · ${stringResource(R.string.settings_peq_gain)}",
            initialValue = String.format(java.util.Locale.US, "%.1f", gain),
            minValue = GRAPHIC_EQ_MIN_GAIN,
            maxValue = GRAPHIC_EQ_MAX_GAIN,
            unit = "dB",
            onConfirm = { newValue ->
                onGainChange(newValue.coerceIn(GRAPHIC_EQ_MIN_GAIN, GRAPHIC_EQ_MAX_GAIN))
                showInputDialog = false
            },
            onDismiss = { showInputDialog = false },
        )
    }
}

/**
 * 均衡器通用数值滑块条目：视觉对齐 Miuix `SliderPreference`，
 * 右上角数值文字支持双击直接弹出精确输入弹窗。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun EqSliderPreference(
    title: String,
    summary: String,
    valueText: String,
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int = 0,
    hapticEffect: SliderDefaults.SliderHapticEffect = SliderDefaults.SliderHapticEffect.None,
    inputInitialText: String,
    inputUnit: String,
    inputMin: Float,
    inputMax: Float,
    onDirectValueConfirm: (Float) -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    var showInputDialog by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                Text(
                    text = title,
                    color = colors.onSurface,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (summary.isNotBlank()) {
                    Text(
                        text = summary,
                        color = colors.onSurfaceVariantSummary,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
            Text(
                text = valueText,
                color = colors.primary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .combinedClickable(
                        onClick = {},
                        onDoubleClick = { showInputDialog = true },
                    )
                    .padding(horizontal = 6.dp, vertical = 4.dp),
            )
        }
        Spacer(Modifier.height(6.dp))
        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onValueChange,
            valueRange = valueRange,
            steps = steps,
            hapticEffect = hapticEffect,
            modifier = Modifier.fillMaxWidth(),
        )
    }

    if (showInputDialog) {
        EqNumericInputDialog(
            title = title,
            initialValue = inputInitialText,
            minValue = inputMin,
            maxValue = inputMax,
            unit = inputUnit,
            onConfirm = { raw ->
                onDirectValueConfirm(raw.coerceIn(inputMin, inputMax))
                showInputDialog = false
            },
            onDismiss = { showInputDialog = false },
        )
    }
}

/**
 * 均衡器通用精确数值输入弹窗：兼容正负号、小数点与中文输入法全角符号。
 */
@Composable
internal fun EqNumericInputDialog(
    title: String,
    initialValue: String,
    minValue: Float,
    maxValue: Float,
    unit: String,
    onConfirm: (Float) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val dialogShape = RoundedCornerShape(22.dp)
    var text by remember(initialValue) { mutableStateOf(initialValue) }
    var isError by remember { mutableStateOf(false) }

    val minText = remember(minValue) { formatBoundText(minValue) }
    val maxText = remember(maxValue) { formatBoundText(maxValue) }

    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .widthIn(min = 280.dp, max = 380.dp)
                .clip(dialogShape)
                .background(colors.surface)
                .border(0.6.dp, colors.outline.copy(alpha = 0.22f), dialogShape)
                .padding(horizontal = 20.dp, vertical = 18.dp),
        ) {
            Text(
                text = title,
                color = colors.onSurface,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.settings_eq_numeric_input_range, minText, maxText, unit),
                color = colors.onSurfaceVariantSummary,
                fontSize = 12.sp,
            )
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = text,
                onValueChange = {
                    text = it
                    isError = false
                },
                singleLine = true,
                isError = isError,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                suffix = if (unit.isNotBlank()) {
                    { Text(text = unit, color = colors.onSurfaceVariantSummary, fontSize = 13.sp) }
                } else {
                    null
                },
                supportingText = if (isError) {
                    { Text(text = stringResource(R.string.settings_eq_numeric_input_invalid), fontSize = 11.sp) }
                } else {
                    null
                },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(16.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    text = stringResource(R.string.settings_eq_dialog_cancel),
                    onClick = onDismiss,
                )
                Spacer(Modifier.width(8.dp))
                TextButton(
                    text = stringResource(R.string.settings_eq_numeric_input_confirm),
                    onClick = {
                        val parsed = text
                            .trim()
                            .replace("＋", "+")
                            .replace("－", "-")
                            .replace("—", "-")
                            .replace(",", ".")
                            .toFloatOrNull()
                        if (parsed != null && parsed.isFinite()) {
                            onConfirm(parsed.coerceIn(minValue, maxValue))
                        } else {
                            isError = true
                        }
                    },
                )
            }
        }
    }
}

private fun formatBoundText(value: Float): String {
    val intVal = value.roundToInt()
    return if (abs(value - intVal) < 0.001f) {
        intVal.toString()
    } else {
        String.format(java.util.Locale.US, "%.2f", value).trimEnd('0').trimEnd('.')
    }
}

@Composable
private fun localizedGraphicPresetName(name: String): String = when (name) {
    "Normal" -> stringResource(R.string.settings_graphic_eq_preset_normal)
    "Deep & Airy" -> stringResource(R.string.settings_graphic_eq_preset_deep_airy)
    "Pop" -> stringResource(R.string.settings_graphic_eq_preset_pop)
    "Rock" -> stringResource(R.string.settings_graphic_eq_preset_rock)
    "Jazz" -> stringResource(R.string.settings_graphic_eq_preset_jazz)
    "Classical" -> stringResource(R.string.settings_graphic_eq_preset_classical)
    "Bass Boost" -> stringResource(R.string.settings_graphic_eq_preset_bass_boost)
    "Treble Boost" -> stringResource(R.string.settings_graphic_eq_preset_treble_boost)
    "Vocal" -> stringResource(R.string.settings_graphic_eq_preset_vocal)
    "Electronic" -> stringResource(R.string.settings_graphic_eq_preset_electronic)
    "Acoustic" -> stringResource(R.string.settings_graphic_eq_preset_acoustic)
    "Custom" -> stringResource(R.string.settings_graphic_eq_preset_custom)
    else -> name
}

@Composable
private fun graphicFrequencyLabel(frequency: Float): String {
    return if (frequency >= 1000f) {
        val khz = frequency / 1000f
        if (abs(khz - khz.roundToInt()) < 0.05f) {
            stringResource(R.string.settings_graphic_eq_frequency_khz_integer, khz.roundToInt())
        } else {
            stringResource(R.string.settings_graphic_eq_frequency_khz_decimal, khz)
        }
    } else {
        stringResource(R.string.settings_hz_value, frequency.roundToInt())
    }
}
