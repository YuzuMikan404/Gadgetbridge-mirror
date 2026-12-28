package nodomain.freeyourgadget.gadgetbridge.activities.debug

import android.content.Intent
import android.os.Bundle
import androidx.preference.Preference
import nodomain.freeyourgadget.gadgetbridge.R
import nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.XiaomiConnectionDiagnostics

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
                putExtra(Intent.EXTRA_SUBJECT, getString(R.string.debug_xiaomi_share_subject))
                // The report body is intentionally fixed English (masked
                // diagnostic report); subject and chooser are resources.
                putExtra(Intent.EXTRA_TEXT, XiaomiConnectionDiagnostics.report())
            }
            startActivity(
                Intent.createChooser(intent, getString(R.string.debug_xiaomi_share_title))
            )
        }

        onClick(PREF_CLEAR) {
            XiaomiConnectionDiagnostics.clear()
            refresh()
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        // The realtime observation contains a health value, so it is
        // shown on this screen only and never included in the shared
        // (masked) report.
        val observation = XiaomiConnectionDiagnostics.realtimeObservation()
        findPreference<Preference>(PREF_REPORT)?.summary =
            XiaomiConnectionDiagnostics.report() +
                if (observation.isEmpty()) "" else "\n" + observation
    }

    companion object {
        private const val PREF_REPORT = "pref_debug_xiaomi_report"
        private const val PREF_SHARE = "pref_debug_xiaomi_share"
        private const val PREF_CLEAR = "pref_debug_xiaomi_clear"
    }
}
