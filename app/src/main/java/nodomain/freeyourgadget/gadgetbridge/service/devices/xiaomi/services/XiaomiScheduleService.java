/*  Copyright (C) 2023-2024 José Rebelo

    This file is part of Gadgetbridge.

    Gadgetbridge is free software: you can redistribute it and/or modify
    it under the terms of the GNU Affero General Public License as published
    by the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version.

    Gadgetbridge is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU Affero General Public License for more details.

    You should have received a copy of the GNU Affero General Public License
    along with this program.  If not, see <https://www.gnu.org/licenses/>. */
package nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.services;

import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import androidx.localbroadcastmanager.content.LocalBroadcastManager;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.GregorianCalendar;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TimeZone;

import nodomain.freeyourgadget.gadgetbridge.GBApplication;
import nodomain.freeyourgadget.gadgetbridge.R;
import nodomain.freeyourgadget.gadgetbridge.activities.devicesettings.DeviceSettingsPreferenceConst;
import nodomain.freeyourgadget.gadgetbridge.database.DBHandler;
import nodomain.freeyourgadget.gadgetbridge.database.DBHelper;
import nodomain.freeyourgadget.gadgetbridge.deviceevents.GBDeviceEventUpdatePreferences;
import nodomain.freeyourgadget.gadgetbridge.entities.DaoSession;
import nodomain.freeyourgadget.gadgetbridge.entities.Device;
import nodomain.freeyourgadget.gadgetbridge.entities.User;
import nodomain.freeyourgadget.gadgetbridge.model.Alarm;
import nodomain.freeyourgadget.gadgetbridge.model.DeviceService;
import nodomain.freeyourgadget.gadgetbridge.model.Reminder;
import nodomain.freeyourgadget.gadgetbridge.model.WorldClock;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.AlarmDelete;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.AlarmDetails;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.AlarmInfo;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.ReminderDelete;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.ReminderDetails;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.Reminders;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.ReminderInfo;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.Schedule;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.WearCommon;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.WorldClocks;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;
import nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.XiaomiConnectionDiagnostics;
import nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.XiaomiPreferences;
import nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.XiaomiRobustnessPolicy;
import nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.XiaomiSupport;
import nodomain.freeyourgadget.gadgetbridge.util.GB;
import nodomain.freeyourgadget.gadgetbridge.util.Prefs;

public class XiaomiScheduleService extends AbstractXiaomiService {
    private static final Logger LOG = LoggerFactory.getLogger(XiaomiScheduleService.class);

    public static final int COMMAND_TYPE = 17;

    public static final int CMD_ALARMS_GET = 0;
    private static final int CMD_ALARMS_CREATE = 1;
    private static final int CMD_ALARMS_EDIT = 2;
    private static final int CMD_ALARMS_DELETE = 4;
    public static final int CMD_SLEEP_MODE_GET = 8;
    private static final int CMD_SLEEP_MODE_SET = 9;
    public static final int CMD_WORLD_CLOCKS_GET = 10;
    private static final int CMD_WORLD_CLOCKS_SET = 11;
    public static final int CMD_REMINDERS_GET = 14;
    private static final int CMD_REMINDERS_CREATE = 15;
    private static final int CMD_REMINDERS_EDIT = 17;
    private static final int CMD_REMINDERS_DELETE = 18;

    private static final int REPETITION_ONCE = 0;
    private static final int REPETITION_DAILY = 1;
    private static final int REPETITION_WEEKLY = 5;
    private static final int REPETITION_MONTHLY = 7;
    private static final int REPETITION_YEARLY = 8;

    private static final int ALARM_SMART = 1;
    private static final int ALARM_NORMAL = 2;

    // Reminders created by this service will have this prefix
    private static final String REMINDER_DB_PREFIX = "xiaomi_";

    private static final Map<String, String> WORLD_CLOCK_CODES = new HashMap<String, String>() {{
        put("Europe/Lisbon", "C173");
        put("Australia/Sydney", "C151");
        // Evidenced on device 2026-12-29: the watch held Wellington
        // and Sydney; Sydney resolved as C151 and the only other
        // reported code was C325, so C325 is Wellington
        // (Pacific/Auckland timezone, UTC+13 in NZ daylight time).
        put("Pacific/Auckland", "C325");
        // Evidenced on device 2026-12-29: one diagnostics share reported
        // 20 codes in this order: C67, C40, C174, C128, C266, C182,
        // C268, C7, C110, C180, C314, C267, C105, C132, C114, C252,
        // C130, C151, C136, C325. The city order for that share was
        // confirmed on the watch as Los Angeles, Chicago, London,
        // Yangon, Cape Town, Paris, Rio de Janeiro, Cairo, Dubai,
        // Moscow, New Delhi, Islamabad, Bangkok, Singapore, Hong Kong,
        // Beijing, Seoul, Sydney, Tokyo, Wellington. The two codes
        // already evidenced before this share match their positions:
        // C151 is Sydney (18th) and C325 is Wellington (20th).
        put("America/Los_Angeles", "C67");
        put("America/Chicago", "C40");
        put("Europe/London", "C174");
        put("Asia/Yangon", "C128");
        put("Africa/Johannesburg", "C266");
        put("Europe/Paris", "C182");
        put("America/Sao_Paulo", "C268");
        put("Africa/Cairo", "C7");
        put("Asia/Dubai", "C110");
        put("Europe/Moscow", "C180");
        put("Asia/Kolkata", "C314");
        put("Asia/Karachi", "C267");
        put("Asia/Bangkok", "C105");
        put("Asia/Singapore", "C132");
        put("Asia/Hong_Kong", "C114");
        put("Asia/Shanghai", "C252");
        put("Asia/Seoul", "C130");
        put("Asia/Tokyo", "C136");
        // Evidenced on device 2026-12-29: the watch then held four
        // cities, confirmed in this order as Tehran, Athens,
        // Honolulu and New York, and reported C134, C305, C205, C77
        // in that order.
        put("Asia/Tehran", "C134");
        put("Europe/Athens", "C305");
        put("Pacific/Honolulu", "C205");
        put("America/New_York", "C77");
        // TODO map the rest. Only evidenced codes are listed; do not
        // guess codes for other timezones. Unmapped clocks abort the
        // send (see mapWorldClockCodes) instead of sending a partial
        // list that could replace the clocks configured on the watch.
    }};

    // The watch holds at most 20 world clocks (evidenced on device:
    // adding cities on the watch stops at 20). A report or a send
    // list beyond that cannot be the watch's own list.
    public static final int WORLD_CLOCK_MAX = 20;

    // Rows this sync created carry this prefix in their world clock
    // id. Only those rows are sync-owned: user-created rows have a
    // random UUID instead (ConfigureWorldClocks) and are never
    // deleted or relabelled by the receive sync.
    //
    // The id also carries the position the watch reported the city
    // at: xiaomi_wc_<position>_<code>, position zero-padded to two
    // digits (the watch holds at most 20). The world clock table
    // has no sort-order column, and the screen (and the send list,
    // which is the screen's list) reads rows ordered by world
    // clock id (DBHelper.getWorldClocks), so encoding the watch
    // position in the id is what makes the phone show and send
    // the watch's order instead of code-number order (Tehran
    // C134, Honolulu C205, Athens C305, New York C77). Rows stored
    // before this carry the old xiaomi_wc_<code> id; they are
    // rewritten to the positioned id on the next trustworthy
    // report, preserving their other fields.
    private static final String WORLD_CLOCK_DB_PREFIX = "xiaomi_wc_";

    // Display name of each evidenced code as the watch names the
    // city, which is not always the timezone's city part (Cape Town
    // is in the Johannesburg timezone, Wellington in Auckland, and
    // so on). Keyed by timezone id, matching WORLD_CLOCK_CODES.
    private static final Map<String, String> WORLD_CLOCK_LABELS = new HashMap<String, String>() {{
        put("Europe/Lisbon", "Lisbon");
        put("Australia/Sydney", "Sydney");
        put("Pacific/Auckland", "Wellington");
        put("America/Los_Angeles", "Los Angeles");
        put("America/Chicago", "Chicago");
        put("Europe/London", "London");
        put("Asia/Yangon", "Yangon");
        put("Africa/Johannesburg", "Cape Town");
        put("Europe/Paris", "Paris");
        put("America/Sao_Paulo", "Rio de Janeiro");
        put("Africa/Cairo", "Cairo");
        put("Asia/Dubai", "Dubai");
        put("Europe/Moscow", "Moscow");
        put("Asia/Kolkata", "New Delhi");
        put("Asia/Karachi", "Islamabad");
        put("Asia/Bangkok", "Bangkok");
        put("Asia/Singapore", "Singapore");
        put("Asia/Hong_Kong", "Hong Kong");
        put("Asia/Shanghai", "Beijing");
        put("Asia/Seoul", "Seoul");
        put("Asia/Tokyo", "Tokyo");
        put("Asia/Tehran", "Tehran");
        put("Europe/Athens", "Athens");
        put("Pacific/Honolulu", "Honolulu");
        put("America/New_York", "New York");
    }};

    /** Display label for a code the watch reported: the watch's city
     * name for evidenced codes, the code itself when unmapped (never
     * a guessed city). */
    public static String worldClockLabelForCode(final String code) {
        final String timeZoneId = timeZoneForWorldClockCode(code);
        if (timeZoneId == null) {
            return code;
        }
        final String label = WORLD_CLOCK_LABELS.get(timeZoneId);
        return label != null ? label : timeZoneId;
    }

    /** Short code shown beside the label, derived from the label. */
    public static String worldClockShortCode(final String label) {
        return label.length() > 3
                ? label.substring(0, 3).toUpperCase(java.util.Locale.ROOT)
                : label.toUpperCase(java.util.Locale.ROOT);
    }

