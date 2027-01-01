package nodomain.freeyourgadget.gadgetbridge.activities.debug

import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.SwitchPreferenceCompat
import nodomain.freeyourgadget.gadgetbridge.GBApplication
import nodomain.freeyourgadget.gadgetbridge.R
import nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.XiaomiConnectionDiagnostics
import nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.XiaomiRobustnessPolicy
import nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.services.XiaomiSystemService

/**
 * Shows the automatically recorded Xiaomi connection diagnostics, so
 * reconnect behaviour can be judged by opening this screen instead of
 * extracting and masking logs by hand.
 */
class XiaomiDebugFragment : AbstractDebugFragment() {
    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.debug_preferences_xiaomi, rootKey)

        onClick(PREF_SHARE) {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT,
                    getString(R.string.debug_xiaomi_share_subject))
                // The report body is intentionally fixed English (masked
                // diagnostic report); subject and chooser are resources.
                // Manual records and screen-only observations are not
                // part of the shared report.
                putExtra(Intent.EXTRA_TEXT, XiaomiConnectionDiagnostics.report())
            }
            startActivity(
                Intent.createChooser(intent,
                    getString(R.string.debug_xiaomi_share_title))
            )
        }

        // Phone-side alternatives for the three not-sent items
        // (DND sync, raise to wake, simple widgets / app layout).
        // Their watch commands rest on proto comments only, so
        // nothing is sent for them. DND: this switch is the
        // existing global notification filter the notification,
        // call and SMS receivers already read; while the phone's
        // Do Not Disturb suppresses a notification, it is then
        // not forwarded to the watch either. It does not change
        // any setting on the watch itself.
        findPreference<SwitchPreferenceCompat>(PREF_DND_ALT)?.apply {
            isChecked = GBApplication.getPrefs()
                .getBoolean(PREF_NOTIFICATION_FILTER, false)
            setOnPreferenceChangeListener { _, newValue ->
                GBApplication.getPrefs().preferences.edit()
                    .putBoolean(PREF_NOTIFICATION_FILTER, newValue as Boolean)
                    .apply()
                refresh()
                true
            }
        }
        // Raise to wake: record the desired window and the
        // desired sensitivity here and set the same values on
        // the watch by hand; the summary says where the
        // evidenced screen-on-on-notifications setting is.
        // Neither record is sent (no evidenced command).
        manualPreference(PREF_RAISE_WINDOW,
            XiaomiConnectionDiagnostics.MANUAL_RAISE_WINDOW) {
            XiaomiRobustnessPolicy.validRaiseToWakeWindow(it)
        }
        manualPreference(PREF_RAISE_SENSITIVITY,
            XiaomiConnectionDiagnostics.MANUAL_RAISE_SENSITIVITY) {
            XiaomiRobustnessPolicy.validRaiseToWakeSensitivity(it)
        }
        // App layout and simple widgets: record the desired
        // choices here ("not recorded" clears the record);
        // reordering and hiding display items (evidenced) is
        // the working alternative and lives in the device
        // settings. Neither choice is sent.
        manualListPreference(PREF_APP_LAYOUT,
            XiaomiConnectionDiagnostics.MANUAL_APP_LAYOUT,
            arrayOf(
                getString(R.string.debug_xiaomi_record_unset),
                getString(R.string.debug_xiaomi_app_layout_list),
                getString(R.string.debug_xiaomi_app_layout_grid)),
            arrayOf("", "list", "grid")) {
            XiaomiRobustnessPolicy.validAppLayoutChoice(it)
        }
        manualListPreference(PREF_SIMPLE_WIDGETS,
            XiaomiConnectionDiagnostics.MANUAL_SIMPLE_WIDGETS,
            arrayOf(
                getString(R.string.debug_xiaomi_record_unset),
                getString(R.string.debug_xiaomi_simple_widgets_on),
                getString(R.string.debug_xiaomi_simple_widgets_off)),
            arrayOf("", "on", "off")) {
            XiaomiRobustnessPolicy.validSimpleWidgetsChoice(it)
        }

        // Restored phone-only alternatives: no evidenced watch
        // path, nothing is sent for any of these.
        manualPreference(PREF_MANUAL_BP,
            XiaomiConnectionDiagnostics.MANUAL_BLOOD_PRESSURE) {
            XiaomiRobustnessPolicy.validManualBloodPressure(it)
        }
        manualPreference(PREF_MANUAL_CYCLE,
            XiaomiConnectionDiagnostics.MANUAL_CYCLE_START) {
            XiaomiRobustnessPolicy.cycleElapsedDays(it,
                java.time.LocalDate.now().toString()) >= 0
        }
        manualPreference(PREF_MANUAL_TRAVEL,
            XiaomiConnectionDiagnostics.MANUAL_TRAVEL_MINUTES) {
            XiaomiRobustnessPolicy.validManualTravelMinutes(it)
        }
        manualPreference(PREF_LINE_REPLY,
            XiaomiConnectionDiagnostics.MANUAL_LINE_REPLY) {
            XiaomiRobustnessPolicy.validLineReplyTemplate(it)
        }
        onClick(PREF_LINE_REPLY_COPY) {
            val template = XiaomiConnectionDiagnostics.manualRecord(
                XiaomiConnectionDiagnostics.MANUAL_LINE_REPLY)
            if (template.isNotEmpty()) {
                val cm = requireContext().getSystemService(
                    Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("line-reply", template))
            }
        }

        // Operation marker: one tap just before changing DND sync,
        // raise to wake or the app layout on the watch, so what
        // arrives afterwards can be attributed to that operation.
        // Record only; nothing is sent to the watch.
        onClick(PREF_UNSENT3_MARKER) {
            val nm = requireContext()
                .getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            XiaomiConnectionDiagnostics.onUnsent3Marker(
                "sdk=" + Build.VERSION.SDK_INT +
                    " policyAccess=" +
                    (if (nm?.isNotificationPolicyAccessGranted == true) 1 else 0) +
                    " interruptionFilter=" + (nm?.currentInterruptionFilter ?: -1)
            )
            refresh()
        }

        // Explicit read-only probe of the three proto-comment GETs
        // (DND sync / raise to wake / simple widgets). One tap sends
        // one round to initialized devices only; no setting is
        // changed, and the response shape is recorded above.
        onClick(PREF_UNSENT3_PROBE) {
            runOnDebugDevices {
                if (it.isInitialized) {
                    GBApplication.deviceService(it).onSendConfiguration(
                        XiaomiSystemService.PREF_UNSENT3_PROBE)
                }
            }
            refresh()
        }

        onClick(PREF_CLEAR) {
            XiaomiConnectionDiagnostics.clear()
            refresh()
        }
    }

    private fun manualPreference(
        prefKey: String,
        recordKey: String,
        valid: (String) -> Boolean
    ) {
        findPreference<EditTextPreference>(prefKey)?.apply {
            text = XiaomiConnectionDiagnostics.manualRecord(recordKey)
            setOnPreferenceChangeListener { _, newValue ->
                val value = (newValue as String).trim()
                if (value.isEmpty() || valid(value)) {
                    XiaomiConnectionDiagnostics.setManualRecord(recordKey, value)
                    refresh()
                    // The framework writes the raw (untrimmed)
                    // text back after this listener returns;
                    // refresh once more after that so the field
                    // shows the trimmed value that was recorded.
                    view?.post { refresh() }
                    true
                } else {
                    // Keep the previous value; the summary says the shape.
                    false
                }
            }
        }
    }

    private fun manualListPreference(
        prefKey: String,
        recordKey: String,
        entries: Array<String>,
        entryValues: Array<String>,
        valid: (String) -> Boolean
    ) {
        findPreference<ListPreference>(prefKey)?.apply {
            this.entries = entries
            this.entryValues = entryValues
            value = XiaomiConnectionDiagnostics.manualRecord(recordKey)
            setOnPreferenceChangeListener { _, newValue ->
                val value = newValue as String
                if (value.isEmpty() || valid(value)) {
                    XiaomiConnectionDiagnostics.setManualRecord(recordKey, value)
                    refresh()
                    true
                } else {
                    false
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        findPreference<SwitchPreferenceCompat>(PREF_DND_ALT)?.isChecked =
            GBApplication.getPrefs().getBoolean(PREF_NOTIFICATION_FILTER, false)
        findPreference<EditTextPreference>(PREF_RAISE_WINDOW)?.text =
            XiaomiConnectionDiagnostics.manualRecord(
                XiaomiConnectionDiagnostics.MANUAL_RAISE_WINDOW)
        findPreference<EditTextPreference>(PREF_RAISE_SENSITIVITY)?.text =
            XiaomiConnectionDiagnostics.manualRecord(
                XiaomiConnectionDiagnostics.MANUAL_RAISE_SENSITIVITY)
        findPreference<ListPreference>(PREF_APP_LAYOUT)?.value =
            XiaomiConnectionDiagnostics.manualRecord(
                XiaomiConnectionDiagnostics.MANUAL_APP_LAYOUT)
        findPreference<ListPreference>(PREF_SIMPLE_WIDGETS)?.value =
            XiaomiConnectionDiagnostics.manualRecord(
                XiaomiConnectionDiagnostics.MANUAL_SIMPLE_WIDGETS)
        findPreference<EditTextPreference>(PREF_MANUAL_BP)?.text =
            XiaomiConnectionDiagnostics.manualRecord(
                XiaomiConnectionDiagnostics.MANUAL_BLOOD_PRESSURE)
        findPreference<EditTextPreference>(PREF_MANUAL_CYCLE)?.text =
            XiaomiConnectionDiagnostics.manualRecord(
                XiaomiConnectionDiagnostics.MANUAL_CYCLE_START)
        findPreference<EditTextPreference>(PREF_MANUAL_TRAVEL)?.text =
            XiaomiConnectionDiagnostics.manualRecord(
                XiaomiConnectionDiagnostics.MANUAL_TRAVEL_MINUTES)
        findPreference<EditTextPreference>(PREF_LINE_REPLY)?.text =
            XiaomiConnectionDiagnostics.manualRecord(
                XiaomiConnectionDiagnostics.MANUAL_LINE_REPLY)
        // Screen-only lines: health-derived observations and
        // manual records. None of these enter the shared report,
        // and no address is shown.
        val screenOnly = StringBuilder()
        val observation = XiaomiConnectionDiagnostics.realtimeObservation()
        if (observation.isNotEmpty()) screenOnly.append("\n").append(observation)
        val worldCodes = XiaomiConnectionDiagnostics.worldClockCodesObservation()
        if (worldCodes.isNotEmpty()) screenOnly.append("\n").append(worldCodes)
        val standing = XiaomiConnectionDiagnostics.standingObservation()
        if (standing.isNotEmpty()) screenOnly.append("\n").append(standing)
        screenOnly.append(XiaomiConnectionDiagnostics.manualRecordsDisplay())
        // Current DND-alternative state (screen only): whether
        // the phone-side filter is off, armed, actively holding
        // suppressed notifications back from the watch, or its
        // interruption filter could not be read (shown as
        // unknown, never guessed as armed).
        val nm = requireContext()
            .getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        val dndState = XiaomiRobustnessPolicy.dndAlternativeState(
            GBApplication.getPrefs().getBoolean(PREF_NOTIFICATION_FILTER, false),
            nm?.currentInterruptionFilter ?: -1)
        screenOnly.append(getString(R.string.debug_xiaomi_dnd_alt_state,
            getString(when (dndState) {
                3 -> R.string.debug_xiaomi_dnd_alt_unknown
                2 -> R.string.debug_xiaomi_dnd_alt_active
                1 -> R.string.debug_xiaomi_dnd_alt_armed
                else -> R.string.debug_xiaomi_dnd_alt_off
            }))).append("\n")
        // The reading guide is screen-only and comes from string
        // resources (values / values-ja); sharing sends report()
        // alone, exactly as before.
        findPreference<Preference>(PREF_REPORT)?.summary =
            getString(R.string.debug_xiaomi_report_guide) + "\n\n" +
                XiaomiConnectionDiagnostics.report() + screenOnly.toString()
    }

    companion object {
        private const val PREF_REPORT = "pref_debug_xiaomi_report"
        private const val PREF_SHARE = "pref_debug_xiaomi_share"
        private const val PREF_CLEAR = "pref_debug_xiaomi_clear"
        private const val PREF_UNSENT3_MARKER = "pref_debug_xiaomi_unsent3_marker"
        private const val PREF_DND_ALT = "pref_debug_xiaomi_dnd_alt"
        private const val PREF_RAISE_WINDOW = "pref_debug_xiaomi_raise_window"
        private const val PREF_RAISE_SENSITIVITY = "pref_debug_xiaomi_raise_sensitivity"
        private const val PREF_APP_LAYOUT = "pref_debug_xiaomi_app_layout"
        private const val PREF_SIMPLE_WIDGETS = "pref_debug_xiaomi_simple_widgets"
        // Existing global preference read by the notification,
        // call and SMS receivers (same key as the notifications
        // settings screen); not a diagnostics-only copy.
        private const val PREF_MANUAL_BP = "pref_debug_xiaomi_manual_bp"
        private const val PREF_MANUAL_CYCLE = "pref_debug_xiaomi_manual_cycle"
        private const val PREF_MANUAL_TRAVEL = "pref_debug_xiaomi_manual_travel"
        private const val PREF_LINE_REPLY = "pref_debug_xiaomi_line_reply"
        private const val PREF_LINE_REPLY_COPY = "pref_debug_xiaomi_line_reply_copy"
        private const val PREF_NOTIFICATION_FILTER = "notification_filter"
        private const val PREF_UNSENT3_PROBE = "pref_debug_xiaomi_unsent3_probe"
    }
}
