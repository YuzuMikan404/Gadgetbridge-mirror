package nodomain.freeyourgadget.gadgetbridge.activities.debug

import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.SwitchPreferenceCompat
import nodomain.freeyourgadget.gadgetbridge.R
import nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.XiaomiConnectionDiagnostics
import nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.XiaomiRobustnessPolicy
import nodomain.freeyourgadget.gadgetbridge.util.CompanionDeviceUtil
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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

        findPreference<ListPreference>(PREF_CONDITION)?.apply {
            value = XiaomiConnectionDiagnostics.condition().name
            setOnPreferenceChangeListener { _, newValue ->
                XiaomiConnectionDiagnostics.setCondition(
                    XiaomiRobustnessPolicy.Condition.fromName(newValue as String)
                )
                refresh()
                true
            }
        }

        findPreference<SwitchPreferenceCompat>(PREF_REPLIES_TEST)?.apply {
            isChecked = XiaomiConnectionDiagnostics.repliesAllowedTest()
            setOnPreferenceChangeListener { _, newValue ->
                XiaomiConnectionDiagnostics.setRepliesAllowedTest(newValue as Boolean)
                refresh()
                true
            }
        }

        // Manual records: alternatives for features with no
        // evidenced watch protocol path. Stored only on this phone,
        // shown only here, deleted with the diagnostics records.
        manualPreference(PREF_MANUAL_BP, XiaomiConnectionDiagnostics.MANUAL_BLOOD_PRESSURE) {
            XiaomiRobustnessPolicy.validManualBloodPressure(it)
        }
        manualPreference(PREF_MANUAL_CYCLE, XiaomiConnectionDiagnostics.MANUAL_CYCLE_START) {
            // A future start date is rejected; elapsed days are
            // shown on this screen only, with no prediction.
            XiaomiRobustnessPolicy.cycleElapsedDays(
                it, java.time.LocalDate.now().toString()) >= 0
        }
        manualPreference(PREF_MANUAL_TRAVEL, XiaomiConnectionDiagnostics.MANUAL_TRAVEL_MINUTES) {
            XiaomiRobustnessPolicy.validManualTravelMinutes(it)
        }
        manualPreference(PREF_MANUAL_WORKOUT, XiaomiConnectionDiagnostics.MANUAL_WORKOUT_MEMO) {
            XiaomiRobustnessPolicy.validManualWorkoutMemo(it)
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
                    true
                } else {
                    // Keep the previous value; the summary says the shape.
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
        // Always show the currently selected condition; it applies
        // to one connection and then returns to BASELINE.
        findPreference<ListPreference>(PREF_CONDITION)?.apply {
            value = XiaomiConnectionDiagnostics.condition().name
            summary = getString(R.string.debug_xiaomi_condition_summary) +
                "\n" + getString(R.string.debug_xiaomi_condition_current,
                    XiaomiConnectionDiagnostics.condition().name)
        }
        findPreference<SwitchPreferenceCompat>(PREF_REPLIES_TEST)?.isChecked =
            XiaomiConnectionDiagnostics.repliesAllowedTest()
        // Manual-record fields always show the stored value, so
        // after clearing the records the fields are empty too
        // instead of showing the deleted value until recreation.
        findPreference<EditTextPreference>(PREF_MANUAL_BP)?.text =
            XiaomiConnectionDiagnostics.manualRecord(
                XiaomiConnectionDiagnostics.MANUAL_BLOOD_PRESSURE)
        findPreference<EditTextPreference>(PREF_MANUAL_CYCLE)?.text =
            XiaomiConnectionDiagnostics.manualRecord(
                XiaomiConnectionDiagnostics.MANUAL_CYCLE_START)
        findPreference<EditTextPreference>(PREF_MANUAL_TRAVEL)?.text =
            XiaomiConnectionDiagnostics.manualRecord(
                XiaomiConnectionDiagnostics.MANUAL_TRAVEL_MINUTES)
        findPreference<EditTextPreference>(PREF_MANUAL_WORKOUT)?.text =
            XiaomiConnectionDiagnostics.manualRecord(
                XiaomiConnectionDiagnostics.MANUAL_WORKOUT_MEMO)
        // Screen-only lines: health-derived observations, manual
        // records, the next phone alarm and the companion
        // association count. None of these enter the shared report,
        // and no address is shown.
        val screenOnly = StringBuilder()
        val observation = XiaomiConnectionDiagnostics.realtimeObservation()
        if (observation.isNotEmpty()) screenOnly.append("\n").append(observation)
        val worldCodes = XiaomiConnectionDiagnostics.worldClockCodesObservation()
        if (worldCodes.isNotEmpty()) screenOnly.append("\n").append(worldCodes)
        val standing = XiaomiConnectionDiagnostics.standingObservation()
        if (standing.isNotEmpty()) screenOnly.append("\n").append(standing)
        screenOnly.append(XiaomiConnectionDiagnostics.manualRecordsDisplay())
        screenOnly.append("\n")
            .append(getString(R.string.debug_xiaomi_phone_alarm_companion_title))
            .append("\n")
        screenOnly.append(getString(R.string.debug_xiaomi_next_phone_alarm,
            nextPhoneAlarm())).append("\n")
        val associations = try {
            CompanionDeviceUtil.getCompanionAssociations(requireContext()).size
        } catch (e: Exception) {
            -1
        }
        screenOnly.append(getString(
            R.string.debug_xiaomi_companion_associations,
            if (associations < 0) getString(R.string.unknown)
            else associations.toString())).append("\n")
        // The reading guide is screen-only and comes from string
        // resources (values / values-ja); sharing sends report()
        // alone, exactly as before.
        findPreference<Preference>(PREF_REPORT)?.summary =
            getString(R.string.debug_xiaomi_report_guide) + "\n\n" +
                XiaomiConnectionDiagnostics.report() + screenOnly.toString()
    }

    private fun nextPhoneAlarm(): String {
        return try {
            val manager = requireContext()
                .getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            val next = manager?.nextAlarmClock
            if (next == null) {
                getString(R.string.not_set)
            } else {
                SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT)
                    .format(Date(next.triggerTime))
            }
        } catch (e: Exception) {
            getString(R.string.unknown)
        }
    }

    companion object {
        private const val PREF_REPORT = "pref_debug_xiaomi_report"
        private const val PREF_SHARE = "pref_debug_xiaomi_share"
        private const val PREF_CLEAR = "pref_debug_xiaomi_clear"
        private const val PREF_CONDITION = "pref_debug_xiaomi_condition"
        private const val PREF_REPLIES_TEST = "pref_debug_xiaomi_replies_test"
        private const val PREF_MANUAL_BP = "pref_debug_xiaomi_manual_bp"
        private const val PREF_MANUAL_CYCLE = "pref_debug_xiaomi_manual_cycle"
        private const val PREF_MANUAL_TRAVEL = "pref_debug_xiaomi_manual_travel"
        private const val PREF_MANUAL_WORKOUT = "pref_debug_xiaomi_manual_workout"
        private const val PREF_UNSENT3_MARKER = "pref_debug_xiaomi_unsent3_marker"
    }
}