    /** Code a sync-owned row was created for, or null when the id
     * is not a sync-owned row (user-created UUID, null, malformed).
     * Accepts both the positioned id (xiaomi_wc_01_C305) and the
     * old unpositioned one (xiaomi_wc_C305). */
    public static String syncedWorldClockCode(final String worldClockId) {
        if (worldClockId == null
                || !worldClockId.startsWith(WORLD_CLOCK_DB_PREFIX)) {
            return null;
        }
        String rest = worldClockId.substring(WORLD_CLOCK_DB_PREFIX.length());
        if (rest.length() > 3 && rest.charAt(2) == '_'
                && Character.isDigit(rest.charAt(0))
                && Character.isDigit(rest.charAt(1))) {
            rest = rest.substring(3);
        }
        return rest.matches("C[0-9]+") ? rest : null;
    }

    /** Sync-owned row id for a code at a watch position. Zero
     * padding makes id order (the screen and send order) match
     * watch position order for the at most 20 cities. */
    public static String syncedWorldClockId(final int position, final String code) {
        return String.format(java.util.Locale.ROOT, "%s%02d_%s",
                WORLD_CLOCK_DB_PREFIX, position, code);
    }

    /** Positioned id a sync-owned row must move to so the screen
     * shows the watch's order, or null when no rewrite applies:
     * user-created row, code not in the report, already at the
     * reported position, or an untrustworthy report (empty,
     * oversized, duplicated, malformed), which must not rewrite
     * or delete anything. */
    public static String reorderedSyncedWorldClockId(final String worldClockId,
                                                     final List<String> reportedCodes) {
        final String code = syncedWorldClockCode(worldClockId);
        if (code == null || !isTrustworthyWorldClockReport(reportedCodes)) {
            return null;
        }
        final int position = reportedCodes.indexOf(code);
        if (position < 0) {
            return null;
        }
        final String desired = syncedWorldClockId(position, code);
        return desired.equals(worldClockId) ? null : desired;
    }

    /** Watch city name to relabel a sync-owned row to, or null when
     * no relabel applies. Only rows still carrying an auto-generated
     * label (the code itself, or the timezone's city part such as
     * Johannesburg or Sao_Paulo) are relabelled; a label the user
     * edited, a user-created row, and a row whose timezone the user
     * changed away from the code's timezone are all left alone. */
    public static String relabeledWorldClockLabel(final String worldClockId,
                                                  final String storedTimeZoneId,
                                                  final String currentLabel) {
        final String code = syncedWorldClockCode(worldClockId);
        if (code == null) {
            return null;
        }
        final String timeZoneId = timeZoneForWorldClockCode(code);
        if (timeZoneId == null
                || !(code.equals(storedTimeZoneId)
                     || timeZoneId.equals(storedTimeZoneId))) {
            return null;
        }
        final String label = worldClockLabelForCode(code);
        if (label.equals(currentLabel)) {
            return null;
        }
        final String autoLabel = timeZoneId.substring(timeZoneId.lastIndexOf('/') + 1);
        if (code.equals(currentLabel) || autoLabel.equals(currentLabel)) {
            return label;
        }
        return null;
    }

    /** Whether a reported code list is trustworthy enough to delete
     * stale sync-owned rows against. Fail closed: an empty report
     * (which a malformed or partial message could also produce), a
     * report beyond the watch's 20-city limit, a duplicate, or a
     * code outside the evidenced C<number> shape never deletes
     * anything. Additions still happen; only deletion is gated. */
    public static boolean isTrustworthyWorldClockReport(final List<String> codes) {
        if (codes == null || codes.isEmpty() || codes.size() > WORLD_CLOCK_MAX) {
            return false;
        }
        final Set<String> seen = new HashSet<>();
        for (final String code : codes) {
            if (code == null || !code.matches("C[0-9]+") || !seen.add(code)) {
                return false;
            }
        }
        return true;
    }

    /** Whether a stored row is a stale sync-owned row: created by
     * this sync for a code the watch no longer reports, under a
     * trustworthy report. User-created rows (UUID ids) and rows for
     * reported codes are never stale, so unsent local edits survive
     * the receive sync. */
    public static boolean isStaleSyncedWorldClockRow(final String worldClockId,
                                                     final List<String> reportedCodes) {
        if (!isTrustworthyWorldClockReport(reportedCodes)) {
            return false;
        }
        final String code = syncedWorldClockCode(worldClockId);
        return code != null && !reportedCodes.contains(code);
    }

    /** Timezone ids with duplicates removed, order preserved, so a
     * duplicated row cannot send the same city twice. */
    public static java.util.List<String> deduplicatedTimeZoneIds(
            final java.util.List<String> timeZoneIds) {
        return new java.util.ArrayList<>(
                new java.util.LinkedHashSet<>(timeZoneIds));
    }

    public static String worldClockCodeFor(final String timeZoneId) {
        return WORLD_CLOCK_CODES.get(timeZoneId);
    }

    /** Evidenced timezone for a code the watch reported, or null when
     * the code has no evidenced mapping. Never guess a city. */
    public static String timeZoneForWorldClockCode(final String code) {
        for (final Map.Entry<String, String> entry : WORLD_CLOCK_CODES.entrySet()) {
            if (entry.getValue().equals(code)) {
                return entry.getKey();
            }
        }
        return null;
    }

    /** Timezone id to store for a received code: the evidenced
     * timezone, or the code itself as a placeholder so the clock is
     * visible by its code and a later send aborts as unmapped
     * instead of replacing the watch list with a partial one. */
    public static String storedTimeZoneIdForWorldClockCode(final String code) {
        final String timeZoneId = timeZoneForWorldClockCode(code);
        return timeZoneId != null ? timeZoneId : code;
    }

    /** Timezone to upgrade a stored placeholder row to, or null when
     * no upgrade applies. Rows stored before a code was evidenced
     * carry the code itself as timezone id; once the code is mapped,
     * the row must take the real timezone or the screen keeps showing
     * the code. Rows the user edited to a real timezone are left
     * alone. */
    public static String placeholderUpgradeTimeZoneId(final String storedTimeZoneId,
                                                      final String code) {
        if (storedTimeZoneId == null || !storedTimeZoneId.equals(code)) {
            return null;
        }
        return timeZoneForWorldClockCode(code);
    }

    /** Maps every timezone to its watch code, or returns null when any
     * timezone has no evidenced code, so nothing partial is sent. */
    public static java.util.List<String> mapWorldClockCodes(final java.util.List<String> timeZoneIds) {
        final java.util.List<String> codes = new java.util.ArrayList<>(timeZoneIds.size());
        for (final String timeZoneId : timeZoneIds) {
            final String code = worldClockCodeFor(timeZoneId);
            if (code == null) {
                return null;
            }
            codes.add(code);
        }
        return codes;
    }

    /** How many of the selected timezones have no evidenced watch code. */
    public static int unmappedWorldClockCount(final java.util.List<String> timeZoneIds) {
        int unmapped = 0;
        for (final String timeZoneId : timeZoneIds) {
            if (worldClockCodeFor(timeZoneId) == null) {
                unmapped++;
            }
        }
        return unmapped;
    }

    // Map of alarm position to Alarm/Reminder, as returned by the watch, indexed by GB position (0-indexed),
    // does NOT match the ID returned by the watch, but should be offset by 1
    private final Map<Integer, Alarm> watchAlarms = new HashMap<>();
    private final Map<String, Reminder> watchReminders = new HashMap<>();

    private int pendingAlarmAcks = 0;
    private int pendingReminderAcks = 0;

    // Live-refresh state, keyed by GET subtype (0 alarms, 8 sleep
    // mode, 10 world clocks, 14 reminders). The watch does not
    // reliably announce schedule changes made on it while
    // connected, so these items are re-read on screen entry
    // (throttled), on set/edit/delete subtypes received outside our
    // own ACK window (invalidation signal; payload never applied),
    // and before a set send whose cache may be stale. Only the
    // GET subtypes already sent at initialize are ever re-sent.
    private final Map<Integer, Long> lastGetSentMs = new HashMap<>();
    private final Map<Integer, Long> lastVerifiedMs = new HashMap<>();
    private final Set<Integer> everVerified = new HashSet<>();
    private final Map<Integer, Long> lastSetSentMs = new HashMap<>();
    private final Map<Integer, PendingSend> pendingSends = new HashMap<>();
    // Generation-based GET/held-send/invalidation bookkeeping;
    // cumulative sent/response totals wedged permanently after
    // one unanswered GET (judicial audit 2026-12-29, point 1).
    private final XiaomiRobustnessPolicy.ScheduleFreshnessTracker freshness =
            new XiaomiRobustnessPolicy.ScheduleFreshnessTracker();
    // Reminder DB protection (audit point 2): watch-owned rows
    // edited on the phone but not yet sent/confirmed, local rows
    // already sent for creation on the watch, and the missing-id
    // set of the previous trustworthy report (deletions need the
    // same set twice; see XiaomiRobustnessPolicy).
    private final Set<String> locallyEditedReminderIds = new HashSet<>();
    private final Set<String> sentLocalReminderIds = new HashSet<>();
    private String lastMissingReminderFingerprint = "";
    private long lastMissingReminderMs = 0;
    private final Handler timeoutHandler = new Handler(Looper.getMainLooper());
    private List<String> lastWorldClockCodes = new ArrayList<>();
    private String lastSleepModeFingerprint = "none";

    /** A set send held until the response to its own verify GET
     * generation proves the watch state still matches the cache
     * the edit was based on. */
    private static final class PendingSend {
        final String snapshotFingerprint;
        final long generation;
        final Runnable action;

