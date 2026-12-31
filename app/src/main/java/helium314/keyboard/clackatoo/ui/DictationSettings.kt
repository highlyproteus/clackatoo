// SPDX-License-Identifier: GPL-3.0-only

package helium314.keyboard.clackatoo.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import helium314.keyboard.clackatoo.assist.DictationPreferences
import helium314.keyboard.clackatoo.assist.DictationService
import helium314.keyboard.latin.R
import helium314.keyboard.latin.permissions.PermissionsUtil
import helium314.keyboard.latin.utils.NextScreenIcon
import helium314.keyboard.settings.Setting
import helium314.keyboard.settings.SettingsDestination
import helium314.keyboard.settings.SettingsWithoutKey
import helium314.keyboard.settings.preferences.Preference

/** Saving dictations, and the way to the saved ones; found by search and shown on the Voice typing screen. */
fun createDictationSettings(context: Context) = listOf(
    Setting(context, SettingsWithoutKey.SAVE_DICTATIONS, R.string.dictation_save, R.string.dictation_save_summary) {
        SaveDictationsSwitch(it)
    },
    // also there while saving is off: what was saved stays until the user deletes it
    Setting(context, SettingsWithoutKey.DICTATION_HISTORY, R.string.dictation_history, R.string.dictation_history_summary) {
        Preference(
            name = it.title,
            description = it.description,
            onClick = { SettingsDestination.navigateTo(SettingsDestination.DictationHistory) },
        ) { NextScreenIcon() }
    },
)

/**
 * The switch only goes on once Clackatoo may show its recording notification, because no saved dictation starts without
 * one: turning it on asks for the permission (Android 13 and later). If the user refuses, or switches notifications off
 * later, a row under the switch says what that means and leads to Android's settings for them.
 */
@Composable
private fun SaveDictationsSwitch(setting: Setting) {
    val ctx = LocalContext.current
    var enabled by remember { mutableStateOf(DictationPreferences.enabled(ctx)) }
    var notifications by remember { mutableStateOf(notificationsAllowed(ctx)) }
    var refused by rememberSaveable { mutableStateOf(false) } // the user tried to turn it on without notifications
    LifecycleResumeEffect(Unit) { // the user may come back from Android's settings
        notifications = notificationsAllowed(ctx)
        onPauseOrDispose { }
    }
    fun turnOn() {
        notifications = notificationsAllowed(ctx)
        refused = !notifications
        if (notifications) enabled = DictationPreferences.setEnabled(ctx, true)
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { turnOn() }
    SettingsRow(
        title = setting.title,
        subtitle = setting.description,
        modifier = Modifier.toggleable(enabled, role = Role.Switch) { on ->
            if (!on) enabled = DictationPreferences.setEnabled(ctx, false)
            else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && !PermissionsUtil.checkAllPermissionsGranted(ctx, Manifest.permission.POST_NOTIFICATIONS))
                permission.launch(Manifest.permission.POST_NOTIFICATIONS)
            else turnOn()
        },
    ) { Switch(checked = enabled, onCheckedChange = null) }
    if (!notifications && (enabled || refused))
        Preference(
            name = stringResource(R.string.dictation_notifications_off),
            description = stringResource(if (enabled) R.string.dictation_notifications_blocked else R.string.dictation_notifications_needed),
            onClick = { openNotificationSettings(ctx) },
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        ) { NextScreenIcon() }
}

/** What the recording service asks before it records: Clackatoo's notifications are on, and so is the channel of this one. */
private fun notificationsAllowed(context: Context): Boolean {
    val manager = NotificationManagerCompat.from(context)
    // no channel yet: nothing has been recorded, and the service will create it switched on (or Android is older than 8)
    val channel = manager.getNotificationChannelCompat(DictationService.CHANNEL)
    return manager.areNotificationsEnabled() && channel?.importance != NotificationManagerCompat.IMPORTANCE_NONE
}

private fun openNotificationSettings(context: Context) = context.startActivity(
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
    else Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
)
