package nodomain.freeyourgadget.gadgetbridge.activities.debug

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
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
        applyJapaneseLabels()

        onClick(PREF_SHARE) {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT,
                    getString(R.string.debug_xiaomi_share_subject) +
                        "（接続診断・マスク済み）")
                // The report body is intentionally fixed English (masked
                // diagnostic report); subject and chooser are resources.
                // Manual records and screen-only observations are not
                // part of the shared report.
                putExtra(Intent.EXTRA_TEXT, XiaomiConnectionDiagnostics.report())
            }
            startActivity(
                Intent.createChooser(intent,
                    getString(R.string.debug_xiaomi_share_title) + "（診断を共有）")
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
            XiaomiRobustnessPolicy.validManualDate(it)
        }
        manualPreference(PREF_MANUAL_TRAVEL, XiaomiConnectionDiagnostics.MANUAL_TRAVEL_MINUTES) {
            XiaomiRobustnessPolicy.validManualTravelMinutes(it)
        }
        manualPreference(PREF_MANUAL_WORKOUT, XiaomiConnectionDiagnostics.MANUAL_WORKOUT_MEMO) {
            it.length <= 80
        }

        onClick(PREF_CLEAR) {
            XiaomiConnectionDiagnostics.clear()
            refresh()
        }
    }

    // Japanese labels shown next to the English ones on this screen
    // only. The shared report body stays fixed English so its
    // machine-readable parts (notes, codes=[...], PASS verdicts)
    // are unchanged; translation resources are not touched.
    private fun applyJapaneseLabels() {
        preferenceScreen?.title =
            (preferenceScreen?.title ?: "").toString() + "（接続診断）"
        label(PREF_SHARE, "診断を共有",
            "共有されるのはマスク済みの結果だけです。アドレス、シリアル、" +
                "鍵、健康の値は含まれません。")
        label(PREF_CONDITION, "A/B実験の条件", CONDITION_SUMMARY_JA)
        label(PREF_REPLIES_TEST, "返信可否の実験（アプリ通知）",
            "既定はOFFで、1回の接続だけ有効です。接続中ならその接続、" +
                "切断中にONにしたら次の接続に適用され、その後自動でOFFに" +
                "戻ります。電話番号のないアプリ通知を「返信可」で送ります。" +
                "通話の着信中・発信中・応答中は送りません。時計から返信が" +
                "戻っても長さだけを記録し、SMSは送らず何も実行しません。")
        label(PREF_MANUAL_BP, "血圧の手入力",
            "時計側の形式が確認できるまでの代替です。書き方: 120/80。" +
                "このスマホの中だけに保存され、この画面だけに表示され、" +
                "共有されず、記録の削除で一緒に消えます。")
        label(PREF_MANUAL_CYCLE, "周期開始日の手入力",
            "時計側の経路が確認できるまでの代替です。" +
                "書き方: yyyy-MM-dd（例: 2026-12-29）。このスマホの中" +
                "だけに保存され、この画面だけに表示され、共有されず、" +
                "記録の削除で一緒に消えます。")
        label(PREF_MANUAL_TRAVEL, "移動時間の手入力（分）",
            "活動ファイルの形式が確認できるまでの代替です。分単位の" +
                "整数で入力してください。このスマホの中だけに保存され、" +
                "この画面だけに表示され、共有されず、記録の削除で一緒に" +
                "消えます。")
        label(PREF_MANUAL_WORKOUT, "ワークアウトのメモ",
            "時計のワークアウト種別は記録に読み取り専用で表示されます。" +
                "時計側を編集する命令はまだ確認できていません。このメモは" +
                "このスマホの中だけに保存され、共有されません。")
        label(PREF_REPORT, "記録された接続", null)
        label(PREF_CLEAR, "記録された接続を削除",
            "保存された記録を削除します。接続中の記録は記録が続くため" +
                "残ります。")
        findPreference<ListPreference>(PREF_CONDITION)?.apply {
            val ja = listOf(
                "（通常: 一括送信・送信枠・再試行あり）",
                "（送信枠の間引きをOFF）",
                "（再試行をOFF）",
                "（初期化を10秒遅らせる）",
                "（初期化を250ms間隔にする）",
                "（初期化を1000ms間隔にする）",
                "（確認を+1秒、初期化を+10秒遅らせる）",
                "（確認を+3秒、初期化を+10秒遅らせる）",
                "（確認を+5秒、初期化を+10秒遅らせる）"
            )
            val current = entries
            entries = Array<CharSequence>(current.size) { index ->
                current[index].toString() + (ja.getOrNull(index) ?: "")
            }
            dialogTitle = title
        }
        for (key in listOf(PREF_MANUAL_BP, PREF_MANUAL_CYCLE,
                PREF_MANUAL_TRAVEL, PREF_MANUAL_WORKOUT)) {
            findPreference<EditTextPreference>(key)?.apply {
                dialogTitle = title
            }
        }
    }

    private fun label(key: String, titleJa: String, summaryJa: String?) {
        findPreference<Preference>(key)?.apply {
            title = (title ?: "").toString() + "（" + titleJa + "）"
            if (summaryJa != null) {
                summary = (summary ?: "").toString() + "\n日本語: " + summaryJa
            }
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
                "\n日本語: " + CONDITION_SUMMARY_JA +
                " Current: " + XiaomiConnectionDiagnostics.condition().name +
                "（現在: " + XiaomiConnectionDiagnostics.condition().name + "）"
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
        screenOnly.append("\nPhone alarm / companion (screen only)" +
            "（スマホのアラーム／コンパニオン連携・この画面だけ）\n")
        screenOnly.append("  next phone alarm（次のスマホのアラーム）: ").append(nextPhoneAlarm()).append("\n")
        val associations = try {
            CompanionDeviceUtil.getCompanionAssociations(requireContext()).size
        } catch (e: Exception) {
            -1
        }
        screenOnly.append("  companion associations（コンパニオン連携の数）: ")
            .append(if (associations < 0) "unknown（不明）" else associations.toString())
            .append(" (pair from the device list if the warning is shown)" +
                "（警告が出たらデバイス一覧からペアリングしてください）\n")
        // The Japanese guide is screen-only; sharing sends report()
        // alone, exactly as before.
        findPreference<Preference>(PREF_REPORT)?.summary =
            REPORT_GUIDE_JA + XiaomiConnectionDiagnostics.report() +
                screenOnly.toString()
    }

    private fun nextPhoneAlarm(): String {
        return try {
            val manager = requireContext()
                .getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            val next = manager?.nextAlarmClock
            if (next == null) {
                "none set（未設定）"
            } else {
                SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT)
                    .format(Date(next.triggerTime))
            }
        } catch (e: Exception) {
            "unknown（不明）"
        }
    }

    companion object {
        private const val CONDITION_SUMMARY_JA =
            "一度に変えるのは1つだけです。次の接続にだけ適用され、その後" +
                "自動でBASELINE（通常）に戻ります。診断記録にも残ります。"

        // Screen-only reading guide for the English report below it.
        private const val REPORT_GUIDE_JA =
            "【読み方（この画面だけの案内。共有される本文は下の英語の" +
                "ままです）】\n" +
                "・最初の行: 直近の接続で、電池残量が30秒以内に取れた回数。" +
                "3回とも取れれば「3/3 PASS（合格）」と出ます。\n" +
                "・#番号の行: 接続1回ごとの記録です。authenticatedは認証" +
                "完了までの時間、batteryは電池残量が取れるまでの時間です。\n" +
                "・notes: 記録メモです。codes=[...]は時計が返した世界時計" +
                "の都市コードの一覧で、そのまま共有してください。\n" +
                "・Counters（カウンタ）: 最新の接続の件数です。received=" +
                "受信、processed=処理済み、unknown=不明な命令、" +
                "parseFailures=解析失敗、decryptFailures=復号失敗、" +
                "notificationsSent=送った通知の数です。\n" +
                "・Findings（所見）: 最新の接続についての判定です。\n" +
                "・Settings UI and notification checks: 設定画面の表示と" +
                "通知の確認結果です。\n" +
                "・Next checks（次の確認）: 時計側で1つずつ操作してほしい" +
                "項目です。世界時計は、時計で都市をまとめて追加して" +
                "再接続し、この診断を1回共有してください。\n" +
                "・Capability responses（機能ごとの応答）: responded=応答" +
                "あり、not sent=送っていない、requested, no response yet=" +
                "要求したが応答なし、not requested=この接続では要求して" +
                "いません。\n" +
                "・Manual records（手入力の記録）以下はこの画面だけの" +
                "表示で、共有されません。\n\n"
        private const val PREF_REPORT = "pref_debug_xiaomi_report"
        private const val PREF_SHARE = "pref_debug_xiaomi_share"
        private const val PREF_CLEAR = "pref_debug_xiaomi_clear"
        private const val PREF_CONDITION = "pref_debug_xiaomi_condition"
        private const val PREF_REPLIES_TEST = "pref_debug_xiaomi_replies_test"
        private const val PREF_MANUAL_BP = "pref_debug_xiaomi_manual_bp"
        private const val PREF_MANUAL_CYCLE = "pref_debug_xiaomi_manual_cycle"
        private const val PREF_MANUAL_TRAVEL = "pref_debug_xiaomi_manual_travel"
        private const val PREF_MANUAL_WORKOUT = "pref_debug_xiaomi_manual_workout"
    }
}