        PendingSend(final String snapshotFingerprint, final long generation,
                    final Runnable action) {
            this.snapshotFingerprint = snapshotFingerprint;
            this.generation = generation;
            this.action = action;
        }
    }

    public XiaomiScheduleService(final XiaomiSupport support) {
        super(support);
    }

    @Override
    public XiaomiRobustnessPolicy.HandleResult handleCommand(final XiaomiProto.Command cmd) {
        // ackId of a created/edited alarm or reminder: record the id
        // only (also on the unhandled edit/delete subtypes).
        if (cmd.hasSchedule() && cmd.getSchedule().hasAckId()) {
            XiaomiConnectionDiagnostics.event("schedule ack subtype=" + cmd.getSubtype()
                    + " ackId=" + cmd.getSchedule().getAckId());
        }
        switch (cmd.getSubtype()) {
            case CMD_ALARMS_GET:
                if (!(cmd.hasSchedule() && cmd.getSchedule().hasAlarms())) return XiaomiRobustnessPolicy.HandleResult.DROPPED_MISSING_REQUIRED;
                handleAlarms(cmd.getSchedule().getAlarms());
                return XiaomiRobustnessPolicy.HandleResult.HANDLED;
            case CMD_ALARMS_CREATE:
                if (pendingAlarmAcks > 0) {
                    pendingAlarmAcks--;
                }
                LOG.debug("Got alarms create ack, remaining {}", pendingAlarmAcks);
                if (pendingAlarmAcks <= 0) {
                    LOG.debug("Requesting alarms after all acks");
                    requestAlarms();
                }
                return XiaomiRobustnessPolicy.HandleResult.HANDLED;
            case CMD_SLEEP_MODE_SET:
                LOG.debug("Got sleep mode set ack, status={}", cmd.getStatus());
                onSetSubtypeReceived(CMD_SLEEP_MODE_SET);
                return XiaomiRobustnessPolicy.HandleResult.HANDLED;
            case CMD_WORLD_CLOCKS_GET:
                if (!(cmd.hasSchedule() && cmd.getSchedule().hasWorldClocks())) return XiaomiRobustnessPolicy.HandleResult.DROPPED_MISSING_REQUIRED;
                handleWorldClocks(cmd.getSchedule().getWorldClocks());
                return XiaomiRobustnessPolicy.HandleResult.HANDLED;
            case CMD_SLEEP_MODE_GET:
                if (!(cmd.hasSchedule() && cmd.getSchedule().hasSleepMode())) return XiaomiRobustnessPolicy.HandleResult.DROPPED_MISSING_REQUIRED;
                handleSleepModeConfig(cmd.getSchedule().getSleepMode());
                return XiaomiRobustnessPolicy.HandleResult.HANDLED;
            case CMD_REMINDERS_GET:
                if (!(cmd.hasSchedule() && cmd.getSchedule().hasReminders())) return XiaomiRobustnessPolicy.HandleResult.DROPPED_MISSING_REQUIRED;
                handleReminders(cmd.getSchedule().getReminders());
                return XiaomiRobustnessPolicy.HandleResult.HANDLED;
            case CMD_REMINDERS_CREATE:
                if (pendingReminderAcks > 0) {
                    pendingReminderAcks--;
                }
                LOG.debug("Got reminders create ack, remaining {}", pendingReminderAcks);
                if (pendingReminderAcks <= 0) {
                    LOG.debug("Requesting reminders after all acks");
                    requestReminders();
                }
                return XiaomiRobustnessPolicy.HandleResult.HANDLED;
        }

        // Edit/delete/set subtypes have no payload handling, but
        // outside our own ACK window they are a watch-side change
        // signal: re-GET that item instead of trusting the cache.
        // The result stays UNKNOWN_SUBTYPE so diagnostics keep
        // recording the subtype as evidence.
        onSetSubtypeReceived(cmd.getSubtype());
        LOG.warn("Unknown schedule command {}", cmd.getSubtype());
        return XiaomiRobustnessPolicy.HandleResult.UNKNOWN_SUBTYPE;
    }

    @Override
    public void initialize() {
        watchAlarms.clear();
        watchReminders.clear();
        pendingAlarmAcks = 0;
        pendingReminderAcks = 0;
        lastGetSentMs.clear();
        lastVerifiedMs.clear();
        everVerified.clear();
        lastSetSentMs.clear();
        if (!pendingSends.isEmpty()) {
            // Held sends do not survive (re)initialization; the
            // drop is told to the user, not silent (audit point 3).
            XiaomiConnectionDiagnostics.note("schedule pending sends dropped="
                    + pendingSends.size() + " reason=initialize");
            notifySendNotSent(R.string.xiaomi_schedule_send_dropped);
        }
        pendingSends.clear();
        freshness.clear();
        // locallyEditedReminderIds / sentLocalReminderIds are
        // phone-side state and survive reconnects: an unsent edit
        // must not become overwritable just because the watch
        // reconnected.
        lastMissingReminderFingerprint = "";
        lastMissingReminderMs = 0;
        lastWorldClockCodes = new ArrayList<>();
        lastSleepModeFingerprint = "none";

        if (getCoordinator().supportsAlarms()) {
            requestAlarms();
        }
        requestReminders();
        requestWorldClocks();
        requestSleepMode();
    }

    @Override
    public void onDisconnect() {
        // A held send must not execute against a later connection.
        // The drop is told to the user, not only logged (audit
        // point 3): the edit was not sent to the watch.
        if (!pendingSends.isEmpty()) {
            XiaomiConnectionDiagnostics.note("schedule pending sends dropped="
                    + pendingSends.size() + " reason=disconnect");
            pendingSends.clear();
            notifySendNotSent(R.string.xiaomi_schedule_send_dropped);
        }
        freshness.clear();
        lastMissingReminderFingerprint = "";
        lastMissingReminderMs = 0;
    }

    /**
     * A held schedule send did not run (watch state changed, no
     * verify response, superseded by a newer edit, or disconnect).
     * Recorded in diagnostics and shown to the user, and the open
     * list screen for the item reloads from the DB, so an edit
     * that never reached the watch is never silent.
     */
    private void notifySendNotSent(final int getSubtype, final int messageRes,
                                   final String reason) {
        XiaomiConnectionDiagnostics.note("schedule send not-sent get=" + getSubtype
                + " reason=" + reason);
        notifySendNotSent(messageRes);
        final String action;
        switch (getSubtype) {
            case CMD_ALARMS_GET:
                action = DeviceService.ACTION_SAVE_ALARMS;
                break;
            case CMD_REMINDERS_GET:
                action = DeviceService.ACTION_SAVE_REMINDERS;
                break;
            case CMD_WORLD_CLOCKS_GET:
                action = DeviceService.ACTION_SAVE_WORLD_CLOCKS;
                break;
            default:
                action = null;
                break;
        }
        if (action != null) {
            LocalBroadcastManager.getInstance(getSupport().getContext())
                    .sendBroadcast(new Intent(action));
        }
    }

    private void notifySendNotSent(final int messageRes) {
        GB.toast(GBApplication.getContext(), messageRes,
                Toast.LENGTH_LONG, GB.WARN);
    }

    @Override
    public boolean onSendConfiguration(final String config, final Prefs prefs) {
        switch (config) {
            case DeviceSettingsPreferenceConst.PREF_SLEEP_MODE_SCHEDULE_ENABLED:
            case DeviceSettingsPreferenceConst.PREF_SLEEP_MODE_SCHEDULE_START:
            case DeviceSettingsPreferenceConst.PREF_SLEEP_MODE_SCHEDULE_END:
                setSleepModeConfig();
                return true;
        }

        return false;
    }


    // ---- Live refresh / freshness gate ----

    /** Sends one existing GET; returns its freshness generation. */
    private long sendGet(final int getSubtype, final String label) {
        final long now = System.currentTimeMillis();
        lastGetSentMs.put(getSubtype, now);
        final long generation = freshness.noteGetSent(getSubtype, now);
        getSupport().sendCommand(label, COMMAND_TYPE, getSubtype);
        return generation;
    }

    /** Screen-entry refresh, throttled per item (30 s). */
    private void refreshThrottled(final int getSubtype, final String label) {
        if (XiaomiRobustnessPolicy.shouldRefreshSchedule(
                lastGetSentMs.getOrDefault(getSubtype, 0L), System.currentTimeMillis())) {
            XiaomiConnectionDiagnostics.note("schedule refresh get=" + getSubtype);
            sendGet(getSubtype, label);
        }
    }

    public void refreshAlarms() {
        if (getCoordinator().supportsAlarms()) {
            refreshThrottled(CMD_ALARMS_GET, "get alarms");
        }
    }

    public void refreshReminders() {
        refreshThrottled(CMD_REMINDERS_GET, "get reminders");
    }

    public void refreshWorldClocks() {
        refreshThrottled(CMD_WORLD_CLOCKS_GET, "get world clocks");
    }

    public void refreshSleepMode() {
        refreshThrottled(CMD_SLEEP_MODE_GET, "get sleep mode");
    }

    public void requestSleepMode() {
        sendGet(CMD_SLEEP_MODE_GET, "get sleep mode");
    }

    private void noteSetSent(final int setSubtype) {
        lastSetSentMs.put(setSubtype, System.currentTimeMillis());
    }

