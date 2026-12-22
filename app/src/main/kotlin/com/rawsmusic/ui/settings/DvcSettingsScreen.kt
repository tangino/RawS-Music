package com.rawsmusic.ui.settings

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rawsmusic.R
import com.rawsmusic.module.data.prefs.AppPreferences
import com.rawsmusic.module.player.AndroidDvcStatus
import com.rawsmusic.module.player.BluetoothAbsoluteVolumeState
import com.rawsmusic.module.player.DvcOutputRouteType
import com.rawsmusic.module.player.PlayerController
import top.yukonga.miuix.kmp.basic.SliderDefaults
import top.yukonga.miuix.kmp.preference.SliderPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun DvcSettingsScreen(
    onBack: () -> Unit,
    controller: PlayerController?,
) {
    var enabled by remember { mutableStateOf(AppPreferences.Player.androidDvcEnabled) }
    var disableOnBtAbsVol by remember {
        mutableStateOf(AppPreferences.Player.androidDvcDisableOnBluetoothAbsoluteVolume)
    }
    var autoHeadroomEnabled by remember {
        mutableStateOf(AppPreferences.Player.androidDvcAutoHeadroomEnabled)
    }
    var noDvcHeadroomDb by remember {
        mutableFloatStateOf(AppPreferences.Player.androidNoDvcHeadroomDb)
    }
    var dvcStatus by remember(controller) {
        mutableStateOf<AndroidDvcStatus?>(controller?.getAndroidDvcStatus())
    }

    fun refreshStatus() {
        dvcStatus = controller?.getAndroidDvcStatus()
    }

    SettingsPage(title = stringResource(R.string.settings_audio_dvc), onBack = onBack) {
        SettingsCard {
            SwitchPreference(
                title = stringResource(R.string.settings_dvc_enable_title),
                summary = stringResource(R.string.settings_dvc_enable_summary),
                checked = enabled,
                onCheckedChange = { checked ->
                    enabled = checked
                    controller?.setAndroidDvcEnabled(checked)
                        ?: run { AppPreferences.Player.androidDvcEnabled = checked }
                    refreshStatus()
                }
            )
            SwitchPreference(
                title = stringResource(R.string.settings_dvc_disable_bt_abs_vol_title),
                summary = stringResource(R.string.settings_dvc_disable_bt_abs_vol_summary),
                checked = disableOnBtAbsVol,
                onCheckedChange = { checked ->
                    disableOnBtAbsVol = checked
                    controller?.setAndroidDvcDisableOnBluetoothAbsoluteVolume(checked)
                        ?: run {
                            AppPreferences.Player.androidDvcDisableOnBluetoothAbsoluteVolume = checked
                        }
                    refreshStatus()
                }
            )
            SwitchPreference(
                title = stringResource(R.string.settings_dvc_auto_headroom_title),
                summary = stringResource(R.string.settings_dvc_auto_headroom_summary),
                checked = autoHeadroomEnabled,
                onCheckedChange = { checked ->
                    autoHeadroomEnabled = checked
                    AppPreferences.Player.androidDvcAutoHeadroomEnabled = checked
                    controller?.bassBoostController?.refreshAutoHeadroom()
                    refreshStatus()
                }
            )
        }

        dvcStatus?.let { status ->
            Spacer(Modifier.height(12.dp))
            SettingsCard {
                SectionHeader(stringResource(R.string.settings_dvc_status_section))
                Spacer(Modifier.height(4.dp))
                val routeLabel = stringResource(
                    when (status.outputRouteType) {
                        DvcOutputRouteType.SPEAKER ->
                            R.string.settings_dvc_route_speaker
                        DvcOutputRouteType.WIRED ->
                            R.string.settings_dvc_route_wired
                        DvcOutputRouteType.BLUETOOTH ->
                            R.string.settings_dvc_route_bluetooth
                        DvcOutputRouteType.USB ->
                            R.string.settings_dvc_route_usb
                        DvcOutputRouteType.HDMI ->
                            R.string.settings_dvc_route_hdmi
                        DvcOutputRouteType.OTHER ->
                            R.string.settings_dvc_route_other
                    }
                )
                val btAbsVolLabel = stringResource(
                    when (status.bluetoothAbsoluteVolumeState) {
                        BluetoothAbsoluteVolumeState.NOT_BLUETOOTH ->
                            R.string.settings_dvc_bt_abs_vol_not_bt
                        BluetoothAbsoluteVolumeState.DISABLED ->
                            R.string.settings_dvc_bt_abs_vol_disabled
                        BluetoothAbsoluteVolumeState.ENABLED ->
                            R.string.settings_dvc_bt_abs_vol_enabled
                        BluetoothAbsoluteVolumeState.UNKNOWN ->
                            R.string.settings_dvc_bt_abs_vol_unknown
                    }
                )
                Text(
                    text = stringResource(R.string.settings_dvc_status_route, routeLabel),
                    color = MiuixTheme.colorScheme.onSurface,
                    fontSize = 14.sp,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.settings_dvc_bt_abs_vol_status, btAbsVolLabel),
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    fontSize = 13.sp,
                )
            }
        }

        Spacer(Modifier.height(12.dp))

        SettingsCard {
            SectionHeader(stringResource(R.string.settings_dvc_headroom_section))
            Spacer(Modifier.height(4.dp))

            SliderPreference(
                title = stringResource(R.string.settings_dvc_no_dvc_headroom),
                summary = stringResource(R.string.settings_dvc_no_dvc_headroom_summary),
                valueText = stringResource(
                    R.string.settings_db_value_signed_one_decimal,
                    noDvcHeadroomDb,
                ),
                value = noDvcHeadroomDb,
                onValueChange = { value ->
                    noDvcHeadroomDb = value.coerceIn(-24f, 0f)
                    AppPreferences.Player.androidNoDvcHeadroomDb = noDvcHeadroomDb
                    controller?.setAndroidNoDvcHeadroomDb(noDvcHeadroomDb)
                    refreshStatus()
                },
                valueRange = -24f..0f,
                steps = 23,
                enabled = true,
                hapticEffect = SliderDefaults.SliderHapticEffect.Step,
            )

            val statusText = when {
                dvcStatus?.usbExclusive == true ->
                    stringResource(R.string.settings_dvc_status_usb_exclusive)
                dvcStatus?.active == true ->
                    stringResource(R.string.settings_dvc_status_active)
                dvcStatus?.requested == true && dvcStatus?.blockedByBluetoothAbsoluteVolume == true ->
                    stringResource(R.string.settings_dvc_status_blocked_bt_abs_vol, noDvcHeadroomDb)
                enabled && dvcStatus == null ->
                    stringResource(R.string.settings_dvc_status_active)
                else ->
                    stringResource(R.string.settings_dvc_status_no_dvc, noDvcHeadroomDb)
            }
            Text(
                text = statusText,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                fontSize = 13.sp,
            )
        }

        Spacer(Modifier.height(12.dp))

        SettingsCard {
            SectionHeader(stringResource(R.string.settings_dvc_behavior_section))
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.settings_audio_dvc_info),
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                fontSize = 13.sp,
                lineHeight = 20.sp,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.settings_dvc_usb_notice),
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                fontSize = 13.sp,
                lineHeight = 20.sp,
            )
        }
    }
}