    /**
     * A set/edit/delete subtype arrived. Within our own ACK window
     * it confirms the optimistic cache; outside it, the watch side
     * changed: mark the item invalidated and re-GET it (unless a
     * GET is already in flight, whose response handling below then
     * issues a post-signal GET if that response predates the
     * signal). The received payload is never applied.
     */
    private void onSetSubtypeReceived(final int setSubtype) {
        final int getSubtype = XiaomiRobustnessPolicy.scheduleInvalidationGetSubtype(setSubtype);
        if (getSubtype < 0) {
            return;
        }
        final long now = System.currentTimeMillis();
        if (XiaomiRobustnessPolicy.isOwnScheduleAck(
                lastSetSentMs.getOrDefault(setSubtype, 0L), now)) {
            if (!freshness.isInvalidated(getSubtype)) {
                lastVerifiedMs.put(getSubtype, now);
                everVerified.add(getSubtype);
            }
            return;
        }
        final boolean needGet = freshness.noteInvalidated(getSubtype, now);
        XiaomiConnectionDiagnostics.event("schedule invalidate via=" + setSubtype
                + " get=" + getSubtype);
        // Coalesce against a GET sent moments ago; its response
        // outcome then reports that a post-signal GET is still
        // owed (needReGet in onGetResponse).
        if (needGet && XiaomiRobustnessPolicy.shouldForceRefreshSchedule(
                lastGetSentMs.getOrDefault(getSubtype, 0L), now)) {
            sendGet(getSubtype, "re-get schedule " + getSubtype);
        }
    }

    /** Cache fingerprint for one item; internal comparison only,
     * never logged (reminder titles contribute a hash only). */
    private String fingerprint(final int getSubtype) {
        final StringBuilder sb = new StringBuilder();
        switch (getSubtype) {
            case CMD_ALARMS_GET: {
                final List<Integer> positions = new ArrayList<>(watchAlarms.keySet());
                java.util.Collections.sort(positions);
                for (final int pos : positions) {
                    final Alarm a = watchAlarms.get(pos);
                    sb.append(pos).append(':').append(a.getEnabled())
                            .append(':').append(a.getSmartWakeup())
                            .append(':').append(a.getHour())
                            .append(':').append(a.getMinute())
                            .append(':').append(a.getRepetition()).append(';');
                }
                break;
            }
            case CMD_REMINDERS_GET: {
                final List<String> ids = new ArrayList<>(watchReminders.keySet());
                java.util.Collections.sort(ids);
                for (final String id : ids) {
                    final Reminder r = watchReminders.get(id);
                    sb.append(id).append(':')
                            .append(r.getDate() == null ? 0 : r.getDate().getTime())
                            .append(':').append(r.getRepetition())
                            .append(':').append(Objects.hashCode(r.getMessage()))
                            .append(';');
                }
                break;
            }
            case CMD_WORLD_CLOCKS_GET:
                sb.append(String.join(",", lastWorldClockCodes));
                break;
            case CMD_SLEEP_MODE_GET:
                sb.append(lastSleepModeFingerprint);
                break;
            default:
                break;
        }
        return sb.toString();
    }

    /**
     * Gate for set sends. When the cache may be stale, the send is
     * held, a GET is issued, and the send only executes if the
     * response still matches the snapshot fingerprint; on a
     * difference the send is aborted and the already-synced latest
     * state is what the screen shows. No response within the
     * verify timeout drops the send instead of sending stale.
     */
    private void sendWithFreshnessCheck(final int getSubtype, final Runnable action) {
        final long now = System.currentTimeMillis();
        final XiaomiRobustnessPolicy.ScheduleSendDecision decision =
                XiaomiRobustnessPolicy.scheduleSendDecision(
                        freshness.isInvalidated(getSubtype),
                        everVerified.contains(getSubtype),
                        lastVerifiedMs.getOrDefault(getSubtype, 0L),
                        lastGetSentMs.getOrDefault(getSubtype, 0L),
                        now);
        if (decision == XiaomiRobustnessPolicy.ScheduleSendDecision.SEND_NOW) {
            action.run();
            return;
        }
        final String snapshot = fingerprint(getSubtype);
        final long generation = sendGet(getSubtype, "verify schedule " + getSubtype);
        final PendingSend pending = new PendingSend(snapshot, generation, action);
        final PendingSend superseded = pendingSends.put(getSubtype, pending);
        if (freshness.holdSend(getSubtype, generation) || superseded != null) {
            // The earlier held edit will not run; say so instead
            // of letting it vanish (audit point 3). The newer
            // edit carries the full current list for these items,
            // so this is a notice, not a second send.
            LOG.warn("Superseding held schedule send get={}", getSubtype);
            notifySendNotSent(getSubtype,
                    R.string.xiaomi_schedule_send_superseded, "superseded");
        }
        XiaomiConnectionDiagnostics.note("schedule send verify get=" + getSubtype);
        timeoutHandler.postDelayed(() -> {
            if (pendingSends.get(getSubtype) == pending
                    && freshness.notePendingTimeout(getSubtype, generation)) {
                pendingSends.remove(getSubtype);
                LOG.warn("Dropping schedule send get={}: no verify response", getSubtype);
                notifySendNotSent(getSubtype,
                        R.string.xiaomi_schedule_send_dropped, "verify-timeout");
            }
        }, XiaomiRobustnessPolicy.SCHEDULE_VERIFY_TIMEOUT_MS);
    }

    /** Called after a GET response has updated the cache/DB. */
    private void onGetResponse(final int getSubtype) {
        onGetResponse(getSubtype, true);
    }

    /**
     * @param trustworthy false when the report failed its trust
     *        gate and was not applied: it must not release a held
     *        send against the unchanged cache, and does not count
     *        as verification
     */
    private void onGetResponse(final int getSubtype, final boolean trustworthy) {
        final long now = System.currentTimeMillis();
        final XiaomiRobustnessPolicy.ScheduleFreshnessTracker.ResponseOutcome outcome =
                freshness.noteGetResponse(getSubtype);
        if (trustworthy) {
            lastVerifiedMs.put(getSubtype, now);
            everVerified.add(getSubtype);
        }
        if (outcome.needReGet) {
            // Every GET sent before the invalidation signal is
            // now answered and none was sent after it: issue one.
            sendGet(getSubtype, "re-get schedule " + getSubtype);
        }
        final PendingSend pending = pendingSends.get(getSubtype);
        if (pending != null && outcome.releasePending) {
            pendingSends.remove(getSubtype);
            if (!trustworthy) {
                LOG.warn("Aborting schedule send get={}: untrusted report", getSubtype);
                notifySendNotSent(getSubtype,
                        R.string.xiaomi_schedule_send_dropped, "untrusted-report");
            } else if (freshness.isInvalidated(getSubtype)) {
                // A watch-side change signal arrived after the
                // verify GET was sent and is not settled yet:
                // this response predates it, so do not send over
                // the change. The re-GET above (or the outstanding
                // post-signal GET) syncs the latest state.
                LOG.warn("Aborting schedule send get={}: change signal pending",
                        getSubtype);
                notifySendNotSent(getSubtype,
                        R.string.xiaomi_schedule_send_aborted, "invalidate-pending");
            } else if (fingerprint(getSubtype).equals(pending.snapshotFingerprint)) {
                XiaomiConnectionDiagnostics.note("schedule send verified get=" + getSubtype);
                pending.action.run();
            } else {
                LOG.warn("Aborting schedule send get={}: watch state changed", getSubtype);
                notifySendNotSent(getSubtype,
                        R.string.xiaomi_schedule_send_aborted, "watch-changed");
            }
        }
    }

    public void requestReminders() {
        sendGet(CMD_REMINDERS_GET, "request reminders");
    }

    public void handleReminders(final Reminders reminders) {
        LOG.debug("Got {} reminders from the watch", reminders.getReminderCount());

        final GBDeviceEventUpdatePreferences eventUpdatePreferences = new GBDeviceEventUpdatePreferences()
                .withPreference(XiaomiPreferences.PREF_REMINDER_SLOTS, reminders.getMaxReminders());

        getSupport().evaluateGBDeviceEvent(eventUpdatePreferences);

        int repeatFlagsPresent = 0;
        int repeatFlagsNonZero = 0;
        for (final var reminder : reminders.getReminderList()) {
            if (reminder.hasReminderDetails() && reminder.getReminderDetails().hasRepeatFlags()) {
                repeatFlagsPresent++;
                // 64 is the proto-documented unset value, not day flags
                if (reminder.getReminderDetails().getRepeatFlags() != 0
                        && reminder.getReminderDetails().getRepeatFlags() != 64) {
                    repeatFlagsNonZero++;
                }
            }
        }
        // Presence/counts only; titles and dates are never recorded.
        XiaomiConnectionDiagnostics.note("reminderRepeatFlags present=" + repeatFlagsPresent
                + " dayFlags=" + repeatFlagsNonZero + " of " + reminders.getReminderCount());

        // Build the reported set first and judge it before it can
        // delete or overwrite anything (judicial audit 2026-12-29,
        // point 2, same standard as world clocks): malformed,
        // duplicated or oversized reports, and an empty report
        // while watch-owned rows exist, are not applied at all.
        final Map<String, Reminder> reported = new HashMap<>();
        int malformed = 0;
        int duplicates = 0;
        for (final var reminder : reminders.getReminderList()) {
            if (!reminder.hasReminderDetails() || reminder.getId() <= 0) {
                malformed++;
                continue;
            }
            final var gbReminder = new nodomain.freeyourgadget.gadgetbridge.entities.Reminder();
            gbReminder.setReminderId(REMINDER_DB_PREFIX + reminder.getId());
            gbReminder.setMessage(reminder.getReminderDetails().getTitle());
            gbReminder.setDate(XiaomiPreferences.toDate(reminder.getReminderDetails().getDate(), reminder.getReminderDetails().getTime()));

            switch (reminder.getReminderDetails().getRepeatMode()) {
                case REPETITION_DAILY:
                    gbReminder.setRepetition(Reminder.EVERY_DAY);
                    break;
                case REPETITION_WEEKLY:
                    gbReminder.setRepetition(Reminder.EVERY_WEEK);
                    // TODO support for weekly repeat flags reminder.getReminderDetails().getRepeatFlags()
                    break;
                case REPETITION_MONTHLY:
                    gbReminder.setRepetition(Reminder.EVERY_MONTH);
                    break;
                case REPETITION_YEARLY:
                    gbReminder.setRepetition(Reminder.EVERY_YEAR);
                    break;
                case REPETITION_ONCE:
                default:
                    gbReminder.setRepetition(Reminder.ONCE);
                    break;
            }

            if (reported.putIfAbsent(gbReminder.getReminderId(), gbReminder) != null) {
                duplicates++;
            }
        }

        final List<nodomain.freeyourgadget.gadgetbridge.entities.Reminder> dbReminders = DBHelper.getReminders(getSupport().getDevice());
        boolean hasExistingWatchRows = !watchReminders.isEmpty();
        for (final nodomain.freeyourgadget.gadgetbridge.entities.Reminder reminder : dbReminders) {
            if (reminder.getReminderId().startsWith(REMINDER_DB_PREFIX)) {
                hasExistingWatchRows = true;
                break;
            }
        }
        final boolean trustworthy = XiaomiRobustnessPolicy.isTrustworthyReminderReport(
                reminders.getReminderCount(), reminders.getMaxReminders(),
                malformed, duplicates, hasExistingWatchRows);
        if (!trustworthy) {
            // Counts only. The cache and DB keep the previous
            // state, the deletion observation resets, and a held
            // send is aborted rather than released against the
            // unchanged cache.
            XiaomiConnectionDiagnostics.note("reminders report untrusted count="
                    + reminders.getReminderCount() + " max=" + reminders.getMaxReminders()
                    + " malformed=" + malformed + " duplicates=" + duplicates);
            lastMissingReminderFingerprint = "";
            lastMissingReminderMs = 0;
            onGetResponse(CMD_REMINDERS_GET, false);
            return;
        }
        watchReminders.clear();
        watchReminders.putAll(reported);

        // Watch-owned rows missing from this report, excluding
        // rows with an unsent phone-side edit. Deletion needs the
        // same missing set in two consecutive trustworthy reports
        // (see XiaomiRobustnessPolicy), so one partial answer
        // deletes nothing.
        final List<String> missingIds = new ArrayList<>();
        for (final nodomain.freeyourgadget.gadgetbridge.entities.Reminder reminder : dbReminders) {
            final String id = reminder.getReminderId();
            if (id.startsWith(REMINDER_DB_PREFIX)
                    && !reported.containsKey(id)
                    && !locallyEditedReminderIds.contains(id)) {
                missingIds.add(id);
            }
        }
        java.util.Collections.sort(missingIds);
        final String missingFingerprint = String.join(",", missingIds);
        final long now = System.currentTimeMillis();
        final boolean deletionsConfirmed =
                XiaomiRobustnessPolicy.reminderDeletionConfirmed(
                        lastMissingReminderFingerprint, lastMissingReminderMs,
                        missingFingerprint, now);
        if (!missingIds.isEmpty() && !deletionsConfirmed) {
            XiaomiConnectionDiagnostics.note("reminders deletion held missing="
                    + missingIds.size() + " awaiting confirming report");
        }
        lastMissingReminderFingerprint = missingFingerprint;
        lastMissingReminderMs = missingIds.isEmpty() ? 0 : now;

        final Set<String> dbReminderIds = new HashSet<>();
        int numUpdatedReminders = 0;
        int keptLocalEdits = 0;

        for (nodomain.freeyourgadget.gadgetbridge.entities.Reminder reminder : dbReminders) {
            final String id = reminder.getReminderId();
            if (!id.startsWith(REMINDER_DB_PREFIX)) {
                // Phone-side row. It is removed only when it was
                // already sent for creation and the watch now
                // reports an equal reminder (the watch-owned copy
                // replaces it); an unsent local row or edit is
                // never deleted by a re-GET.
                boolean landedOnWatch = false;
                if (sentLocalReminderIds.contains(id)) {
                    for (final Reminder watchReminder : reported.values()) {
                        if (remindersEqual(reminder, watchReminder)) {
                            landedOnWatch = true;
                            break;
                        }
                    }
                }
                if (landedOnWatch) {
                    LOG.debug("Deleting local reminder {} replaced by watch copy", id);
                    DBHelper.delete(reminder);
                    sentLocalReminderIds.remove(id);
                    numUpdatedReminders++;
                }
                continue;
            }
            if (!reported.containsKey(id)) {
                if (locallyEditedReminderIds.contains(id)) {
                    // Unsent phone-side edit: keep the row even
                    // though the watch does not report it.
                    keptLocalEdits++;
                    dbReminderIds.add(id);
                } else if (deletionsConfirmed) {
                    LOG.debug("Deleting reminder {}", id);
                    DBHelper.delete(reminder);
                    numUpdatedReminders++;
                } else {
                    // First observation of the deletion; keep the
                    // row until a confirming report arrives.
                    dbReminderIds.add(id);
                }
                continue;
            }

            dbReminderIds.add(id);
            final Reminder watchReminder = reported.get(id);
            if (watchReminder != null && !remindersEqual(reminder, watchReminder)) {
                if (locallyEditedReminderIds.contains(id)) {
                    // Unsent phone-side edit wins over the re-GET;
                    // it is sent (or aborted with a notice) by the
                    // freshness gate, not silently reverted here.
                    keptLocalEdits++;
                    continue;
                }
                reminder.setMessage(watchReminder.getMessage());
                reminder.setDate(watchReminder.getDate());
                reminder.setRepetition(watchReminder.getRepetition());
                DBHelper.store(reminder);
                numUpdatedReminders++;
            } else {
                // Watch state matches the DB row again.
                locallyEditedReminderIds.remove(id);
            }
        }
        if (keptLocalEdits > 0) {
            XiaomiConnectionDiagnostics.note("reminders kept local edits="
                    + keptLocalEdits);
        }

        // Persist unknown reminders
        try (DBHandler db = GBApplication.acquireDB()) {
            final DaoSession daoSession = db.getDaoSession();
            final Device device = DBHelper.getDevice(getSupport().getDevice(), daoSession);
            final User user = DBHelper.getUser(daoSession);

            for (final Reminder watchReminder : reported.values()) {
                final String reminderId = watchReminder.getReminderId();
                if (dbReminderIds.contains(reminderId)) {
                    continue;
                }

                // Reminder not known - persist it to database
                LOG.info("Persisting reminder {}", reminderId);

                final nodomain.freeyourgadget.gadgetbridge.entities.Reminder reminder = new nodomain.freeyourgadget.gadgetbridge.entities.Reminder();
                reminder.setReminderId(watchReminder.getReminderId());
                reminder.setDate(watchReminder.getDate());
                reminder.setMessage(watchReminder.getMessage());
                reminder.setRepetition(watchReminder.getRepetition());
                reminder.setDeviceId(device.getId());
                reminder.setUserId(user.getId());

                DBHelper.store(reminder);

                numUpdatedReminders++;
            }
        } catch (final Exception e) {
            LOG.error("Error accessing database", e);
        }

        if (numUpdatedReminders > 0) {
            final Intent intent = new Intent(DeviceService.ACTION_SAVE_REMINDERS);
            LocalBroadcastManager.getInstance(getSupport().getContext()).sendBroadcast(intent);
        }
        onGetResponse(CMD_REMINDERS_GET);
    }

    public void onSetReminders(final ArrayList<? extends Reminder> reminders) {
        final ArrayList<Reminder> copy = new ArrayList<>(reminders);
        // Mark phone-side edits before the freshness gate: while
        // the send is held (or if it is aborted), a re-GET must
        // not overwrite or delete these rows (audit point 2).
        for (final Reminder reminder : copy) {
            final String id = reminder.getReminderId();
            if (id.startsWith(REMINDER_DB_PREFIX)) {
                final Reminder watchReminder = watchReminders.get(id);
                if (watchReminder == null || !remindersEqual(reminder, watchReminder)) {
                    locallyEditedReminderIds.add(id);
                }
            }
        }
        sendWithFreshnessCheck(CMD_REMINDERS_GET, () -> doSetReminders(copy));
    }

    private void doSetReminders(final ArrayList<? extends Reminder> reminders) {
        final List<Integer> remindersToDelete = new ArrayList<>();

        pendingReminderAcks = 0;

        final Set<String> newReminderIds = new HashSet<>();
        for (final Reminder reminder : reminders) {
            newReminderIds.add(reminder.getReminderId());
        }

        for (final Reminder watchReminder : watchReminders.values()) {
            if (!newReminderIds.contains(watchReminder.getReminderId())) {
                final Integer watchId = Integer.parseInt(watchReminder.getReminderId().replace(REMINDER_DB_PREFIX, ""));
                remindersToDelete.add(watchId);
            }
        }

        for (final Integer id : remindersToDelete) {
            watchReminders.remove(REMINDER_DB_PREFIX + id);
        }

        for (final Reminder reminder : reminders) {
            final boolean isCreateReminder;
            if (reminder.getReminderId().startsWith(REMINDER_DB_PREFIX) && watchReminders.containsKey(reminder.getReminderId())) {
                // Update reminder on the watch if needed
                final Reminder watchReminder = watchReminders.get(reminder.getReminderId());
                if (watchReminder != null && remindersEqual(reminder, watchReminder)) {
                    LOG.debug("Reminder {} is already up-to-date on watch", watchReminder.getReminderId());
                    locallyEditedReminderIds.remove(reminder.getReminderId());
                    continue;
                }

                isCreateReminder = (watchReminder == null);
            } else {
                isCreateReminder = true;
            }

            final Calendar reminderTime = GregorianCalendar.getInstance(TimeZone.getTimeZone("UTC"));
            reminderTime.setTimeInMillis(reminder.getDate().getTime());

            final var reminderDetails = ReminderDetails.newBuilder()
                    .setTime(WearCommon.Time.newBuilder()
                            .setHour(reminderTime.get(Calendar.HOUR_OF_DAY))
                            .setMinute(reminderTime.get(Calendar.MINUTE))
                            .setSecond(reminderTime.get(Calendar.SECOND))
                            .setMillisecond(reminderTime.get(Calendar.MILLISECOND))
                            .build())
                    .setDate(WearCommon.Date.newBuilder()
                            .setYear(reminderTime.get(Calendar.YEAR))
                            .setMonth(reminderTime.get(Calendar.MONTH) + 1)
                            .setDay(reminderTime.get(Calendar.DATE))
                            .build())
                    .setTitle(reminder.getMessage());

            switch (reminder.getRepetition()) {
                case Reminder.EVERY_DAY:
                    reminderDetails.setRepeatMode(REPETITION_DAILY);
                    break;
                case Reminder.EVERY_WEEK:
                    reminderDetails.setRepeatMode(REPETITION_WEEKLY);
                    reminderDetails.setRepeatFlags((reminderTime.get(Calendar.DAY_OF_WEEK) + 5) % 7 + 1);
                    break;
                case Reminder.EVERY_MONTH:
                    reminderDetails.setRepeatMode(REPETITION_MONTHLY);
                    break;
                case Reminder.EVERY_YEAR:
                    reminderDetails.setRepeatMode(REPETITION_YEARLY);
                    break;
                case Reminder.ONCE:
                default:
                    reminderDetails.setRepeatMode(REPETITION_ONCE);
                    break;
            }

            final var schedule = Schedule.newBuilder();

            if (!isCreateReminder) {
                // update existing alarm
                LOG.debug("Update reminder {}", reminder.getReminderId());
                watchReminders.put(reminder.getReminderId(), reminder);
                schedule.setEditReminder(
                        ReminderInfo.newBuilder()
                                .setId(Integer.parseInt(reminder.getReminderId().replace(REMINDER_DB_PREFIX, "")))
                                .setReminderDetails(reminderDetails)
                                .build()
                );
            } else {
                LOG.debug("Create reminder {}", reminder.getReminderId());
                // watchReminders will be updated later, since we don't know the correct ID here
                pendingReminderAcks++;
                schedule.setCreateReminder(reminderDetails);
            }

            if (isCreateReminder) {
                // Remember the phone-side row sent for creation so
                // the following re-GET can replace it with the
                // watch-owned copy instead of duplicating it. A
                // stale watch-owned id recreated this way is no
                // longer an unsent edit.
                if (!reminder.getReminderId().startsWith(REMINDER_DB_PREFIX)) {
                    sentLocalReminderIds.add(reminder.getReminderId());
                }
                locallyEditedReminderIds.remove(reminder.getReminderId());
            } else {
                locallyEditedReminderIds.remove(reminder.getReminderId());
            }
            noteSetSent(isCreateReminder ? CMD_REMINDERS_CREATE : CMD_REMINDERS_EDIT);
            getSupport().sendCommand(
                    (isCreateReminder ? "create" : "update") + " reminder " + reminder.getReminderId(),
                    XiaomiProto.Command.newBuilder()
                            .setType(COMMAND_TYPE)
                            .setSubtype(isCreateReminder ? CMD_REMINDERS_CREATE : CMD_REMINDERS_EDIT)
                            .setSchedule(schedule)
                            .build()
            );
        }

        if (!remindersToDelete.isEmpty()) {
            final var reminderDelete = ReminderDelete.newBuilder()
                    .addAllId(remindersToDelete)
                    .build();

            final var schedule = Schedule.newBuilder()
                    .setDeleteReminder(reminderDelete)
                    .build();

            noteSetSent(CMD_REMINDERS_DELETE);
            getSupport().sendCommand(
                    "delete " + remindersToDelete.size() + " reminders",
                    XiaomiProto.Command.newBuilder()
                            .setType(COMMAND_TYPE)
                            .setSubtype(CMD_REMINDERS_DELETE)
                            .setSchedule(schedule)
                            .build()
            );
        }
    }

    public void onSetWorldClocks(final ArrayList<? extends WorldClock> clocks) {
        final ArrayList<WorldClock> copy = new ArrayList<>(clocks);
        sendWithFreshnessCheck(CMD_WORLD_CLOCKS_GET, () -> doSetWorldClocks(copy));
    }

    private void doSetWorldClocks(final ArrayList<? extends WorldClock> clocks) {
        final java.util.List<String> selectedTimeZoneIds = new java.util.ArrayList<>(clocks.size());
        for (final WorldClock clock : clocks) {
            selectedTimeZoneIds.add(clock.getTimeZoneId());
        }
        final java.util.List<String> timeZoneIds =
                deduplicatedTimeZoneIds(selectedTimeZoneIds);
        if (timeZoneIds.size() > WORLD_CLOCK_MAX) {
            // The watch holds at most 20 cities, so a longer list is
            // stale phone-side accumulation, not a list the watch
            // ever held. Sending it would overwrite the watch's
            // cities; abort instead and let the receive sync (the
            // watch's reported list is the truth) clean the rows up.
            LOG.warn("Not sending world clocks: {} cities exceeds the watch limit {}",
                    timeZoneIds.size(), WORLD_CLOCK_MAX);
            XiaomiConnectionDiagnostics.note("worldClocks send aborted tooMany="
                    + timeZoneIds.size() + " max=" + WORLD_CLOCK_MAX);
            GB.toast(GBApplication.getContext(),
                    R.string.xiaomi_world_clocks_too_many,
                    Toast.LENGTH_LONG, GB.WARN);
            return;
        }
        final java.util.List<String> codes = mapWorldClockCodes(timeZoneIds);
        if (codes == null) {
            // Sending only the mapped subset could replace the watch's
            // clocks with a partial list. Send nothing until every
            // selected timezone has an evidenced code. The abort is not
            // silent: the user is told, and the diagnostics record keeps
            // the counts (not the selected cities).
            LOG.warn("Not sending world clocks: no evidenced code for one of {}", timeZoneIds);
            XiaomiConnectionDiagnostics.note("worldClocks send aborted unmapped="
                    + unmappedWorldClockCount(timeZoneIds)
                    + " total=" + timeZoneIds.size());
            GB.toast(GBApplication.getContext(),
                    R.string.xiaomi_world_clocks_unsupported,
                    Toast.LENGTH_LONG, GB.WARN);
            return;
        }
        final var worldClocksBuilder = WorldClocks.newBuilder();
        for (final String clockCode : codes) {
            worldClocksBuilder.addWorldClock(clockCode);
        }

        final var schedule = Schedule.newBuilder()
                .setWorldClocks(worldClocksBuilder.build())
                .build();

        noteSetSent(CMD_WORLD_CLOCKS_SET);
        // Optimistic cache: our own set ACK then confirms this
        // list instead of looking like a watch-side change.
        lastWorldClockCodes = new ArrayList<>(codes);
        getSupport().sendCommand(
                "send world clocks",
                XiaomiProto.Command.newBuilder()
                        .setType(COMMAND_TYPE)
                        .setSubtype(CMD_WORLD_CLOCKS_SET)
                        .setSchedule(schedule)
                        .build()
        );
    }

    public void requestWorldClocks() {
        sendGet(CMD_WORLD_CLOCKS_GET, "get world clocks");
    }

    public void handleWorldClocks(final nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.WorldClocks worldClocks) {
        // Codes only (no personal data): output the full list to
        // the log and the shared diagnostics in one go, so adding
        // cities on the watch and sharing diagnostics once evidences
        // every code for the mapping table. Unmapped cities are
        // never guessed; the send abort stays until evidenced.
        LOG.info("Got {} world clocks: {}", worldClocks.getWorldClockCount(),
                worldClocks.getWorldClockList());
        XiaomiConnectionDiagnostics.note("worldClocks count=" + worldClocks.getWorldClockCount()
                + " codes=" + worldClocks.getWorldClockList());
        XiaomiConnectionDiagnostics.onWorldClockCodesObservation(
                "World clock codes reported by the watch: "
                        + worldClocks.getWorldClockList());
        lastWorldClockCodes = new ArrayList<>(worldClocks.getWorldClockList());
        syncWorldClocksToDb(worldClocks.getWorldClockList());
        // Same shape as alarms/reminders: an open world-clock
        // screen reloads from the DB instead of staying stale.
        final Intent intent = new Intent(DeviceService.ACTION_SAVE_WORLD_CLOCKS);
        LocalBroadcastManager.getInstance(getSupport().getContext()).sendBroadcast(intent);
        onGetResponse(CMD_WORLD_CLOCKS_GET);
    }

    // The world-clock screen reads only the database, so received
    // clocks must be persisted or the screen stays empty even when
    // the watch reports clocks. The watch's reported list is the
    // truth: missing entries are added, and stale sync-owned rows
    // (xiaomi_wc_<code> for a code the watch no longer reports) are
    // deleted, so cities removed on the watch do not accumulate on
    // the phone forever. Deletion is deliberately narrow, because
    // it is the destructive direction:
    // - only sync-owned rows are deleted; user-created rows (UUID
    //   ids, possibly unsent local edits) are kept and counted;
    // - only under a trustworthy report (see
    //   isTrustworthyWorldClockReport): an empty, oversized,
    //   duplicated or malformed report deletes nothing;
    // - rows are scoped to this device and user by
    //   DBHelper.getWorldClocks;
    // - nothing is sent to the watch from here, and the send path
    //   keeps its all-or-nothing protection, so this cleanup can
    //   never overwrite the watch's cities.
    // Unmapped codes are never assigned a guessed city (stored by
    // code, see storedTimeZoneIdForWorldClockCode). The watch's
    // order is kept by rewriting sync-owned row ids to the
    // reported positions (see WORLD_CLOCK_DB_PREFIX), under the
    // same trustworthy-report gate as deletion and preserving
    // every other field, so a user-edited label or enabled state
    // on a sync-owned row survives a reorder.
    // The sync is idempotent: a failure part-way is retried on the next report
    // and converges to the reported list.
    private void syncWorldClocksToDb(final List<String> codes) {
        try {
            final List<nodomain.freeyourgadget.gadgetbridge.entities.WorldClock> existing =
                    DBHelper.getWorldClocks(getSupport().getDevice());
            int added = 0;
            int removed = 0;
            int unmapped = 0;
            int upgraded = 0;
            int relabeled = 0;
            int reordered = 0;
            int keptLocal = 0;
            try (DBHandler db = GBApplication.acquireDB()) {
                final DaoSession daoSession = db.getDaoSession();
                final Device device = DBHelper.getDevice(getSupport().getDevice(), daoSession);
                final User user = DBHelper.getUser(daoSession);
                if (device == null || user == null) {
                    return;
                }
                // Delete stale sync-owned rows first, so the sets
                // below describe only rows that survive. The loaded
                // list itself is not mutated; survivors are collected.
                final List<nodomain.freeyourgadget.gadgetbridge.entities.WorldClock> survivors =
                        new ArrayList<>();
                for (final nodomain.freeyourgadget.gadgetbridge.entities.WorldClock clock : existing) {
                    if (isStaleSyncedWorldClockRow(clock.getWorldClockId(), codes)) {
                        daoSession.delete(clock);
                        removed++;
                    } else {
                        survivors.add(clock);
                        if (syncedWorldClockCode(clock.getWorldClockId()) == null) {
                            keptLocal++;
                        }
                    }
                }
                final Set<String> existingTimeZoneIds = new HashSet<>();
                final Set<String> existingIds = new HashSet<>();
                final Set<String> existingCodes = new HashSet<>();
                for (final nodomain.freeyourgadget.gadgetbridge.entities.WorldClock clock : survivors) {
                    existingTimeZoneIds.add(clock.getTimeZoneId());
                    existingIds.add(clock.getWorldClockId());
                    final String existingCode = syncedWorldClockCode(clock.getWorldClockId());
                    if (existingCode != null) {
                        existingCodes.add(existingCode);
                    }
                }
                // Rows stored by code before that code was evidenced
                // take the real timezone now, or the screen would keep
                // showing the code after the mapping was added. Rows
                // still carrying an auto-generated label take the
                // watch's city name (Cape Town, Wellington, ...).
                for (final nodomain.freeyourgadget.gadgetbridge.entities.WorldClock clock : survivors) {
                    final String clockId = clock.getWorldClockId();
                    final String code = syncedWorldClockCode(clockId);
                    if (code == null) {
                        continue;
                    }
                    final String upgrade = placeholderUpgradeTimeZoneId(clock.getTimeZoneId(), code);
                    if (upgrade != null && !existingTimeZoneIds.contains(upgrade)) {
                        final String label = worldClockLabelForCode(code);
                        clock.setTimeZoneId(upgrade);
                        clock.setLabel(label);
                        clock.setCode(worldClockShortCode(label));
                        DBHelper.store(clock);
                        existingTimeZoneIds.remove(code);
                        existingTimeZoneIds.add(upgrade);
                        upgraded++;
                        continue;
                    }
                    final String relabel = relabeledWorldClockLabel(
                            clockId, clock.getTimeZoneId(), clock.getLabel());
                    if (relabel != null) {
                        clock.setLabel(relabel);
                        clock.setCode(worldClockShortCode(relabel));
                        DBHelper.store(clock);
                        relabeled++;
                    }
                }
                // Rewrite sync-owned ids to the reported positions
                // so the screen shows the watch's order. Two phases
                // (delete every old row, then insert every copy):
                // a swap of two cities makes each desired id the
                // other's current id. Fields other than the id are
                // copied as they are. Gated on a trustworthy report
                // by reorderedSyncedWorldClockId, like deletion.
                final List<nodomain.freeyourgadget.gadgetbridge.entities.WorldClock> reorderFrom =
                        new ArrayList<>();
                final List<String> reorderTo = new ArrayList<>();
                for (final nodomain.freeyourgadget.gadgetbridge.entities.WorldClock clock : survivors) {
                    final String desiredId = reorderedSyncedWorldClockId(
                            clock.getWorldClockId(), codes);
                    if (desiredId != null) {
                        reorderFrom.add(clock);
                        reorderTo.add(desiredId);
                    }
                }
                for (final nodomain.freeyourgadget.gadgetbridge.entities.WorldClock clock : reorderFrom) {
                    daoSession.delete(clock);
                    existingIds.remove(clock.getWorldClockId());
                }
                for (int i = 0; i < reorderFrom.size(); i++) {
                    final nodomain.freeyourgadget.gadgetbridge.entities.WorldClock old =
                            reorderFrom.get(i);
                    final nodomain.freeyourgadget.gadgetbridge.entities.WorldClock clock =
                            new nodomain.freeyourgadget.gadgetbridge.entities.WorldClock();
                    clock.setEnabled(old.getEnabled());
                    clock.setTimeZoneId(old.getTimeZoneId());
                    clock.setLabel(old.getLabel());
                    clock.setCode(old.getCode());
                    clock.setDeviceId(old.getDeviceId());
                    clock.setUserId(old.getUserId());
                    clock.setWorldClockId(reorderTo.get(i));
                    DBHelper.store(clock);
                    existingIds.add(reorderTo.get(i));
                    reordered++;
                }
                int position = 0;
                for (final String code : new java.util.LinkedHashSet<>(codes)) {
                    final int codePosition = position++;
                    if (code == null || code.isEmpty()) {
                        continue;
                    }
                    final String timeZoneId = storedTimeZoneIdForWorldClockCode(code);
                    if (timeZoneForWorldClockCode(code) == null) {
                        unmapped++;
                    }
                    final String id = syncedWorldClockId(codePosition, code);
                    if (existingIds.contains(id) || existingCodes.contains(code)
                            || existingTimeZoneIds.contains(timeZoneId)) {
                        continue;
                    }
                    final String label = worldClockLabelForCode(code);
                    final nodomain.freeyourgadget.gadgetbridge.entities.WorldClock clock =
                            new nodomain.freeyourgadget.gadgetbridge.entities.WorldClock();
                    clock.setEnabled(true);
                    clock.setTimeZoneId(timeZoneId);
                    clock.setLabel(label);
                    clock.setCode(worldClockShortCode(label));
                    clock.setDeviceId(device.getId());
                    clock.setUserId(user.getId());
                    clock.setWorldClockId(id);
                    DBHelper.store(clock);
                    existingIds.add(id);
                    existingCodes.add(code);
                    existingTimeZoneIds.add(timeZoneId);
                    added++;
                }
            }
            // keptLocal rides along in the note when something else
            // changed; on its own it does not note every report.
            if (added > 0 || removed > 0 || unmapped > 0 || upgraded > 0
                    || relabeled > 0 || reordered > 0) {
                XiaomiConnectionDiagnostics.note("worldClocks synced added=" + added
                        + " removed=" + removed
                        + " unmapped=" + unmapped + " upgraded=" + upgraded
                        + " relabeled=" + relabeled + " reordered=" + reordered
                        + " keptLocal=" + keptLocal);
            }
        } catch (final Exception e) {
            LOG.error("Error syncing world clocks to database", e);
        }
    }

    public void onSetAlarms(final ArrayList<? extends Alarm> alarms) {
        final ArrayList<Alarm> copy = new ArrayList<>(alarms);
        sendWithFreshnessCheck(CMD_ALARMS_GET, () -> doSetAlarms(copy));
    }

    private void doSetAlarms(final ArrayList<? extends Alarm> alarms) {
        final List<Integer> alarmsToDelete = new ArrayList<>();

        pendingAlarmAcks = 0;

        for (final Alarm alarm : alarms) {
            final Alarm watchAlarm = watchAlarms.get(alarm.getPosition());

            if (alarm.getUnused() && watchAlarm == null) {
                // Disabled on both
                //LOG.debug("Alarm {} is unused on both", alarm.getPosition());
                continue;
            }

            if (alarm.getUnused() && watchAlarm != null) {
                // Delete from watch
                alarmsToDelete.add(watchAlarm.getPosition() + 1); // watch positions, not GB
                watchAlarms.remove(alarm.getPosition());
                LOG.debug("Delete alarm {} from watch", alarm.getPosition());
                continue;
            }

            if (watchAlarm != null && alarmsEqual(alarm, watchAlarm)) {
                //LOG.debug("Alarm {} is already up-to-date on watch", alarm.getPosition());
                continue;
            }

            final var hourMinute = WearCommon.HourMinute.newBuilder()
                    .setHour(alarm.getHour())
                    .setMinute(alarm.getMinute())
                    .build();

            final var alarmDetails = AlarmDetails.newBuilder()
                    .setTime(hourMinute)
                    .setEnabled(alarm.getEnabled())
                    .setSmart(alarm.getSmartWakeup() ? ALARM_SMART : ALARM_NORMAL);

            switch (alarm.getRepetition()) {
                case Alarm.ALARM_ONCE:
                    alarmDetails.setRepeatMode(REPETITION_ONCE);
                    break;
                case Alarm.ALARM_DAILY:
                    alarmDetails.setRepeatMode(REPETITION_DAILY);
                    break;
                default:
                    alarmDetails.setRepeatMode(REPETITION_WEEKLY);
                    alarmDetails.setRepeatFlags(alarm.getRepetition());
                    break;
            }

            final var schedule = Schedule.newBuilder();

            if (watchAlarm != null) {
                // update existing alarm
                LOG.debug("Update alarm {}", alarm.getPosition());
                watchAlarms.put(alarm.getPosition(), alarm);
                schedule.setEditAlarm(
                    AlarmInfo.newBuilder()
                        .setId(alarm.getPosition() + 1)
                        .setAlarmDetails(alarmDetails)
                        .build()
                );
            } else {
                LOG.debug("Create alarm {}", alarm.getPosition());
                // watchAlarms will be updated later, since we don't know the correct ID here
                pendingAlarmAcks++;
                schedule.setCreateAlarm(alarmDetails);
            }

            noteSetSent(watchAlarm == null ? CMD_ALARMS_CREATE : CMD_ALARMS_EDIT);
            getSupport().sendCommand(
                    (watchAlarm == null ? "create" : "update") + " alarm " + alarm.getPosition(),
                    XiaomiProto.Command.newBuilder()
                            .setType(COMMAND_TYPE)
                            .setSubtype(watchAlarm == null ? CMD_ALARMS_CREATE : CMD_ALARMS_EDIT)
                            .setSchedule(schedule)
                            .build()
            );
        }

        if (!alarmsToDelete.isEmpty()) {
            final var alarmDelete = AlarmDelete.newBuilder()
                    .addAllId(alarmsToDelete)
                    .build();

            final var schedule = Schedule.newBuilder()
                    .setDeleteAlarm(alarmDelete)
                    .build();

            noteSetSent(CMD_ALARMS_DELETE);
            getSupport().sendCommand(
                    "delete " + alarmsToDelete.size() + " unused alarms",
                    XiaomiProto.Command.newBuilder()
                            .setType(COMMAND_TYPE)
                            .setSubtype(CMD_ALARMS_DELETE)
                            .setSchedule(schedule)
                            .build()
            );
        }
    }

    public void requestAlarms() {
        sendGet(CMD_ALARMS_GET, "get alarms");
    }

    public void handleAlarms(final nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.Alarms alarms) {
        LOG.debug("Got {} alarms from the watch", alarms.getAlarmCount());
        // Count only: phone-alarm comparison happens on the debug
        // screen; watch alarms are never overwritten from here.
        XiaomiConnectionDiagnostics.note("watchAlarms count=" + alarms.getAlarmCount()
                + " max=" + alarms.getMaxAlarms());

        final GBDeviceEventUpdatePreferences eventUpdatePreferences = new GBDeviceEventUpdatePreferences()
                .withPreference(XiaomiPreferences.PREF_ALARM_SLOTS, alarms.getMaxAlarms());

        getSupport().evaluateGBDeviceEvent(eventUpdatePreferences);

        watchAlarms.clear();
        for (final var alarm : alarms.getAlarmList()) {
            final nodomain.freeyourgadget.gadgetbridge.entities.Alarm gbAlarm = new nodomain.freeyourgadget.gadgetbridge.entities.Alarm();
            gbAlarm.setUnused(false); // If the band sent it, it's not unused
            gbAlarm.setPosition(alarm.getId() - 1); // band id starts at 1
            gbAlarm.setEnabled(alarm.getAlarmDetails().getEnabled());
            gbAlarm.setSmartWakeup(alarm.getAlarmDetails().getSmart() == ALARM_SMART);
            gbAlarm.setHour(alarm.getAlarmDetails().getTime().getHour());
            gbAlarm.setMinute(alarm.getAlarmDetails().getTime().getMinute());
            switch (alarm.getAlarmDetails().getRepeatMode()) {
                case REPETITION_ONCE:
                    gbAlarm.setRepetition(Alarm.ALARM_ONCE);
                    break;
                case REPETITION_DAILY:
                    gbAlarm.setRepetition(Alarm.ALARM_DAILY);
                    break;
                case REPETITION_WEEKLY:
                    gbAlarm.setRepetition(alarm.getAlarmDetails().getRepeatFlags());
                    break;
            }

            watchAlarms.put(gbAlarm.getPosition(), gbAlarm);
        }

        final List<nodomain.freeyourgadget.gadgetbridge.entities.Alarm> dbAlarms = DBHelper.getAlarms(getSupport().getDevice());
        int numUpdatedAlarms = 0;

        for (nodomain.freeyourgadget.gadgetbridge.entities.Alarm alarm : dbAlarms) {
            final int pos = alarm.getPosition();
            final Alarm updatedAlarm = watchAlarms.get(pos);

            final boolean alarmNeedsUpdate;
            if (updatedAlarm == null) {
                alarmNeedsUpdate = !alarm.getUnused();
            } else {
                alarmNeedsUpdate = !alarmsEqual(alarm, updatedAlarm);
            }
            if (alarmNeedsUpdate) {
                numUpdatedAlarms++;
                LOG.info("Updating alarm index={}, unused={}", pos, updatedAlarm == null);
                alarm.setUnused(updatedAlarm == null);
                if (updatedAlarm != null) {
                    alarm.setEnabled(updatedAlarm.getEnabled());
                    alarm.setSmartWakeup(updatedAlarm.getSmartWakeup());
                    alarm.setHour(updatedAlarm.getHour());
                    alarm.setMinute(updatedAlarm.getMinute());
                    alarm.setRepetition(updatedAlarm.getRepetition());
                }
                DBHelper.store(alarm);
            }
        }

        if (numUpdatedAlarms > 0) {
            final Intent intent = new Intent(DeviceService.ACTION_SAVE_ALARMS);
            LocalBroadcastManager.getInstance(getSupport().getContext()).sendBroadcast(intent);
        }
        onGetResponse(CMD_ALARMS_GET);
    }

    private boolean alarmsEqual(final Alarm alarm1, final Alarm alarm2) {
        return alarm1.getUnused() == alarm2.getUnused() &&
                alarm1.getEnabled() == alarm2.getEnabled() &&
                alarm1.getSmartWakeup() == alarm2.getSmartWakeup() &&
                alarm1.getHour() == alarm2.getHour() &&
                alarm1.getMinute() == alarm2.getMinute() &&
                alarm1.getRepetition() == alarm2.getRepetition();
    }

    private boolean remindersEqual(final Reminder reminder1, final Reminder reminder2) {
        return Objects.equals(reminder1.getMessage(), reminder2.getMessage()) &&
                Objects.equals(reminder1.getDate(), reminder2.getDate()) &&
                reminder1.getRepetition() == reminder2.getRepetition();
    }

    private void handleSleepModeConfig(final nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.SleepMode sleepMode) {
        LOG.debug("Got sleep mode config");

        final String start = XiaomiPreferences.prefFromHourMin(sleepMode.getSchedule().getStart());
        final String end = XiaomiPreferences.prefFromHourMin(sleepMode.getSchedule().getEnd());
        lastSleepModeFingerprint = sleepMode.getEnabled() + ":" + start + ":" + end;

        final GBDeviceEventUpdatePreferences eventUpdatePreferences = new GBDeviceEventUpdatePreferences()
                .withPreference(XiaomiPreferences.FEAT_SLEEP_MODE_SCHEDULE, true)
                .withPreference("prefs_enable_sleep_time", null)
                .withPreference(DeviceSettingsPreferenceConst.PREF_SLEEP_MODE_SCHEDULE_ENABLED, sleepMode.getEnabled())
                .withPreference(DeviceSettingsPreferenceConst.PREF_SLEEP_MODE_SCHEDULE_START, start)
                .withPreference(DeviceSettingsPreferenceConst.PREF_SLEEP_MODE_SCHEDULE_END, end);

        getSupport().evaluateGBDeviceEvent(eventUpdatePreferences);
        onGetResponse(CMD_SLEEP_MODE_GET);
    }

    private void setSleepModeConfig() {
        // Capture the intended values now: a freshness GET response
        // overwrites the preferences with the watch state, and the
        // held send must still carry the user's edit if it runs.
        final Prefs prefs = getDevicePrefs();
        final boolean enabled = prefs.getBoolean(DeviceSettingsPreferenceConst.PREF_SLEEP_MODE_SCHEDULE_ENABLED, false);
        final Date start = prefs.getTimePreference(DeviceSettingsPreferenceConst.PREF_SLEEP_MODE_SCHEDULE_START, "22:00");
        final Date end = prefs.getTimePreference(DeviceSettingsPreferenceConst.PREF_SLEEP_MODE_SCHEDULE_END, "06:00");
        sendWithFreshnessCheck(CMD_SLEEP_MODE_GET,
                () -> doSetSleepModeConfig(enabled, start, end));
    }

    private void doSetSleepModeConfig(final boolean enabled, final Date start, final Date end) {
        LOG.debug("Set sleep mode config");

        final var sleepMode = nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.SleepMode.newBuilder()
                .setEnabled(enabled)
                .setSchedule(nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.SleepModeSchedule.newBuilder()
                        .setUnknown3(0)
                        .setStart(XiaomiPreferences.prefToHourMin(start))
                        .setEnd(XiaomiPreferences.prefToHourMin(end)))
                .build();

        noteSetSent(CMD_SLEEP_MODE_SET);
        lastSleepModeFingerprint = enabled + ":"
                + XiaomiPreferences.prefFromHourMin(XiaomiPreferences.prefToHourMin(start)) + ":"
                + XiaomiPreferences.prefFromHourMin(XiaomiPreferences.prefToHourMin(end));
        getSupport().sendCommand(
                "set sleep mode",
                XiaomiProto.Command.newBuilder()
                        .setType(COMMAND_TYPE)
                        .setSubtype(CMD_SLEEP_MODE_SET)
                        .setSchedule(Schedule.newBuilder().setSleepMode(sleepMode))
                        .build()
        );
    }
}
