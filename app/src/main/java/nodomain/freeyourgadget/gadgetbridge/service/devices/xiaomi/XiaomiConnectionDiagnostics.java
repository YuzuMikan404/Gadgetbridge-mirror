/*  Copyright (C) 2026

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
package nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi;

import android.content.Context;
import android.content.SharedPreferences;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import nodomain.freeyourgadget.gadgetbridge.GBApplication;
import nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.services.XiaomiHealthService;
import nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.services.XiaomiNotificationService;
import nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.services.XiaomiScheduleService;
import nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.services.XiaomiSystemService;
import nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.services.XiaomiWeatherService;

/**
 * Automatic per-connection record for Xiaomi watches, shown in the debug
 * screen so reconnect behaviour can be judged without extracting logs.
 *
 * Only command numbers, timings, counters and firmware/model strings are
 * stored. No addresses, serial numbers, keys, notification content or
 * health values are recorded. Records from several Xiaomi devices are
 * separated by a one-way device tag (a salted hash; the salt stays in
 * private preferences and is never shown or shared), so no address is
 * stored while records still do not mix between devices.
 */
public final class XiaomiConnectionDiagnostics {
    private static final String PREFS_NAME = "xiaomi_connection_diagnostics";
    private static final String PREF_SESSIONS = "sessions";
    private static final String PREF_TAG_SALT = "device_tag_salt";
    /** A re-authentication without an intervening disconnect within this
     * window is the same connection, not a new one. Observed 2026-12-28:
     * two records 5 s apart, the first with a single battery request and
     * no battery, the second completing; every authentication success
     * used to start a fresh record and split one connection in two. */
    static final long REAUTH_MERGE_WINDOW_MS = 180_000L;
    /** A record with no battery that is replaced by a new connection of
     * the same device within this window never had a chance to complete;
     * it is shown but excluded from the battery verdict. */
    static final long SUPERSEDED_WINDOW_MS = 60_000L;
    private static final int MAX_SESSIONS = 10;
    public static final long BATTERY_TARGET_MS = 30_000L;

    /** How a capability is requested: an existing Java-side request that may
     * be re-sent, or receive-only (never sent by this code). */
    public enum Mode { EXISTING, NOT_SENT, PROBE }

    public static final class Capability {
        public final String label;
        public final int type;
        public final int subtype;
        public final Mode mode;

        Capability(final String label, final int type, final int subtype, final Mode mode) {
            this.label = label;
            this.type = type;
            this.subtype = subtype;
            this.mode = mode;
        }

        public String key() {
            return type + ":" + subtype;
        }
    }

    /**
     * Capability table. Numbers reference the Java-side service constants so
     * there is a single source. Entries marked PROBE rest on proto
     * comments plus the official feature list, so they are never sent
     * automatically: only an explicit tap on the diagnostics screen
     * sends the three read-only GETs once, and the response (or its
     * absence / empty shape) is recorded as evidence. No SET is sent
     * and no preference is changed from a probe response. Changing a
     * PROBE entry to EXISTING requires that recorded probe response
     * noted in the ledger, and the send-path scan script must pass.
     */
    public static final Capability[] CAPABILITIES = {
            new Capability("Battery", XiaomiSystemService.COMMAND_TYPE, XiaomiSystemService.CMD_BATTERY, Mode.EXISTING),
            new Capability("Device info / firmware", XiaomiSystemService.COMMAND_TYPE, XiaomiSystemService.CMD_DEVICE_INFO, Mode.EXISTING),
            new Capability("Camera remote", XiaomiSystemService.COMMAND_TYPE, XiaomiSystemService.CMD_CAMERA_REMOTE_GET, Mode.EXISTING),
            new Capability("Password feature", XiaomiSystemService.COMMAND_TYPE, XiaomiSystemService.CMD_PASSWORD_GET, Mode.EXISTING),
            new Capability("DND sync (misc setting get)", XiaomiSystemService.COMMAND_TYPE, XiaomiSystemService.CMD_MISC_SETTING_GET, Mode.PROBE),
            new Capability("Raise to wake", XiaomiSystemService.COMMAND_TYPE, XiaomiSystemService.CMD_RAISE_TO_WAKE_GET, Mode.PROBE),
            new Capability("Simple widgets / app layout", XiaomiSystemService.COMMAND_TYPE, XiaomiSystemService.CMD_SIMPLE_WIDGETS_GET, Mode.PROBE),
            new Capability("App layout (list/grid)", XiaomiSystemService.COMMAND_TYPE, XiaomiSystemService.CMD_APP_LAYOUT_GET, Mode.PROBE),
            new Capability("Display items / app layout", XiaomiSystemService.COMMAND_TYPE, XiaomiSystemService.CMD_DISPLAY_ITEMS_GET, Mode.EXISTING),
            new Capability("Workout types", XiaomiSystemService.COMMAND_TYPE, XiaomiSystemService.CMD_WORKOUT_TYPES_GET, Mode.EXISTING),
            new Capability("Widget screens", XiaomiSystemService.COMMAND_TYPE, XiaomiSystemService.CMD_WIDGET_SCREENS_GET, Mode.EXISTING),
            new Capability("Widget parts", XiaomiSystemService.COMMAND_TYPE, XiaomiSystemService.CMD_WIDGET_PARTS_GET, Mode.EXISTING),
            new Capability("Device state", XiaomiSystemService.COMMAND_TYPE, XiaomiSystemService.CMD_DEVICE_STATE_GET, Mode.EXISTING),
            // Requested by the existing vibration-patterns screen on
            // entry/refresh, not by the init burst: "not requested"
            // only means that screen was not opened this connection.
            new Capability("Vibration patterns", XiaomiSystemService.COMMAND_TYPE, XiaomiSystemService.CMD_VIBRATION_PATTERNS_GET, Mode.EXISTING),
            new Capability("Screen on on notifications", XiaomiNotificationService.COMMAND_TYPE, XiaomiNotificationService.CMD_SCREEN_ON_ON_NOTIFICATIONS_GET, Mode.EXISTING),
            new Capability("Canned messages", XiaomiNotificationService.COMMAND_TYPE, XiaomiNotificationService.CMD_CANNED_MESSAGES_GET, Mode.EXISTING),
            new Capability("SpO2 config", XiaomiHealthService.COMMAND_TYPE, XiaomiHealthService.CMD_CONFIG_SPO2_GET, Mode.EXISTING),
            new Capability("Heart rate config", XiaomiHealthService.COMMAND_TYPE, XiaomiHealthService.CMD_CONFIG_HEART_RATE_GET, Mode.EXISTING),
            new Capability("Standing reminder config", XiaomiHealthService.COMMAND_TYPE, XiaomiHealthService.CMD_CONFIG_STANDING_REMINDER_GET, Mode.EXISTING),
            new Capability("Stress config", XiaomiHealthService.COMMAND_TYPE, XiaomiHealthService.CMD_CONFIG_STRESS_GET, Mode.EXISTING),
            new Capability("Goal notification config", XiaomiHealthService.COMMAND_TYPE, XiaomiHealthService.CMD_CONFIG_GOAL_NOTIFICATION_GET, Mode.EXISTING),
            new Capability("Goals config", XiaomiHealthService.COMMAND_TYPE, XiaomiHealthService.CMD_CONFIG_GOALS_GET, Mode.EXISTING),
            new Capability("Vitality score config", XiaomiHealthService.COMMAND_TYPE, XiaomiHealthService.CMD_CONFIG_VITALITY_SCORE_GET, Mode.EXISTING),
            new Capability("Weather locations", XiaomiWeatherService.COMMAND_TYPE, XiaomiWeatherService.CMD_GET_LOCATIONS, Mode.EXISTING),
            new Capability("Alarms", XiaomiScheduleService.COMMAND_TYPE, XiaomiScheduleService.CMD_ALARMS_GET, Mode.EXISTING),
            new Capability("Sleep mode schedule", XiaomiScheduleService.COMMAND_TYPE, XiaomiScheduleService.CMD_SLEEP_MODE_GET, Mode.EXISTING),
            new Capability("World clocks", XiaomiScheduleService.COMMAND_TYPE, XiaomiScheduleService.CMD_WORLD_CLOCKS_GET, Mode.EXISTING),
            new Capability("Reminders", XiaomiScheduleService.COMMAND_TYPE, XiaomiScheduleService.CMD_REMINDERS_GET, Mode.EXISTING),
    };

    private static final Set<Long> TRACKED_KEYS = new LinkedHashSet<>();

    static {
        for (final Capability cap : CAPABILITIES) {
            TRACKED_KEYS.add(trackedKey(cap.type, cap.subtype));
        }
    }

    private static long trackedKey(final int type, final int subtype) {
        return ((long) type << 32) | (subtype & 0xffffffffL);
    }

    /** Only capability-table commands are recorded; everything else (for
     * example notification, music and activity traffic) is ignored so that
     * recording does not run on every packet. The check builds no string,
     * so it stays cheap on every packet. */
    public static boolean isTracked(final int type, final int subtype) {
        return TRACKED_KEYS.contains(trackedKey(type, subtype));
    }

    public static final class Session {
        public long startMs;
        public long batteryMs = -1;
        public int batteryAttempts;
        public int txWindowWarnings;
        public int rerequests;
        public int txWin = -1;
        public String auth = "";
        public String firmware = "";
        public String model = "";
        public String notes = "";
        public String deviceTag = "";
        public int reauths;
        public String workoutTypes = "";
        // Three-stage receive accounting and failure counters. Received
        // counts every command handed to the dispatcher, valid those
        // that passed parse/subtype/auth/payload/status gates, and
        // processed those a service handled without failure.
        public int received;
        public int valid;
        public int processed;
        public int unknown;
        public int parseFailures;
        public int decryptFailures;
        public int unknownChannels;
        public int duplicates;
        public int seqGaps;
        public int forgottenUnacked;
        public int preAuthDropped;
        public int badPayloadDropped;
        public int emptyResponseDropped;
        public int missingRequiredDropped;
        public int noSubtypeDropped;
        public String badPayloadItems = "";
        // Result-specific counted items, so the capability list can
        // tell an empty-payload answer (for example device state
        // 2:78) from no answer at all; badPayloadItems alone mixes
        // empty, missing-required and no-subtype drops.
        public String emptyItems = "";
        public String missingItems = "";
        public String watchedUnknown = "";
        public int badStatusDropped;
        public int heldPreAuthSends;
        public int notificationsSent;
        public int ackSent;
        public int ackReceived;
        public int firstBurstResponses;
        public long firstResponseMs = -1;
        public String events = "";
        public String timings = "";
        public String unhandled = "";
        // Authentication completion time (epoch ms); startMs is when
        // recording began, which may be before authentication (the
        // pre-auth pending buffer). Battery timing is measured from
        // authMs. authCompleted is 0 for a record that ended before
        // authentication succeeded; such records are shown but do
        // not count toward the battery verdict.
        public long authMs;
        public int authCompleted = 1;
        public int failed;
        public int heldExpired;
        public int windowDropped;
        public int requestEvents;
        public int standingChecked;
        public int standingSeen;
        public int dataPacketsSent;
        public String windowDroppedItems = "";
        /** feat_* preference keys that appeared this session
         * (settings-UI appearance check; key names only). */
        public String featKeys = "";
        // Blood-pressure sample presence counter (judicial audit
        // 2026-12-29, point 4): judged by counter, not by
        // substring search over the bounded event list, so an
        // event pushed out of the bound does not read as "no".
        // Count only; no value.
        public int bloodPressureSampleReceived;
        // Per-capability receive accounting (command numbers,
        // times and counts only; no payload or personal data):
        // capabilityRx entries are "17:10+<lastRxEpochMs>x<total>
        // r<afterRequest>s<spontaneous>", lastRequestTimes entries
        // are "17:10+<lastRequestEpochMs>", and outstandingRequests
        // is the comma-separated counted list ("17:10x2") of
        // requests still awaiting an answer per capability key
        // (records written before counting hold plain keys, read
        // as one). A handled receive is "after-request" when an
        // outstanding request exists for its key (one is then
        // consumed) and "spontaneous" when none was outstanding:
        // the watch sent it on its own, or it is an extra answer
        // beyond the requests sent. Precision limit (judicial
        // audit 2026-12-29, point 4): the protocol has no
        // correlation id, so a delayed answer to an earlier
        // request and a spontaneous report cannot be told apart
        // with certainty; the counts are evidence, not proof.
        // Outstanding marks are not carried across authentication
        // (absorb drops the pre-auth buffer's marks), so a receive
        // right after re-authentication can read as spontaneous
        // even if it answers a pre-auth request. Both lists are
        // bounded by the capability table size, since only tracked
        // keys are ever recorded in them.
        public String capabilityRx = "";
        public String lastRequestTimes = "";
        public String outstandingRequests = "";
        // Record-only evidence for the three not-sent items (DND
        // sync, raise to wake, simple widgets) and their
        // neighbours: bounded entries "seq+epochMs 2:subtype
        // detail" (marker entries read "seq+epochMs marker
        // detail"), numeric skeleton only, so a watch-side
        // operation can be matched to what arrived, in order.
        public String unsent3Evidence = "";
        // Latest display-items / widget-screens summary only
        // (counts, layouts and app codes; overwritten, never
        // appended, so layout refreshes cannot crowd the
        // evidence list above out of its bound).
        public String layoutSummary = "";
        // Detailed command timeline (latest 200 entries):
        // "+<relMs>ms rx|tx <type>:<subtype> len=<payload bytes>"
        // for every protobuf command received or handed to the
        // transport, unknown and unhandled included. Direction,
        // command numbers, relative time and payload length only:
        // never payload content, text, health values or addresses.
        // timelineDropped counts older entries pushed out of the
        // bound, so the truncation is shown, never silent.
        public String timeline = "";
        public int timelineDropped;
        // A/B condition written by records from before the A/B
        // experiment was removed (field 16). Read-only: new
        // records never set it, it is preserved verbatim when an
        // old record is re-saved, shown in the report, and a
        // non-BASELINE value excludes the record from the battery
        // verdict because that connection ran under altered
        // pacing/retry behaviour.
        public String legacyCondition = "";
        public final Set<String> requests = new LinkedHashSet<>();
        public final Set<String> responses = new LinkedHashSet<>();

        String serialize() {
            return startMs + "|" + batteryMs + "|" + batteryAttempts + "|"
                    + txWindowWarnings + "|" + txWin + "|" + sanitize(auth) + "|"
                    + sanitize(firmware) + "|" + sanitize(model) + "|" + sanitize(notes) + "|"
                    + String.join(",", requests) + "|" + String.join(",", responses)
                    + "|" + rerequests + "|" + sanitize(deviceTag) + "|" + reauths
                    + "|" + sanitize(workoutTypes)
                    + "|" + received + "," + valid + "," + processed + "," + unknown
                    + "," + parseFailures + "," + decryptFailures + "," + unknownChannels
                    + "," + duplicates + "," + seqGaps + "," + forgottenUnacked
                    + "," + preAuthDropped + "," + badPayloadDropped + "," + badStatusDropped
                    + "," + heldPreAuthSends + "," + notificationsSent
                    + "," + firstBurstResponses + "," + firstResponseMs
                    + ",-1," + ackSent + "," + ackReceived
                    + "," + authMs + "," + authCompleted + "," + failed
                    + "," + heldExpired + "," + windowDropped + "," + requestEvents
                    + "," + standingChecked + "," + standingSeen + "," + dataPacketsSent
                    + "," + emptyResponseDropped + "," + missingRequiredDropped
                    + "," + noSubtypeDropped
                    // Neutral values keep the positions of the
                    // counters and field written by older records,
                    // so records from before and after still parse
                    // with every later field in place.
                    + ",0,0,0,0," + bloodPressureSampleReceived
                    + "," + timelineDropped
                    + "|" + sanitize(legacyCondition)
                    + "|" + sanitize(events)
                    + "|" + sanitize(timings) + "|" + sanitize(unhandled)
                    + "|" + sanitize(windowDroppedItems)
                    + "|" + sanitize(featKeys)
                    + "|" + sanitize(badPayloadItems)
                    + "|" + sanitize(watchedUnknown)
                    + "|" + sanitize(emptyItems)
                    + "|" + sanitize(missingItems)
                    + "|" + sanitize(capabilityRx)
                    + "|" + sanitize(lastRequestTimes)
                    + "|" + sanitize(outstandingRequests)
                    + "|" + sanitize(unsent3Evidence)
                    + "|" + sanitize(layoutSummary)
                    + "|" + sanitize(timeline);
        }

        static Session deserialize(final String line) {
            final String[] p = line.split("\\|", -1);
            if (p.length < 11) {
                return null;
            }
            try {
                final Session s = new Session();
                s.startMs = Long.parseLong(p[0]);
                s.batteryMs = Long.parseLong(p[1]);
                s.batteryAttempts = Integer.parseInt(p[2]);
                s.txWindowWarnings = Integer.parseInt(p[3]);
                s.txWin = Integer.parseInt(p[4]);
                s.auth = p[5];
                s.firmware = p[6];
                s.model = p[7];
                s.notes = p[8];
                if (!p[9].isEmpty()) {
                    for (final String r : p[9].split(",")) s.requests.add(r);
                }
                if (!p[10].isEmpty()) {
                    for (final String r : p[10].split(",")) s.responses.add(r);
                }
                if (p.length > 11) {
                    s.rerequests = Integer.parseInt(p[11]);
                }
                if (p.length > 12) {
                    s.deviceTag = p[12];
                }
                if (p.length > 13) {
                    s.reauths = Integer.parseInt(p[13]);
                }
                if (p.length > 14) {
                    s.workoutTypes = p[14];
                }
                if (p.length > 15 && !p[15].isEmpty()) {
                    final String[] c = p[15].split(",");
                    final long[] v = new long[c.length];
                    for (int i = 0; i < c.length; i++) v[i] = Long.parseLong(c[i]);
                    if (v.length > 0) s.received = (int) v[0];
                    if (v.length > 1) s.valid = (int) v[1];
                    if (v.length > 2) s.processed = (int) v[2];
                    if (v.length > 3) s.unknown = (int) v[3];
                    if (v.length > 4) s.parseFailures = (int) v[4];
                    if (v.length > 5) s.decryptFailures = (int) v[5];
                    if (v.length > 6) s.unknownChannels = (int) v[6];
                    if (v.length > 7) s.duplicates = (int) v[7];
                    if (v.length > 8) s.seqGaps = (int) v[8];
                    if (v.length > 9) s.forgottenUnacked = (int) v[9];
                    if (v.length > 10) s.preAuthDropped = (int) v[10];
                    if (v.length > 11) s.badPayloadDropped = (int) v[11];
                    if (v.length > 12) s.badStatusDropped = (int) v[12];
                    if (v.length > 13) s.heldPreAuthSends = (int) v[13];
                    if (v.length > 14) s.notificationsSent = (int) v[14];
                    if (v.length > 15) s.firstBurstResponses = (int) v[15];
                    if (v.length > 16) s.firstResponseMs = v[16];
                    if (v.length > 18) s.ackSent = (int) v[18];
                    if (v.length > 19) s.ackReceived = (int) v[19];
                    if (v.length > 20) s.authMs = v[20];
                    if (v.length > 21) s.authCompleted = (int) v[21];
                    if (v.length > 22) s.failed = (int) v[22];
                    if (v.length > 23) s.heldExpired = (int) v[23];
                    if (v.length > 24) s.windowDropped = (int) v[24];
                    if (v.length > 25) s.requestEvents = (int) v[25];
                    if (v.length > 26) s.standingChecked = (int) v[26];
                    if (v.length > 27) s.standingSeen = (int) v[27];
                    if (v.length > 28) s.dataPacketsSent = (int) v[28];
                    if (v.length > 29) s.emptyResponseDropped = (int) v[29];
                    if (v.length > 30) s.missingRequiredDropped = (int) v[30];
                    if (v.length > 31) s.noSubtypeDropped = (int) v[31];
                    if (v.length > 36) s.bloodPressureSampleReceived = (int) v[36];
                    if (v.length > 37) s.timelineDropped = (int) v[37];
                }
                // p[16] is the legacy A/B condition older records
                // wrote; new records write it empty. It is held
                // read-only (see legacyCondition) so the report can
                // name it and the verdict can exclude non-BASELINE
                // records, instead of silently treating an altered
                // connection as a normal one.
                if (p.length > 16) s.legacyCondition = p[16];
                if (p.length > 17) s.events = p[17];
                if (p.length > 18) s.timings = p[18];
                if (p.length > 19) s.unhandled = p[19];
                if (p.length > 20) s.windowDroppedItems = p[20];
                if (p.length > 21) s.featKeys = p[21];
                if (p.length > 22) s.badPayloadItems = p[22];
                if (p.length > 23) s.watchedUnknown = p[23];
                if (p.length > 24) s.emptyItems = p[24];
                if (p.length > 25) s.missingItems = p[25];
                // Appended receive-accounting fields; older records
                // end before these and read as empty, which the
                // report shows as "last rx not recorded".
                if (p.length > 26) s.capabilityRx = p[26];
                if (p.length > 27) s.lastRequestTimes = p[27];
                if (p.length > 28) s.outstandingRequests = p[28];
                if (p.length > 29) s.unsent3Evidence = p[29];
                if (p.length > 30) s.layoutSummary = p[30];
                // Appended timeline field; older records read empty.
                if (p.length > 31) s.timeline = p[31];
                return s;
            } catch (final NumberFormatException e) {
                return null;
            }
        }
    }

    private static Session current;
    /**
     * Pre-authentication recording buffer. Recording starts when a
     * connection attempt begins, not when authentication succeeds:
     * pre-auth drops, held sends, parse/decrypt failures,
     * re-authentication triggers and link loss before authentication
     * are recorded here and handed over to the session on
     * authentication success, or stored as their own record if the
     * attempt ends (disconnect / auth failure) first.
     */
    private static Session pending;
    private static List<Session> cachedSessions;
    private static String pendingAuth = "";
    private static int pendingTxWin = -1;
    private static long lastPersistMs;

    /** The session recording goes to: the authenticated session, or
     * the pre-auth pending buffer (created on first use). */
    private static synchronized Session targetLocked() {
        if (current != null) {
            return current;
        }
        if (pending == null) {
            pending = new Session();
            pending.startMs = System.currentTimeMillis();
            pending.authCompleted = 0;
        }
        return pending;
    }

    /** Called when a connection attempt begins, so pre-auth
     * recording has a start time even if nothing else happens. */
    public static synchronized void onConnectionAttempt() {
        if (current != null) {
            return;
        }
        // A stale buffer left by stray recording after a disconnect
        // (no pre-auth activity, older than a minute) is not this
        // attempt's record.
        if (pending != null && !hasPreAuthActivity(pending)
                && System.currentTimeMillis() - pending.startMs > 60_000L) {
            pending = null;
        }
        targetLocked();
    }

    /** Whether a pending buffer holds evidence worth storing as a
     * record of its own. A lone event (for example keys cleared on
     * dispose after a disconnect) is not a connection attempt. */
    static boolean hasPreAuthActivity(final Session s) {
        return s != null && (s.received > 0 || s.parseFailures > 0
                || s.decryptFailures > 0 || s.unknownChannels > 0
                || s.preAuthDropped > 0 || s.ackSent > 0 || s.ackReceived > 0
                || !s.auth.isEmpty() || s.txWin >= 0);
    }

    /**
     * Fold a pending buffer into an existing session (re-auth).
     * Every Session field is accounted for (judicial audit
     * 2026-12-29, point 1): counters add, sets and counted
     * lists union/sum, bounded lists merge within their bound,
     * and the Remaining-evidence counters add, so nothing the
     * report shows is lost in the merge. The only fields not
     * taken from src are the connection-identity fields
     * (startMs, authMs, deviceTag), which stay dst's because
     * dst is the connection being continued; they are filled
     * from src only when dst has none. batteryMs keeps dst's
     * first-battery time when present (first arrival is the
     * measurement), likewise firstResponseMs keeps the
     * earliest recorded value. standingSeen is a presence
     * flag, so it merges by OR, not by sum.
     */
    static void absorb(final Session dst, final Session src) {
        // Identity: dst wins, src fills only when unset.
        if (dst.startMs <= 0) dst.startMs = src.startMs;
        if (dst.authMs <= 0) dst.authMs = src.authMs;
        if (dst.deviceTag.isEmpty()) dst.deviceTag = src.deviceTag;
        if (dst.auth.isEmpty()) dst.auth = src.auth;
        if (dst.firmware.isEmpty()) dst.firmware = src.firmware;
        if (dst.model.isEmpty()) dst.model = src.model;
        if (dst.txWin < 0) dst.txWin = src.txWin;
        dst.authCompleted = Math.max(dst.authCompleted, src.authCompleted);
        // First-arrival timings: keep the earliest recorded.
        if (dst.batteryMs < 0) dst.batteryMs = src.batteryMs;
        if (dst.firstResponseMs < 0
                || (src.firstResponseMs >= 0
                        && src.firstResponseMs < dst.firstResponseMs)) {
            dst.firstResponseMs = src.firstResponseMs;
        }
        // Counters add.
        dst.batteryAttempts += src.batteryAttempts;
        dst.txWindowWarnings += src.txWindowWarnings;
        dst.rerequests += src.rerequests;
        dst.reauths += src.reauths;
        dst.received += src.received;
        dst.valid += src.valid;
        dst.processed += src.processed;
        dst.unknown += src.unknown;
        dst.parseFailures += src.parseFailures;
        dst.decryptFailures += src.decryptFailures;
        dst.unknownChannels += src.unknownChannels;
        dst.duplicates += src.duplicates;
        dst.seqGaps += src.seqGaps;
        dst.forgottenUnacked += src.forgottenUnacked;
        dst.preAuthDropped += src.preAuthDropped;
        dst.badPayloadDropped += src.badPayloadDropped;
        dst.emptyResponseDropped += src.emptyResponseDropped;
        dst.missingRequiredDropped += src.missingRequiredDropped;
        dst.noSubtypeDropped += src.noSubtypeDropped;
        dst.badStatusDropped += src.badStatusDropped;
        dst.heldPreAuthSends += src.heldPreAuthSends;
        dst.heldExpired += src.heldExpired;
        dst.windowDropped += src.windowDropped;
        dst.failed += src.failed;
        dst.notificationsSent += src.notificationsSent;
        dst.ackSent += src.ackSent;
        dst.ackReceived += src.ackReceived;
        dst.firstBurstResponses += src.firstBurstResponses;
        dst.requestEvents += src.requestEvents;
        dst.standingChecked += src.standingChecked;
        dst.standingSeen = Math.max(dst.standingSeen, src.standingSeen);
        dst.dataPacketsSent += src.dataPacketsSent;
        dst.bloodPressureSampleReceived += src.bloodPressureSampleReceived;
        // Sets and counted lists union / sum per key.
        dst.requests.addAll(src.requests);
        dst.responses.addAll(src.responses);
        dst.badPayloadItems = mergeCounted(dst.badPayloadItems, src.badPayloadItems);
        dst.emptyItems = mergeCounted(dst.emptyItems, src.emptyItems);
        dst.missingItems = mergeCounted(dst.missingItems, src.missingItems);
        dst.watchedUnknown = mergeCounted(dst.watchedUnknown, src.watchedUnknown);
        dst.unsent3Evidence = mergeUnsent3(dst.unsent3Evidence, src.unsent3Evidence);
        if (dst.layoutSummary.isEmpty()) dst.layoutSummary = src.layoutSummary;
        dst.windowDroppedItems = mergeCounted(dst.windowDroppedItems, src.windowDroppedItems);
        dst.unhandled = mergeCsvUnion(dst.unhandled, src.unhandled, 300);
        dst.featKeys = mergeCsvUnion(dst.featKeys, src.featKeys, 600);
        dst.workoutTypes = mergeCsvUnion(dst.workoutTypes, src.workoutTypes, 1200);
        dst.timings = mergeTimings(dst.timings, src.timings);
        // Receive accounting: counts sum, last times keep the
        // latest. Outstanding requests are NOT merged: src is the
        // pre-authentication buffer, and carrying its marks into
        // the authenticated session would misclassify a later
        // spontaneous receive as after-request (audit point 4).
        // dst keeps its own marks.
        dst.capabilityRx = mergeCapabilityRx(dst.capabilityRx, src.capabilityRx);
        dst.lastRequestTimes = mergeLastRequestTimes(
                dst.lastRequestTimes, src.lastRequestTimes);
        dst.events = mergeEvents(dst.events, src.events);
        final int timelineBefore = timelineEntryCount(dst.timeline)
                + timelineEntryCount(src.timeline);
        dst.timeline = mergeTimeline(dst.timeline, dst.startMs,
                src.timeline, src.startMs);
        dst.timelineDropped += src.timelineDropped
                + Math.max(0, timelineBefore - timelineEntryCount(dst.timeline));
        for (final String entry : src.notes.split("; ")) {
            dst.notes = appendNote(dst.notes, entry);
        }
    }

    /** Union of two comma-separated lists, order preserved,
     * bounded: entries that no longer fit are dropped from the
     * tail of the merged list, never silently reordered. */
    static String mergeCsvUnion(final String dst, final String src,
                                final int maxLength) {
        final LinkedHashSet<String> entries = new LinkedHashSet<>();
        for (final String list : new String[]{dst, src}) {
            if (list == null || list.isEmpty()) {
                continue;
            }
            for (final String entry : list.split(",")) {
                if (!entry.isEmpty()) {
                    entries.add(entry);
                }
            }
        }
        final StringBuilder sb = new StringBuilder();
        for (final String entry : entries) {
            final int needed = sb.length() == 0 ? entry.length()
                    : sb.length() + 1 + entry.length();
            if (needed > maxLength) {
                break;
            }
            if (sb.length() > 0) sb.append(',');
            sb.append(entry);
        }
        return sb.toString();
    }

    /**
     * Merge two capability-timing lists ("2:2+3100..5200x3"):
     * per key the earliest first time, the latest last time
     * and the summed repeat count are kept, in the same shape
     * appendTiming writes. Malformed entries are kept once.
     */
    static String mergeTimings(final String dst, final String src) {
        final java.util.Map<String, long[]> byKey =
                new java.util.LinkedHashMap<>();
        final List<String> malformed = new ArrayList<>();
        for (final String list : new String[]{dst, src}) {
            if (list == null || list.isEmpty()) {
                continue;
            }
            for (final String entry : list.split(",")) {
                final int plus = entry.indexOf('+');
                if (plus <= 0) {
                    if (!entry.isEmpty() && !malformed.contains(entry)) {
                        malformed.add(entry);
                    }
                    continue;
                }
                final String key = entry.substring(0, plus);
                final String rest = entry.substring(plus + 1);
                try {
                    final int dots = rest.indexOf("..");
                    final long first = Long.parseLong(
                            dots >= 0 ? rest.substring(0, dots) : rest);
                    long last = first;
                    long count = 1;
                    if (dots >= 0) {
                        final String tail = rest.substring(dots + 2);
                        final int xAt = tail.lastIndexOf('x');
                        if (xAt > 0) {
                            last = Long.parseLong(tail.substring(0, xAt));
                            count = Long.parseLong(tail.substring(xAt + 1));
                        } else {
                            last = Long.parseLong(tail);
                            count = 2;
                        }
                    }
                    final long[] cur = byKey.get(key);
                    if (cur == null) {
                        byKey.put(key, new long[]{first, last, count});
                    } else {
                        cur[0] = Math.min(cur[0], first);
                        cur[1] = Math.max(cur[1], last);
                        cur[2] += count;
                    }
                } catch (final NumberFormatException e) {
                    if (!malformed.contains(entry)) {
                        malformed.add(entry);
                    }
                }
            }
        }
        final StringBuilder sb = new StringBuilder();
        byKey.forEach((key, v) -> {
            if (sb.length() > 0) sb.append(',');
            sb.append(key).append('+').append(v[0]);
            if (v[2] > 1) {
                sb.append("..").append(v[1]).append('x').append(v[2]);
            }
        });
        for (final String entry : malformed) {
            if (sb.length() > 0) sb.append(',');
            sb.append(entry);
        }
        return sb.toString();
    }

    /**
     * One capability receive entry: "17:10+<lastRxEpochMs>x<total>
     * r<afterRequest>s<spontaneous>". Returns
     * {lastRxEpochMs, total, afterRequest, spontaneous} for the
     * key, or null when the key has no recorded receive (or the
     * entry is malformed, which reads as not recorded rather than
     * as a guessed count).
     */
    static long[] capabilityRxEntry(final String items, final String key) {
        if (items == null || items.isEmpty()) {
            return null;
        }
        for (final String entry : items.split(",")) {
            if (!entry.startsWith(key + "+")) {
                continue;
            }
            final String rest = entry.substring(key.length() + 1);
            final int xAt = rest.indexOf('x');
            final int rAt = xAt < 0 ? -1 : rest.indexOf('r', xAt);
            final int sAt = rAt < 0 ? -1 : rest.indexOf('s', rAt);
            if (xAt <= 0 || rAt <= xAt || sAt <= rAt) {
                return null;
            }
            try {
                return new long[]{
                        Long.parseLong(rest.substring(0, xAt)),
                        Long.parseLong(rest.substring(xAt + 1, rAt)),
                        Long.parseLong(rest.substring(rAt + 1, sAt)),
                        Long.parseLong(rest.substring(sAt + 1))};
            } catch (final NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    /** Record one handled receive of a capability key. */
    static String appendCapabilityRx(final String items, final String key,
                                     final long rxEpochMs,
                                     final boolean afterRequest) {
        final long[] cur = capabilityRxEntry(items, key);
        final long total = (cur == null ? 0 : cur[1]) + 1;
        final long after = (cur == null ? 0 : cur[2]) + (afterRequest ? 1 : 0);
        final long spontaneous = (cur == null ? 0 : cur[3])
                + (afterRequest ? 0 : 1);
        final String entry = key + "+" + rxEpochMs + "x" + total
                + "r" + after + "s" + spontaneous;
        if (items == null || items.isEmpty()) {
            return entry;
        }
        final String[] entries = items.split(",");
        for (int i = 0; i < entries.length; i++) {
            if (entries[i].startsWith(key + "+")) {
                entries[i] = entry;
                return String.join(",", entries);
            }
        }
        return items + "," + entry;
    }

    /** Merge two capabilityRx lists: per key the latest last-rx
     * time and the summed counts. Malformed entries are kept
     * once, as in mergeTimings. */
    static String mergeCapabilityRx(final String dst, final String src) {
        final java.util.Map<String, long[]> byKey =
                new java.util.LinkedHashMap<>();
        final List<String> malformed = new ArrayList<>();
        for (final String list : new String[]{dst, src}) {
            if (list == null || list.isEmpty()) {
                continue;
            }
            for (final String entry : list.split(",")) {
                final int plus = entry.indexOf('+');
                final long[] parsed = plus <= 0 ? null
                        : capabilityRxEntry(entry, entry.substring(0, plus));
                if (parsed == null) {
                    if (!entry.isEmpty() && !malformed.contains(entry)) {
                        malformed.add(entry);
                    }
                    continue;
                }
                final String key = entry.substring(0, plus);
                final long[] cur = byKey.get(key);
                if (cur == null) {
                    byKey.put(key, parsed);
                } else {
                    cur[0] = Math.max(cur[0], parsed[0]);
                    cur[1] += parsed[1];
                    cur[2] += parsed[2];
                    cur[3] += parsed[3];
                }
            }
        }
        final StringBuilder sb = new StringBuilder();
        byKey.forEach((key, v) -> {
            if (sb.length() > 0) sb.append(',');
            sb.append(key).append('+').append(v[0]).append('x').append(v[1])
                    .append('r').append(v[2]).append('s').append(v[3]);
        });
        for (final String entry : malformed) {
            if (sb.length() > 0) sb.append(',');
            sb.append(entry);
        }
        return sb.toString();
    }

    /** Last request time (epoch ms) recorded for a key, or -1. */
    static long lastRequestMs(final String items, final String key) {
        if (items == null || items.isEmpty()) {
            return -1;
        }
        for (final String entry : items.split(",")) {
            if (entry.startsWith(key + "+")) {
                try {
                    return Long.parseLong(entry.substring(key.length() + 1));
                } catch (final NumberFormatException e) {
                    return -1;
                }
            }
        }
        return -1;
    }

    /** Record the last request time of a capability key. */
    static String appendLastRequest(final String items, final String key,
                                    final long requestEpochMs) {
        final String entry = key + "+" + requestEpochMs;
        if (items == null || items.isEmpty()) {
            return entry;
        }
        final String[] entries = items.split(",");
        for (int i = 0; i < entries.length; i++) {
            if (entries[i].startsWith(key + "+")) {
                entries[i] = entry;
                return String.join(",", entries);
            }
        }
        return items + "," + entry;
    }

    /** Merge two lastRequestTimes lists, latest time per key. */
    static String mergeLastRequestTimes(final String dst, final String src) {
        String merged = dst == null ? "" : dst;
        if (src == null || src.isEmpty()) {
            return merged;
        }
        for (final String entry : src.split(",")) {
            final int plus = entry.indexOf('+');
            if (plus <= 0) {
                continue;
            }
            final String key = entry.substring(0, plus);
            final long srcMs = lastRequestMs(entry, key);
            if (srcMs > lastRequestMs(merged, key)) {
                merged = appendLastRequest(merged, key, srcMs);
            }
        }
        return merged;
    }

    /** Outstanding count for one key; a plain legacy entry is 1. */
    static int outstandingCount(final String items, final String key) {
        if (items == null || items.isEmpty()) {
            return 0;
        }
        for (final String entry : items.split(",")) {
            if (entry.equals(key)) {
                return 1;
            }
            if (entry.startsWith(key + "x")) {
                try {
                    return Math.max(0,
                            Integer.parseInt(entry.substring(key.length() + 1)));
                } catch (final NumberFormatException e) {
                    return 0;
                }
            }
        }
        return 0;
    }

    /** Adds one outstanding request for the key (counted, so two
     * requests awaiting two answers classify both answers as
     * after-request; audit point 4). Bounded per key. */
    static String outstandingAdd(final String items, final String key) {
        final int count = outstandingCount(items, key);
        if (count >= 99) {
            return items == null ? "" : items;
        }
        return outstandingSet(items, key, count + 1);
    }

    /** Consumes one outstanding request for the key, if any. */
    static String outstandingConsume(final String items, final String key) {
        final int count = outstandingCount(items, key);
        if (count <= 0) {
            return items == null ? "" : items;
        }
        return outstandingSet(items, key, count - 1);
    }

    private static String outstandingSet(final String items, final String key,
                                         final int count) {
        final StringBuilder sb = new StringBuilder();
        if (items != null && !items.isEmpty()) {
            for (final String entry : items.split(",")) {
                if (entry.isEmpty() || entry.equals(key)
                        || entry.startsWith(key + "x")) {
                    continue;
                }
                if (sb.length() > 0) sb.append(',');
                sb.append(entry);
            }
        }
        if (count > 0) {
            if (sb.length() > 0) sb.append(',');
            sb.append(key).append('x').append(count);
        }
        return sb.toString();
    }

    /**
     * Whether a capability was received spontaneously (no
     * outstanding request) in this session. Records written
     * before receive accounting existed have no capabilityRx
     * entry; for those, a recorded response is the only evidence
     * available and is taken as before.
     */
    static boolean hasSpontaneousRx(final Session session, final String key) {
        final long[] rx = capabilityRxEntry(session.capabilityRx, key);
        if (rx != null) {
            return rx[3] > 0;
        }
        return session.responses.contains(key);
    }

    /**
     * Merge two event lists within the same 1400-character
     * bound appendEvent keeps: exact duplicate entries are
     * kept once, and when the bound is exceeded the oldest
     * whole entries are dropped, so the merge cannot grow
     * the record without limit.
     */
    static final int EVENTS_MAX_LENGTH = 1400;

    static String mergeEvents(final String dst, final String src) {
        final LinkedHashSet<String> entries = new LinkedHashSet<>();
        for (final String list : new String[]{dst, src}) {
            if (list == null || list.isEmpty()) {
                continue;
            }
            for (final String entry : list.split("; ")) {
                if (!entry.isEmpty()) {
                    entries.add(entry);
                }
            }
        }
        String joined = String.join("; ", entries);
        while (joined.length() > EVENTS_MAX_LENGTH) {
            final int cut = joined.indexOf("; ");
            if (cut < 0) {
                joined = joined.substring(joined.length() - EVENTS_MAX_LENGTH);
                break;
            }
            joined = joined.substring(cut + 2);
        }
        return joined;
    }

    /** Test-only: drop all in-memory diagnostic state. */
    public static synchronized void resetForTest() {
        current = null;
        pending = null;
        cachedSessions = null;
        pendingAuth = "";
        pendingTxWin = -1;
        lastPersistMs = 0;
        standingObservation = "";
        standingObservationForMs = Long.MIN_VALUE;
        worldClockCodesObservation = "";
        legacyKeysPurged = false;
    }

    private XiaomiConnectionDiagnostics() {
    }

    static String sanitize(final String value) {
        if (value == null) {
            return "";
        }
        return value.replaceAll("[^A-Za-z0-9 ._=/,:;+-]", "").trim();
    }

    private static SharedPreferences prefs() {
        final Context context = GBApplication.getContext();
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    // Keys written by diagnostics that no longer exist (the A/B
    // condition, the replies-allowed experiment and the four old
    // hand-entered records). They are deleted on first load and
    // on screen display, not only when the records are cleared,
    // so values entered on the old debug screen do not stay
    // stored with no way to see or delete them.
    private static final String[] LEGACY_KEYS = {
            "ab_condition", "replies_allowed_test",
            "manual_workout_memo"};
    private static boolean legacyKeysPurged;

    private static synchronized void purgeLegacyKeysLocked() {
        if (legacyKeysPurged) {
            return;
        }
        legacyKeysPurged = true;
        final SharedPreferences.Editor editor = prefs().edit();
        for (final String key : LEGACY_KEYS) {
            editor.remove(key);
        }
        editor.apply();
    }

    // Manual records: entered by hand on the debug screen, stored
    // only in private preferences on this phone, shown only on
    // that screen, never included in the shared masked report,
    // and deleted together with the diagnostics records.
    // Phone-side records for the not-sent items: the desired
    // raise-to-wake window and sensitivity, and the desired
    // app-layout and simple-widgets choices. Recorded so the
    // watch-side setting can be matched by hand; never sent
    // (no evidenced command). DND sync is covered by the
    // existing global notification filter preference instead
    // of a record.
    public static final String MANUAL_RAISE_WINDOW = "manual_raise_window";
    public static final String MANUAL_RAISE_SENSITIVITY = "manual_raise_sensitivity";
    public static final String MANUAL_APP_LAYOUT = "manual_app_layout";
    public static final String MANUAL_SIMPLE_WIDGETS = "manual_simple_widgets";
    // Restored phone-only alternatives (no evidenced watch path,
    // nothing sent): blood pressure, cycle start, moving time
    // and a LINE reply template for the open-on-phone route.
    public static final String MANUAL_BLOOD_PRESSURE = "manual_blood_pressure";
    public static final String MANUAL_CYCLE_START = "manual_cycle_start";
    public static final String MANUAL_TRAVEL_MINUTES = "manual_travel_minutes";
    public static final String MANUAL_LINE_REPLY = "manual_line_reply_template";
    private static final String[] MANUAL_KEYS = {
            MANUAL_RAISE_WINDOW, MANUAL_RAISE_SENSITIVITY,
            MANUAL_APP_LAYOUT, MANUAL_SIMPLE_WIDGETS,
            MANUAL_BLOOD_PRESSURE, MANUAL_CYCLE_START,
            MANUAL_TRAVEL_MINUTES, MANUAL_LINE_REPLY};

    public static String manualRecord(final String key) {
        try {
            final String value = prefs().getString(key, "");
            return value == null ? "" : value;
        } catch (final Exception e) {
            return "";
        }
    }

    public static void setManualRecord(final String key, final String value) {
        prefs().edit().putString(key, value == null ? "" : value.trim()).apply();
    }

    /** Screen-only manual-record display; never part of report(). */
    public static String manualRecordsDisplay() {
        purgeLegacyKeysLocked();
        final StringBuilder sb = new StringBuilder();
        sb.append("\nManual records (this phone only, not shared)\n");
        sb.append("  raise-to-wake window (set on watch by hand): ")
                .append(displayOrUnset(MANUAL_RAISE_WINDOW)).append('\n');
        sb.append("  raise-to-wake sensitivity (desired value, set on watch by hand): ")
                .append(displayOrUnset(MANUAL_RAISE_SENSITIVITY)).append('\n');
        sb.append("  app layout choice (list/grid, set on watch by hand): ")
                .append(displayOrUnset(MANUAL_APP_LAYOUT)).append('\n');
        sb.append("  simple widgets choice (on/off, set on watch by hand): ")
                .append(displayOrUnset(MANUAL_SIMPLE_WIDGETS)).append('\n');
        sb.append("  blood pressure (manual, this phone only): ")
                .append(displayOrUnset(MANUAL_BLOOD_PRESSURE)).append('\n');
        final String cycle = manualRecord(MANUAL_CYCLE_START);
        final long elapsed = cycle.isEmpty() ? -1
                : XiaomiRobustnessPolicy.cycleElapsedDays(cycle,
                        java.time.LocalDate.now().toString());
        sb.append("  cycle start (manual, no prediction): ")
                .append(cycle.isEmpty() ? "(not entered)"
                        : cycle + (elapsed >= 0 ? " (" + elapsed + " days ago)" : ""))
                .append('\n');
        final String travel = manualRecord(MANUAL_TRAVEL_MINUTES);
        sb.append("  moving time (manual): ")
                .append(travel.isEmpty() ? "(not entered)"
                        : XiaomiRobustnessPolicy.travelMinutesDisplay(travel))
                .append('\n');
        sb.append("  LINE reply template (open on phone, then paste): ")
                .append(displayOrUnset(MANUAL_LINE_REPLY)).append('\n');
        return sb.toString();
    }

    private static String displayOrUnset(final String key) {
        final String value = manualRecord(key);
        return value.isEmpty() ? "(not entered)" : value;
    }

    // Screen-only observations that may identify configured
    // content (world-clock codes) or carry a health-derived value
    // (standing hours): memory only, never persisted or shared.
    private static volatile String worldClockCodesObservation = "";
    private static volatile String standingObservation = "";

    public static void onWorldClockCodesObservation(final String codes) {
        worldClockCodesObservation = codes == null ? "" : codes;
    }

    public static String worldClockCodesObservation() {
        return worldClockCodesObservation;
    }

    // Timestamp of the daily summary the standing observation
    // belongs to, so when several days are processed in one
    // connection the newest day's observation is the one
    // shown, regardless of processing order (judicial audit
    // 2026-12-29, point 5).
    private static volatile long standingObservationForMs = Long.MIN_VALUE;

    public static void onStandingObservation(final String observation,
                                             final long summaryTimestampMs) {
        if (observation == null || observation.isEmpty()) {
            return;
        }
        if (summaryTimestampMs >= standingObservationForMs) {
            standingObservationForMs = summaryTimestampMs;
            standingObservation = observation;
        }
    }

    public static String standingObservation() {
        return standingObservation;
    }

    /** Settings-UI appearance: record the feat_* key name. */
    public static synchronized void onFeatAppeared(final String key) {
        final Session target = targetLocked();
        final String clean = sanitize(key);
        if (clean.isEmpty() || target.featKeys.contains(clean)) {
            return;
        }
        target.featKeys = target.featKeys.isEmpty() ? clean
                : target.featKeys + "," + clean;
        event("settings-ui appeared " + clean);
    }

    public static synchronized List<Session> sessions() {
        return new ArrayList<>(loadLocked());
    }

    private static synchronized List<Session> loadLocked() {
        if (cachedSessions == null) {
            purgeLegacyKeysLocked();
            cachedSessions = new ArrayList<>();
            final String stored = prefs().getString(PREF_SESSIONS, "");
            if (stored != null && !stored.isEmpty()) {
                for (final String line : stored.split("\n")) {
                    final Session s = Session.deserialize(line);
                    if (s != null) {
                        cachedSessions.add(s);
                    }
                }
            }
        }
        return cachedSessions;
    }

    /** Persist at most every 2 s for counter/event updates; the
     * in-memory session is what the report reads, and connection
     * start/end persist immediately, so throttling only bounds
     * preference writes on packet-heavy connections. */
    private static synchronized void persistLocked() {
        final long now = System.currentTimeMillis();
        if (now - lastPersistMs < 2_000L) {
            return;
        }
        persistForceLocked();
    }

    private static synchronized void persistForceLocked() {
        if (current == null) {
            return;
        }
        lastPersistMs = System.currentTimeMillis();
        final List<Session> all = loadLocked();
        // Replace the entry for this connection, or append it.
        boolean replaced = false;
        for (int i = 0; i < all.size(); i++) {
            if (all.get(i).startMs == current.startMs) {
                all.set(i, current);
                replaced = true;
                break;
            }
        }
        if (!replaced) {
            all.add(current);
        }
        while (all.size() > MAX_SESSIONS) {
            all.remove(0);
        }
        writeLocked(all);
    }

    private static synchronized void writeLocked(final List<Session> all) {
        final StringBuilder sb = new StringBuilder();
        for (final Session s : all) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(s.serialize());
        }
        prefs().edit().putString(PREF_SESSIONS, sb.toString()).apply();
    }

    public static synchronized void onAuthStatus(final String auth) {
        pendingAuth = sanitize(auth);
        final Session target = targetLocked();
        if (!pendingAuth.equals(target.auth)) {
            target.auth = pendingAuth;
            persistLocked();
        }
    }

    public static synchronized void onSessionConfig(final int txWin) {
        pendingTxWin = txWin;
        final Session target = targetLocked();
        if (target.txWin != txWin) {
            target.txWin = txWin;
            persistLocked();
        }
    }

    /** One-way per-device tag. The salt is generated once and kept in
     * private preferences; only the short tag is stored in a record or
     * shown, so a shared report cannot be reversed to an address. */
    static String deviceTagFor(final String salt, final String address) {
        if (salt == null || salt.isEmpty() || address == null || address.isEmpty()) {
            return "";
        }
        try {
            final byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest((salt + "|" + address).getBytes(StandardCharsets.UTF_8));
            final StringBuilder sb = new StringBuilder(8);
            for (int i = 0; i < 4; i++) {
                sb.append(String.format(Locale.ROOT, "%02x", digest[i]));
            }
            return sb.toString();
        } catch (final NoSuchAlgorithmException e) {
            return "";
        }
    }

    private static String deviceTagLocked(final String address) {
        if (address == null || address.isEmpty()) {
            return "";
        }
        String salt = prefs().getString(PREF_TAG_SALT, "");
        if (salt == null || salt.isEmpty()) {
            salt = UUID.randomUUID().toString();
            prefs().edit().putString(PREF_TAG_SALT, salt).apply();
        }
        return deviceTagFor(salt, address);
    }

    /** Whether an authentication success continues the current record
     * (no disconnect since it started, inside the merge window) instead
     * of starting a new connection record. Both device tags must be
     * present and equal: an empty tag means the address was unavailable
     * at that authentication (the current record is never restored from
     * storage, so this is not an old-format record), and merging on an
     * empty tag could fold a different device's authentication into this
     * record. */
    static boolean shouldMergeReauth(final Session current, final long nowMs,
                                     final String deviceTag) {
        return current != null
                && nowMs >= current.startMs
                && nowMs - current.startMs <= REAUTH_MERGE_WINDOW_MS
                && !current.deviceTag.isEmpty()
                && current.deviceTag.equals(deviceTag);
    }

    /**
     * Called when authentication succeeds and initialization is
     * about to run. Adopts the pre-auth pending buffer as the
     * session, so counters and events from before authentication
     * are part of the same record.
     *
     * @return true for a new connection record, false when this
     *         authentication merged into the current record
     *         (re-authentication without a disconnect)
     */
    public static synchronized boolean onConnected(final String deviceAddress) {
        final long now = System.currentTimeMillis();
        final String deviceTag = deviceTagLocked(deviceAddress);
        if (shouldMergeReauth(current, now, deviceTag)) {
            // Same connection re-authenticating: keep the original start,
            // requests, responses and battery timing so one connection is
            // not split into an incomplete record and a complete one.
            current.reauths++;
            current.auth = pendingAuth;
            if (pendingTxWin >= 0) {
                current.txWin = pendingTxWin;
            }
            if (pending != null) {
                absorb(current, pending);
                pending = null;
            }
            persistForceLocked();
            return false;
        }
        current = pending != null ? pending : new Session();
        pending = null;
        if (current.startMs <= 0) {
            current.startMs = now;
        }
        current.authMs = now;
        current.authCompleted = 1;
        if (!pendingAuth.isEmpty()) {
            current.auth = pendingAuth;
        }
        if (pendingTxWin >= 0) {
            current.txWin = pendingTxWin;
        }
        current.deviceTag = deviceTag;
        persistForceLocked();
        return true;
    }

    public static synchronized void onDisconnected() {
        // The realtime observation belongs to this connection only.
        clearRealtimeObservation();
        worldClockCodesObservation = "";
        standingObservation = "";
        standingObservationForMs = Long.MIN_VALUE;
        if (current == null && hasPreAuthActivity(pending)) {
            // The attempt ended before authentication (auth failure
            // or link loss): store the pre-auth record instead of
            // losing the counters and trigger events.
            current = pending;
            if (!pendingAuth.isEmpty()) {
                current.auth = pendingAuth;
            }
            if (pendingTxWin >= 0) {
                current.txWin = pendingTxWin;
            }
        }
        pending = null;
        // Keep the finished session visible until the next connection.
        persistForceLocked();
        current = null;
        pendingAuth = "";
        pendingTxWin = -1;
    }

    public static synchronized void onRequest(final int type, final int subtype) {
        onRequest(type, subtype, System.currentTimeMillis());
    }

    static synchronized void onRequest(final int type, final int subtype,
                                       final long nowMs) {
        if (!isTracked(type, subtype)) {
            return;
        }
        final Session target = targetLocked();
        // Distinct request kinds and total request events are both
        // kept: findings must not mix re-sends into the distinct
        // count, nor hide them.
        target.requestEvents++;
        final String key = type + ":" + subtype;
        target.requests.add(key);
        // Arm one outstanding-request count and remember when the
        // request was sent, so the next handled receive of this
        // key is classified after-request (and, for world clocks,
        // timed from this get) instead of spontaneous. Repeated
        // requests stack: two requests awaiting two answers
        // classify both answers as after-request.
        target.outstandingRequests = outstandingAdd(target.outstandingRequests, key);
        target.lastRequestTimes = appendLastRequest(
                target.lastRequestTimes, key, nowMs);
        if (type == XiaomiSystemService.COMMAND_TYPE
                && subtype == XiaomiSystemService.CMD_BATTERY && target.batteryMs < 0) {
            target.batteryAttempts++;
        }
        persistLocked();
    }

    public static synchronized void onResponse(final int type, final int subtype) {
        onResponse(type, subtype, System.currentTimeMillis());
    }

    static synchronized void onResponse(final int type, final int subtype,
                                        final long nowMs) {
        if (!isTracked(type, subtype)) {
            return;
        }
        // A received command may also be one the watch sent on its own;
        // "responded" in the report means received, not necessarily a reply.
        // The receive is classified against the outstanding-request
        // mark: answering an outstanding request clears it, and a
        // receive with none outstanding is spontaneous (sent by
        // the watch on its own, or an extra answer). Last receive
        // time and both counts are kept per capability; the
        // payload is never recorded.
        final Session target = targetLocked();
        final String key = type + ":" + subtype;
        final boolean afterRequest =
                outstandingCount(target.outstandingRequests, key) > 0;
        if (afterRequest) {
            target.outstandingRequests =
                    outstandingConsume(target.outstandingRequests, key);
        }
        target.responses.add(key);
        target.capabilityRx = appendCapabilityRx(
                target.capabilityRx, key, nowMs, afterRequest);
        if (type == XiaomiScheduleService.COMMAND_TYPE
                && subtype == XiaomiScheduleService.CMD_WORLD_CLOCKS_GET) {
            // World-clock receive event, timed from the last get
            // sent this session (sinceGetMs=none when the watch
            // sent the list without a get). Times and the
            // classification only; the codes themselves are
            // recorded by the schedule service as before.
            final long lastGetMs = lastRequestMs(target.lastRequestTimes, key);
            event("world clocks rx sinceGetMs="
                    + (lastGetMs < 0 ? "none" : String.valueOf(nowMs - lastGetMs))
                    + (afterRequest ? " after-request" : " spontaneous"));
        }
        persistLocked();
    }

    public static synchronized boolean hasResponded(final int type, final int subtype) {
        return current != null && current.responses.contains(type + ":" + subtype);
    }

    public static synchronized void onRerequest() {
        targetLocked().rerequests++;
        persistLocked();
    }

    public static synchronized void onBatteryLevel() {
        if (current == null || current.batteryMs >= 0) {
            return;
        }
        final long from = current.authMs > 0 ? current.authMs : current.startMs;
        current.batteryMs = System.currentTimeMillis() - from;
        persistLocked();
    }

    public static synchronized void onDeviceInfo(final String firmware, final String model) {
        final Session current = targetLocked();
        final String cleanFirmware = sanitize(firmware);
        final String cleanModel = sanitize(model);
        if (cleanFirmware.equals(current.firmware) && cleanModel.equals(current.model)) {
            return;
        }
        current.firmware = cleanFirmware;
        current.model = cleanModel;
        persistLocked();
    }

    /** Workout type codes reported by the watch (codes only, no personal
     * data), shown read-only in the report. */
    public static synchronized void onWorkoutTypes(final String codes) {
        final Session current = targetLocked();
        final String clean = sanitize(codes);
        if (clean.equals(current.workoutTypes)) {
            return;
        }
        current.workoutTypes = clean;
        persistLocked();
    }

    // In-memory only observation of the latest realtime-stats packet, for
    // comparing the raw fields with the interpreted heart rate on the
    // debug screen. Never persisted and never part of the shared report,
    // because it contains a health value. It is stamped with the
    // observation time and cleared on disconnect and when records are
    // cleared, so a stale value is not compared against the watch face.
    private static volatile String lastRealtimeObservation = "";

    public static void onRealtimeObservation(final String observation) {
        if (observation == null || observation.isEmpty()) {
            lastRealtimeObservation = "";
            return;
        }
        final String time = new SimpleDateFormat("HH:mm:ss", Locale.ROOT)
                .format(new Date());
        lastRealtimeObservation = "Observed at " + time + ": " + observation;
    }

    public static String realtimeObservation() {
        return lastRealtimeObservation;
    }

    static void clearRealtimeObservation() {
        lastRealtimeObservation = "";
    }

    static final int NOTES_MAX_LENGTH = 1200;

    /** Append one note entry, exact-entry de-duplicated, keeping the
     * newest entries within the bound: when full, the oldest whole
     * entries are dropped so a new record is never silently lost
     * behind old ones. */
    static String appendNote(final String notes, final String clean) {
        if (clean == null || clean.isEmpty()) {
            return notes;
        }
        for (final String entry : notes.split("; ")) {
            if (entry.equals(clean)) {
                return notes;
            }
        }
        String joined = notes.isEmpty() ? clean : notes + "; " + clean;
        while (joined.length() > NOTES_MAX_LENGTH) {
            final int cut = joined.indexOf("; ");
            if (cut < 0) {
                // Single oversized entry: keep its tail, bounded.
                joined = joined.substring(joined.length() - NOTES_MAX_LENGTH);
                break;
            }
            joined = joined.substring(cut + 2);
        }
        return joined;
    }

    public static synchronized void note(final String note) {
        final Session current = targetLocked();
        current.notes = appendNote(current.notes, sanitize(note));
        persistLocked();
    }

    // --- Three-stage counters, events and peripheral recording --------
    // Events carry only relative times, command numbers and counts:
    // no notification content, health values or identifiers.

    /**
     * Append an event, or bump its repeat count and last time if
     * the same event was already recorded. De-duplication must not
     * erase how many times something happened (for example window
     * drops): entries read "+123ms text (x3, last +456ms)".
     */
    static String appendEvent(final String events, final long relMs, final String what) {
        final String clean = sanitize(what);
        if (clean.isEmpty()) {
            return events;
        }
        final String[] entries = events.isEmpty() ? new String[0] : events.split("; ");
        for (int i = 0; i < entries.length; i++) {
            final String entry = entries[i];
            final int msEnd = entry.indexOf("ms ");
            if (msEnd < 0) {
                continue;
            }
            String text = entry.substring(msEnd + 3);
            int count = 1;
            final int repeatAt = text.lastIndexOf(" (x");
            if (repeatAt >= 0 && text.endsWith("ms)")) {
                try {
                    count = Integer.parseInt(
                            text.substring(repeatAt + 3, text.indexOf(',', repeatAt)));
                    text = text.substring(0, repeatAt);
                } catch (final NumberFormatException e) {
                    // Not a repeat suffix; treat the whole text as the event.
                }
            }
            if (text.equals(clean)) {
                entries[i] = entry.substring(0, msEnd + 3) + clean
                        + " (x" + (count + 1) + ", last +" + relMs + "ms)";
                return String.join("; ", entries);
            }
        }
        final String entry = "+" + relMs + "ms " + clean;
        String joined = events.isEmpty() ? entry : events + "; " + entry;
        // Keep the newest events, bounded so persistence stays cheap.
        while (joined.length() > EVENTS_MAX_LENGTH) {
            final int cut = joined.indexOf("; ");
            if (cut < 0) break;
            joined = joined.substring(cut + 2);
        }
        return joined;
    }

    /** First response time per capability, with repeat count and
     * last time: "2:2+3100" then "2:2+3100..5200x3". */
    static String appendTiming(final String timings, final int type,
                               final int subtype, final long relMs) {
        final String key = type + ":" + subtype + "+";
        final String[] entries = timings.isEmpty() ? new String[0] : timings.split(",");
        for (int i = 0; i < entries.length; i++) {
            if (entries[i].startsWith(key)) {
                final String rest = entries[i].substring(key.length());
                final int dots = rest.indexOf("..");
                final String first = dots >= 0 ? rest.substring(0, dots) : rest;
                int count = 1;
                final int xAt = rest.lastIndexOf('x');
                if (dots >= 0 && xAt > dots) {
                    try {
                        count = Integer.parseInt(rest.substring(xAt + 1));
                    } catch (final NumberFormatException e) {
                        count = 1;
                    }
                }
                entries[i] = key + first + ".." + relMs + "x" + (count + 1);
                return String.join(",", entries);
            }
        }
        if (timings.length() >= 600) {
            return timings;
        }
        final String entry = key + relMs;
        return timings.isEmpty() ? entry : timings + "," + entry;
    }

    /** Evidence log for features without an evidenced path
     * (cycle, moving time, blood pressure, app-notification
     * reply): numbers and length only, with the relative time
     * added by event(). Never payload content, personal data
     * or health values. Kind is a fixed internal label. */
    public static synchronized void onEvidenceNumbers(
            final String kind, final int length, final int... numbers) {
        event(evidenceEntry(kind, length, numbers));
    }

    static String evidenceEntry(final String kind, final int length,
                                final int... numbers) {
        final StringBuilder sb = new StringBuilder("evidence ");
        sb.append(kind == null ? "unknown" : kind.replaceAll("[^a-zA-Z0-9_-]", "_"));
        for (final int n : numbers) {
            sb.append(' ').append(n);
        }
        sb.append(" len=").append(Math.max(0, length));
        return sb.toString();
    }

    public static synchronized void event(final String what) {
        final Session target = targetLocked();
        target.events = appendEvent(target.events,
                System.currentTimeMillis() - target.startMs, what);
        persistLocked();
    }

    /** Newest command-timeline entries kept per session. */
    static final int TIMELINE_MAX_ENTRIES = 200;

    /**
     * Detailed debug timeline: every protobuf command received
     * (rx, including unknown, unhandled, pre-auth-dropped and
     * unparsable, the last as -1:-1) and every command handed to
     * the transport (tx; a command held before authentication is
     * recorded when it is flushed, and a later send-window drop
     * stays visible in the counters and events). Only direction,
     * type:subtype, relative time and payload length are stored:
     * never payload content, notification text, health values or
     * addresses. This replaces the old tracked-only "send X:Y"
     * event, so a send is recorded once, here, with its length.
     * Data-channel chunks and ack/session packets carry no
     * type:subtype and stay in their existing counters/events.
     */
    public static synchronized void onCommandTimeline(final boolean sent,
                                                      final int type,
                                                      final int subtype,
                                                      final int payloadLength) {
        onCommandTimeline(sent, type, subtype, payloadLength,
                System.currentTimeMillis());
    }

    static synchronized void onCommandTimeline(final boolean sent,
                                               final int type,
                                               final int subtype,
                                               final int payloadLength,
                                               final long nowMs) {
        final Session target = targetLocked();
        final String entry = timelineEntry(nowMs - target.startMs,
                sent, type, subtype, payloadLength);
        final int before = timelineEntryCount(target.timeline);
        target.timeline = appendTimeline(target.timeline, entry);
        target.timelineDropped += Math.max(0,
                before + 1 - timelineEntryCount(target.timeline));
        persistLocked();
    }

    /** Activity-file evidence (standing daily summary etc.):
     * file type/subtype/detail numbers, relative time and length
     * only; never file content or health values. */
    public static synchronized void onActivityFileTimeline(
            final int type, final int subtype, final int detail,
            final int payloadLength) {
        final Session target = targetLocked();
        final String entry = "+" + (System.currentTimeMillis() - target.startMs)
                + "ms rx file " + type + ":" + subtype + ":" + detail
                + " len=" + Math.max(0, payloadLength);
        final int before = timelineEntryCount(target.timeline);
        target.timeline = appendTimeline(target.timeline, entry);
        target.timelineDropped += Math.max(0,
                before + 1 - timelineEntryCount(target.timeline));
        persistLocked();
    }

    /**
     * Unknown-field skeleton for evidence-missing responses:
     * field numbers, wire types and lengths only. Values, text,
     * personal data and health values are never recorded.
     * Input entries are "field:wire:length" triples built by the
     * caller from the parsed unknown-field set; malformed or
     * out-of-range triples are dropped, output is bounded.
     */
    public static String unknownFieldSkeleton(final java.util.List<String> triples) {
        if (triples == null || triples.isEmpty()) return "unknown=none";
        final StringBuilder sb = new StringBuilder("unknown=");
        int kept = 0;
        for (final String triple : triples) {
            if (kept >= 20) break;
            if (triple == null) continue;
            final String[] parts = triple.split(":");
            if (parts.length != 3) continue;
            try {
                final int field = Integer.parseInt(parts[0]);
                final int wire = Integer.parseInt(parts[1]);
                final int length = Integer.parseInt(parts[2]);
                if (field <= 0 || field > 10000 || wire < 0 || wire > 5
                        || length < 0 || length > 100000) continue;
                if (kept > 0) sb.append('/');
                sb.append(field).append(':').append(wire).append(':').append(length);
                kept++;
            } catch (final NumberFormatException ignored) {
                // Drop malformed triple; never echo raw input.
            }
        }
        return kept == 0 ? "unknown=none" : sb.toString();
    }

    static String timelineEntry(final long relMs, final boolean sent,
                                final int type, final int subtype,
                                final int payloadLength) {
        return "+" + relMs + "ms " + (sent ? "tx " : "rx ")
                + type + ":" + subtype
                + " len=" + Math.max(0, payloadLength);
    }

    static int timelineEntryCount(final String timeline) {
        if (timeline == null || timeline.isEmpty()) {
            return 0;
        }
        return timeline.split("; ").length;
    }

    /** Append one entry, keeping only the newest
     * TIMELINE_MAX_ENTRIES; the caller counts what fell out. */
    static String appendTimeline(final String timeline, final String entry) {
        final List<String> entries = new ArrayList<>();
        if (timeline != null && !timeline.isEmpty()) {
            for (final String e : timeline.split("; ")) {
                if (!e.isEmpty()) entries.add(e);
            }
        }
        entries.add(entry);
        final int from = Math.max(0, entries.size() - TIMELINE_MAX_ENTRIES);
        return String.join("; ", entries.subList(from, entries.size()));
    }

    /**
     * Merge two timelines (pre-auth absorb): src entries are
     * rebased onto dst's start time and the merged list is
     * ordered by relative time (stable for equal times, dst
     * first), then bounded to the newest entries. Malformed
     * entries keep their text and sort as time 0.
     */
    static String mergeTimeline(final String dst, final long dstStartMs,
                                final String src, final long srcStartMs) {
        final List<String> entries = new ArrayList<>();
        if (dst != null && !dst.isEmpty()) {
            for (final String e : dst.split("; ")) {
                if (!e.isEmpty()) entries.add(e);
            }
        }
        if (src != null && !src.isEmpty()) {
            final long shift = srcStartMs - dstStartMs;
            for (final String e : src.split("; ")) {
                if (!e.isEmpty()) entries.add(rebaseTimelineEntry(e, shift));
            }
        }
        entries.sort(java.util.Comparator.comparingLong(
                XiaomiConnectionDiagnostics::timelineRelMs));
        final int from = Math.max(0, entries.size() - TIMELINE_MAX_ENTRIES);
        return String.join("; ", entries.subList(from, entries.size()));
    }

    private static long timelineRelMs(final String entry) {
        final int msAt = entry.indexOf("ms ");
        if (!entry.startsWith("+") || msAt <= 1) {
            return 0L;
        }
        try {
            return Long.parseLong(entry.substring(1, msAt));
        } catch (final NumberFormatException e) {
            return 0L;
        }
    }

    private static String rebaseTimelineEntry(final String entry,
                                              final long shiftMs) {
        final int msAt = entry.indexOf("ms ");
        if (shiftMs == 0 || !entry.startsWith("+") || msAt <= 1) {
            return entry;
        }
        try {
            final long rel = Long.parseLong(entry.substring(1, msAt));
            return "+" + (rel + shiftMs) + entry.substring(msAt);
        } catch (final NumberFormatException e) {
            return entry;
        }
    }

    /** Three-stage accounting, definitions fixed so the counts
     * reconcile: received = every command handed to the dispatcher
     * (authentication commands included); valid = passed parse,
     * subtype, pre-auth, payload and status gates and reached a
     * known service; processed = handled without failure.
     * Packet-level counters (duplicates, decrypt failures, unknown
     * channels) never reach the dispatcher and are separate. */
    public static synchronized void onReceived() {
        targetLocked().received++;
    }

    public static synchronized void onValid() {
        targetLocked().valid++;
    }

    public static synchronized void onProcessed(final XiaomiRobustnessPolicy.HandleResult result,
                                                final int type, final int subtype) {
        final Session current = targetLocked();
        switch (result) {
            case HANDLED:
                current.processed++;
                break;
            case UNKNOWN_TYPE:
            case UNKNOWN_SUBTYPE:
                current.unknown++;
                recordUnhandledLocked(type, subtype);
                break;
            case DROPPED_PRE_AUTH:
                current.preAuthDropped++;
                break;
            case DROPPED_BAD_PAYLOAD:
                current.badPayloadDropped++;
                current.badPayloadItems = appendCountedKey(current.badPayloadItems, type, subtype);
                break;
            case DROPPED_EMPTY_RESPONSE:
                current.badPayloadDropped++;
                current.emptyResponseDropped++;
                current.badPayloadItems = appendCountedKey(current.badPayloadItems, type, subtype);
                current.emptyItems = appendCountedKey(current.emptyItems, type, subtype);
                break;
            case DROPPED_MISSING_REQUIRED:
                current.badPayloadDropped++;
                current.missingRequiredDropped++;
                current.badPayloadItems = appendCountedKey(current.badPayloadItems, type, subtype);
                current.missingItems = appendCountedKey(current.missingItems, type, subtype);
                break;
            case DROPPED_NO_SUBTYPE:
                current.badPayloadDropped++;
                current.noSubtypeDropped++;
                current.badPayloadItems = appendCountedKey(current.badPayloadItems, type, -1);
                break;
            case DROPPED_BAD_STATUS:
                current.badStatusDropped++;
                break;
            case DROPPED_DUPLICATE:
                current.duplicates++;
                break;
            case FAILED:
                current.failed++;
                break;
            default:
                break;
        }
        // A tracked command that arrived but was dropped (empty,
        // missing-required, bad payload/status, unknown, handler
        // failure) still answered the outstanding request, so it
        // clears the mark: a later handled receive is then
        // spontaneous unless a re-request armed the mark again.
        // HANDLED is excluded because onResponse classifies and
        // clears it right after this call; pre-auth drops and
        // duplicates never answer a request sent after auth.
        if (result != XiaomiRobustnessPolicy.HandleResult.HANDLED
                && result != XiaomiRobustnessPolicy.HandleResult.DROPPED_PRE_AUTH
                && result != XiaomiRobustnessPolicy.HandleResult.DROPPED_DUPLICATE
                && result != XiaomiRobustnessPolicy.HandleResult.DROPPED_NO_SUBTYPE
                && isTracked(type, subtype)) {
            current.outstandingRequests = outstandingConsume(
                    current.outstandingRequests, type + ":" + subtype);
        }
        persistLocked();
    }

    private static void recordUnhandledLocked(final int type, final int subtype) {
        final Session target = targetLocked();
        final String key = type + ":" + subtype;
        for (final String entry : target.unhandled.split(",")) {
            if (entry.equals(key)) {
                return;
            }
        }
        if (target.unhandled.length() < 300) {
            target.unhandled = target.unhandled.isEmpty() ? key
                    : target.unhandled + "," + key;
        } else if (!target.unhandled.endsWith(",+overflow")) {
            // Bounded, but never silent about the loss.
            target.unhandled = target.unhandled + ",+overflow";
        }
    }

    /** "2:1x2,8:8x1" counted type:subtype list, bounded. */
    static String appendCountedKey(final String items, final int type, final int subtype) {
        final String key = type + ":" + subtype;
        final String[] entries = items.isEmpty() ? new String[0] : items.split(",");
        for (int i = 0; i < entries.length; i++) {
            if (entries[i].startsWith(key + "x")) {
                int count = 1;
                try {
                    count = Integer.parseInt(entries[i].substring(key.length() + 1));
                } catch (final NumberFormatException e) {
                    count = 1;
                }
                entries[i] = key + "x" + (count + 1);
                return String.join(",", entries);
            }
        }
        if (items.length() >= 300) {
            // Bounded, but never silent: count arrivals that did
            // not fit in a trailing "+overflowxN" entry instead of
            // dropping them without a trace.
            final String marker = "+overflowx";
            final int at = items.lastIndexOf("," + marker);
            if (at >= 0) {
                int count = 1;
                try {
                    count = Integer.parseInt(items.substring(at + 1 + marker.length()));
                } catch (final NumberFormatException e) {
                    count = 1;
                }
                return items.substring(0, at + 1) + marker + (count + 1);
            }
            return items + "," + marker + "1";
        }
        return items.isEmpty() ? key + "x1" : items + "," + key + "x1";
    }

    /** Merge two counted item lists ("2:78x2,8:8x1"), summing
     * counts per key; malformed entries are kept as-is once. */
    static String mergeCounted(final String dst, final String src) {
        if (src == null || src.isEmpty()) {
            return dst == null ? "" : dst;
        }
        if (dst == null || dst.isEmpty()) {
            return src;
        }
        final java.util.Map<String, Integer> counts = new java.util.LinkedHashMap<>();
        final List<String> malformed = new ArrayList<>();
        for (final String list : new String[]{dst, src}) {
            for (final String entry : list.split(",")) {
                final int at = entry.lastIndexOf('x');
                int count = -1;
                if (at > 0) {
                    try {
                        count = Integer.parseInt(entry.substring(at + 1));
                    } catch (final NumberFormatException e) {
                        count = -1;
                    }
                }
                if (count < 0) {
                    if (!malformed.contains(entry)) malformed.add(entry);
                } else {
                    counts.merge(entry.substring(0, at), count, Integer::sum);
                }
            }
        }
        final StringBuilder sb = new StringBuilder();
        counts.forEach((key, count) -> {
            if (sb.length() > 0) sb.append(',');
            sb.append(key).append('x').append(count);
        });
        for (final String entry : malformed) {
            if (sb.length() > 0) sb.append(',');
            sb.append(entry);
        }
        return sb.toString();
    }

    /** Count recorded for one key in a counted item list, else 0. */
    static int countedCount(final String items, final String key) {
        if (items == null || items.isEmpty()) {
            return 0;
        }
        for (final String entry : items.split(",")) {
            if (entry.startsWith(key + "x")) {
                try {
                    return Integer.parseInt(entry.substring(key.length() + 1));
                } catch (final NumberFormatException e) {
                    return 0;
                }
            }
        }
        return 0;
    }

    /** Watched unhandled subtypes (see XiaomiRobustnessPolicy):
     * recorded with counts in their own list so the bounded generic
     * unhandled list can never crowd them out. Record only. */
    public static synchronized void onWatchedUnknown(final int type, final int subtype) {
        if (!XiaomiRobustnessPolicy.isWatchedUnknown(type, subtype)) {
            return;
        }
        final Session target = targetLocked();
        target.watchedUnknown = appendCountedKey(target.watchedUnknown, type, subtype);
        persistLocked();
    }

    /** Bounded evidence entries kept per session. */
    static final int UNSENT3_MAX_ENTRIES = 20;

    /**
     * Record-only evidence for the three not-sent items and their
     * neighbours (system subtypes 14/15/23/24/25/27/28/34/42).
     * Numeric skeleton only: subtype, mode/start/end, enabled
     * flags and unknown-field numbers with counts; never a name,
     * title or text, and nothing is sent in return. Each entry
     * carries a sequence number and wall-clock time so a
     * watch-side operation (see the marker below) can be matched
     * to what arrived, in order, including repeats.
     */
    public static synchronized void onUnsent3Evidence(final int subtype, final String detail) {
        onUnsent3Evidence(subtype, detail, System.currentTimeMillis());
    }

    static synchronized void onUnsent3Evidence(final int subtype, final String detail,
                                               final long nowMs) {
        final Session target = targetLocked();
        final String clean = sanitize(detail).replace(";", ",").replace("|", "/");
        final String label = subtype < 0 ? "phone" : "2:" + subtype;
        target.unsent3Evidence = appendUnsent3(target.unsent3Evidence,
                nowMs, label + " " + clean);
        event("unsent3 rx " + label + " " + clean);
        persistLocked();
    }

    /** Operation marker tapped on the diagnostics screen just
     * before changing a setting on the watch, so the evidence
     * entries after it can be attributed to that operation.
     * Record only; the detail is a fixed numeric snapshot. */
    public static synchronized void onUnsent3Marker(final String detail) {
        final Session target = targetLocked();
        final String clean = sanitize(detail).replace(";", ",").replace("|", "/");
        target.unsent3Evidence = appendUnsent3(target.unsent3Evidence,
                System.currentTimeMillis(), "marker " + clean);
        // Same marker on the command timeline, so any watch-side
        // operation (standing, workout edit, alarm edit, unsent-3)
        // can be matched to the rx/tx numbers that follow it.
        final int before = timelineEntryCount(target.timeline);
        target.timeline = appendTimeline(target.timeline,
                "+" + (System.currentTimeMillis() - target.startMs)
                        + "ms marker len=0");
        target.timelineDropped += Math.max(0,
                before + 1 - timelineEntryCount(target.timeline));
        event("unsent3 marker " + clean);
        persistLocked();
    }

    /** Latest display-items / widget-screens summary (record
     * only). Each segment (starting "displayItems" or
     * "widgetScreens") overwrites only itself, so both stay
     * side by side; kept apart from the evidence list so
     * routine layout refreshes cannot evict unsent-3 entries. */
    public static synchronized void onLayoutSummary(final String segment) {
        final Session target = targetLocked();
        target.layoutSummary = mergeLayoutSummary(target.layoutSummary,
                sanitize(segment).replace(";", ",").replace("|", "/"));
        persistLocked();
    }

    /** Hard bound for one layout-summary segment, so a watch
     * reporting very long app codes cannot grow the persisted
     * record without limit. */
    public static final int LAYOUT_SEGMENT_MAX_CHARS = 2048;

    static String mergeLayoutSummary(final String existing, final String rawSegment) {
        if (rawSegment == null || rawSegment.isEmpty()) {
            return existing == null ? "" : existing;
        }
        final String segment = rawSegment.length() <= LAYOUT_SEGMENT_MAX_CHARS
                ? rawSegment
                : rawSegment.substring(0, LAYOUT_SEGMENT_MAX_CHARS) + "~trunc";
        final String key = segment.split(" ", 2)[0];
        final StringBuilder sb = new StringBuilder();
        boolean replaced = false;
        if (existing != null && !existing.isEmpty()) {
            for (final String part : existing.split(" ;; ")) {
                if (sb.length() > 0) sb.append(" ;; ");
                if (part.startsWith(key + " ")) {
                    sb.append(segment);
                    replaced = true;
                } else {
                    sb.append(part);
                }
            }
        }
        if (!replaced) {
            if (sb.length() > 0) sb.append(" ;; ");
            sb.append(segment);
        }
        return sb.toString();
    }

    static String appendUnsent3(final String existing, final long nowMs,
                                final String what) {
        final String[] old = existing == null || existing.isEmpty()
                ? new String[0] : existing.split(";");
        int seq = 1;
        if (old.length > 0) {
            final int at = old[old.length - 1].indexOf('+');
            if (at > 0) {
                try {
                    seq = Integer.parseInt(old[old.length - 1].substring(0, at)) + 1;
                } catch (final NumberFormatException e) {
                    seq = old.length + 1;
                }
            }
        }
        final StringBuilder sb = new StringBuilder();
        final int from = Math.max(0, old.length - (UNSENT3_MAX_ENTRIES - 1));
        for (int i = from; i < old.length; i++) {
            if (sb.length() > 0) sb.append(';');
            sb.append(old[i]);
        }
        if (sb.length() > 0) sb.append(';');
        sb.append(seq).append('+').append(nowMs).append(' ').append(what);
        return sb.toString();
    }

    /**
     * Merge two evidence lists (pre-auth absorb). Both sides
     * number their entries from 1, so the src entries are
     * renumbered to continue after dst's last sequence number:
     * sequence numbers stay unique and increasing across the
     * merged list, and the next append continues from there.
     * Order and timestamps are unchanged.
     */
    static String mergeUnsent3(final String dst, final String src) {
        final String[] a = dst == null || dst.isEmpty()
                ? new String[0] : dst.split(";");
        final String[] b = src == null || src.isEmpty()
                ? new String[0] : src.split(";");
        final int offset = a.length == 0 ? 0 : unsent3Seq(a[a.length - 1]);
        final StringBuilder sb = new StringBuilder();
        int skip = Math.max(0, a.length + b.length - UNSENT3_MAX_ENTRIES);
        for (final String e : a) {
            if (skip > 0) { skip--; continue; }
            if (sb.length() > 0) sb.append(';');
            sb.append(e);
        }
        for (final String e : b) {
            if (skip > 0) { skip--; continue; }
            if (sb.length() > 0) sb.append(';');
            sb.append(offset == 0 ? e : renumberUnsent3(e, offset));
        }
        return sb.toString();
    }

    /** Sequence number of one evidence entry, 0 when unparsable. */
    private static int unsent3Seq(final String entry) {
        final int at = entry.indexOf('+');
        if (at <= 0) return 0;
        try {
            return Integer.parseInt(entry.substring(0, at));
        } catch (final NumberFormatException e) {
            return 0;
        }
    }

    private static String renumberUnsent3(final String entry, final int offset) {
        final int at = entry.indexOf('+');
        final int seq = unsent3Seq(entry);
        if (at <= 0 || seq <= 0) return entry;
        return (seq + offset) + entry.substring(at);
    }

    public static synchronized void onParseFailure() {
        targetLocked().parseFailures++;
        persistLocked();
    }

    public static synchronized void onDecryptFailure() {
        targetLocked().decryptFailures++;
        persistLocked();
    }

    public static synchronized void onUnknownChannel() {
        targetLocked().unknownChannels++;
        persistLocked();
    }

    public static synchronized void onSeqGap() {
        targetLocked().seqGaps++;
        persistLocked();
    }

    public static synchronized void onForgottenUnacked(final int count) {
        if (count > 0) {
            targetLocked().forgottenUnacked += count;
            persistLocked();
        }
    }

    public static synchronized void onHeldPreAuthSend() {
        targetLocked().heldPreAuthSends++;
        persistLocked();
    }

    /** Held sends that expired before authentication completed. */
    public static synchronized void onHeldExpired(final int count) {
        if (count > 0) {
            targetLocked().heldExpired += count;
            event("held sends expired count=" + count);
        }
    }

    /**
     * A packet dropped because the send window stayed full
     * (fail-closed), recorded per capability item so the report
     * can tell a window drop from a watch that did not answer.
     * The item stays in the staggered re-request set (battery has
     * its own retry; canned messages need a payload and are not
     * re-requested automatically).
     */
    public static synchronized void onWindowDropped(final int type, final int subtype) {
        final Session target = targetLocked();
        target.windowDropped++;
        target.txWindowWarnings++;
        final String key = type + ":" + subtype;
        // The request never reached the watch, so it must not
        // make a later spontaneous receive read as after-request;
        // the re-request that re-sends it arms the mark again.
        target.outstandingRequests =
                outstandingConsume(target.outstandingRequests, key);
        final String[] entries = target.windowDroppedItems.isEmpty()
                ? new String[0] : target.windowDroppedItems.split(",");
        boolean found = false;
        for (int i = 0; i < entries.length; i++) {
            if (entries[i].startsWith(key + "x")) {
                int count = 1;
                try {
                    count = Integer.parseInt(entries[i].substring(key.length() + 1));
                } catch (final NumberFormatException e) {
                    count = 1;
                }
                entries[i] = key + "x" + (count + 1);
                found = true;
            }
        }
        target.windowDroppedItems = found ? String.join(",", entries)
                : (target.windowDroppedItems.isEmpty() ? key + "x1"
                        : target.windowDroppedItems + "," + key + "x1");
        event("window full, packet dropped fail-closed " + key);
    }

    /** Data-channel packets are outside window pacing and remain
     * unlimited: a known limit, kept visible by counting them so
     * the report shows the unpaced volume instead of hiding it.
     * Pacing them needs evidence that it does not conflict with
     * the upload path's own acknowledgement scheme. */
    public static synchronized void onDataPacketSent() {
        targetLocked().dataPacketsSent++;
    }

    /** Standing-data presence per checked daily summary (presence
     * only, never the value). */
    public static synchronized void onStandingChecked(final boolean present) {
        final Session target = targetLocked();
        target.standingChecked++;
        if (present) {
            target.standingSeen = 1;
        }
        persistLocked();
    }

    // Blood-pressure sample counter (count only). It also
    // leaves its event, so the events line keeps the timing;
    // the report judges presence from the counter, not from
    // searching the bounded event list.
    /** Blood-pressure sample presence and length only, never
     * the value (layout not evidenced). */
    public static synchronized void onBloodPressureSampleReceived(
            final int length) {
        targetLocked().bloodPressureSampleReceived++;
        event("blood pressure sample received length=" + length
                + " layout not evidenced, value not recorded");
    }

    /** Notification arrival/send: count and time only, never content. */
    /** Ack timing: first ack time in events, counts thereafter, so
     * recording does not persist on every packet. */
    public static synchronized void onAck(final boolean sent) {
        final Session current = targetLocked();
        if (sent) {
            if (current.ackSent == 0) {
                event("first ack sent");
            }
            current.ackSent++;
        } else {
            if (current.ackReceived == 0) {
                event("first ack received");
            }
            current.ackReceived++;
        }
    }

    public static synchronized void onNotificationSent() {
        targetLocked().notificationsSent++;
        persistLocked();
    }

    /** First-burst timing for capability responses, relative to
     * authentication success. Whether a response is first-burst is
     * decided by the caller with the 2 s window. */
    public static synchronized void onCapabilityTiming(final int type, final int subtype,
                                                       final boolean firstBurst) {
        final Session current = targetLocked();
        final long from = current.authMs > 0 ? current.authMs : current.startMs;
        final long rel = System.currentTimeMillis() - from;
        if (current.firstResponseMs < 0) {
            current.firstResponseMs = rel;
        }
        if (firstBurst) {
            current.firstBurstResponses++;
        }
        current.timings = appendTiming(current.timings, type, subtype, rel);
        persistLocked();
    }

    /**
     * Deletes stored records only. A connection in progress keeps recording
     * as the sole remaining session, so clearing during a connection does
     * not stop recording or make answered capabilities look unanswered.
     */
    public static synchronized void clear() {
        standingObservationForMs = Long.MIN_VALUE;
        clearRealtimeObservation();
        worldClockCodesObservation = "";
        standingObservation = "";
        // Keys written by diagnostics that no longer exist are
        // removed here too, so clearing the records also deletes
        // values entered on the old debug screen instead of
        // leaving them stored with no way to see or delete them.
        final SharedPreferences.Editor editor = prefs().edit();
        for (final String key : MANUAL_KEYS) {
            editor.remove(key);
        }
        for (final String key : LEGACY_KEYS) {
            editor.remove(key);
        }
        editor.apply();
        cachedSessions = new ArrayList<>();
        final Session inProgress = current != null ? current : pending;
        if (inProgress != null) {
            cachedSessions.add(inProgress);
            writeLocked(cachedSessions);
        } else {
            prefs().edit().remove(PREF_SESSIONS).apply();
        }
    }

    private static String batterySummary(final Session s) {
        if (s.batteryMs < 0) {
            return "battery: not received (" + s.batteryAttempts + " request(s))";
        }
        final String via = s.batteryAttempts <= 1 ? "initial request"
                : "request #" + s.batteryAttempts + " (retry)";
        return String.format(Locale.ROOT, "battery: %.1f s via %s%s",
                s.batteryMs / 1000.0, via,
                s.batteryMs <= BATTERY_TARGET_MS ? "" : " (over 30 s)");
    }

    static boolean isSuperseded(final List<Session> all, final int index) {
        final Session s = all.get(index);
        if (s.batteryMs >= 0 || index + 1 >= all.size()) {
            return false;
        }
        final Session next = all.get(index + 1);
        // Only a new connection of the same device supersedes this
        // record. A different device connecting within the window (or a
        // record whose device is unknown) must not hide a genuine
        // failure of this device from the verdict.
        return !s.deviceTag.isEmpty()
                && s.deviceTag.equals(next.deviceTag)
                && next.startMs >= s.startMs
                && next.startMs - s.startMs <= SUPERSEDED_WINDOW_MS;
    }

    static boolean isLegacyNonBaseline(final Session s) {
        return s.legacyCondition != null && !s.legacyCondition.isEmpty()
                && !"BASELINE".equals(s.legacyCondition);
    }

    /** Report line naming a legacy A/B condition, or "" for a
     * current record. */
    static String legacyConditionLine(final Session s) {
        if (s.legacyCondition == null || s.legacyCondition.isEmpty()) {
            return "";
        }
        return "  legacy A/B condition=" + s.legacyCondition
                + " (recorded under the removed A/B experiment;"
                + " read-only"
                + (isLegacyNonBaseline(s)
                        ? ", excluded from the battery verdict" : "")
                + ")\n";
    }

    /** Sessions that count toward the battery verdict: superseded
     * incomplete records are excluded, and when the latest record has a
     * device tag only that device's records count. */
    static List<Session> verdictSessions(final List<Session> all) {
        final List<Session> eligible = new ArrayList<>();
        for (int i = 0; i < all.size(); i++) {
            // A record that ended before authentication never had a
            // chance to answer the battery request; it is shown in
            // the report but excluded from the battery verdict.
            if (all.get(i).authCompleted == 0) {
                continue;
            }
            // A legacy record taken under a non-BASELINE A/B
            // condition ran with altered pacing/retry behaviour;
            // it is shown in the report but excluded from the
            // battery verdict.
            if (isLegacyNonBaseline(all.get(i))) {
                continue;
            }
            if (!isSuperseded(all, i)) {
                eligible.add(all.get(i));
            }
        }
        if (!eligible.isEmpty()) {
            final String tag = eligible.get(eligible.size() - 1).deviceTag;
            if (tag != null && !tag.isEmpty()) {
                eligible.removeIf(s -> !tag.equals(s.deviceTag));
            }
        }
        return eligible;
    }

    /** Masked plain-text report for one-tap sharing. Contains no
     * identifiers. The report body is intentionally fixed English (a
     * masked diagnostic report meant to be pasted as-is); the share
     * subject and chooser text around it are string resources. */
    public static synchronized String report() {
        final List<Session> all = sessions();
        final StringBuilder sb = new StringBuilder();
        sb.append("Xiaomi connection diagnostics (masked)\n");
        sb.append("Records are separated by a one-way device tag; no address is stored.\n");
        if (all.isEmpty()) {
            sb.append("No connection recorded yet. Connect the watch, then reopen this screen.\n");
            return sb.toString();
        }
        final List<Session> verdict = verdictSessions(all);
        final int from = Math.max(0, verdict.size() - 3);
        int pass = 0;
        for (int i = from; i < verdict.size(); i++) {
            if (verdict.get(i).batteryMs >= 0 && verdict.get(i).batteryMs <= BATTERY_TARGET_MS) {
                pass++;
            }
        }
        sb.append(String.format(Locale.ROOT,
                "Last %d connection(s): battery within 30 s in %d of them%s\n",
                verdict.size() - from, pass,
                verdict.size() - from >= 3 ? (pass == 3 ? " - 3/3 PASS" : " - not 3/3") : " (3 needed)"));
        final SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT);
        for (int i = all.size() - 1; i >= 0; i--) {
            final Session s = all.get(i);
            sb.append("\n#").append(i + 1).append(' ').append(fmt.format(new Date(s.startMs))).append('\n');
            if (s.authCompleted == 0) {
                sb.append("  authentication did not complete (pre-auth record;"
                        + " excluded from the battery verdict)\n");
            } else if (s.authMs > s.startMs) {
                sb.append("  authenticated ").append(s.authMs - s.startMs)
                        .append(" ms after recording started\n");
            }
            sb.append("  ").append(batterySummary(s));
            if (isSuperseded(all, i)) {
                sb.append(" (superseded by a new connection within 60 s; excluded from the verdict)");
            }
            sb.append('\n');
            if (!s.deviceTag.isEmpty() || s.reauths > 0) {
                sb.append("  device tag=").append(s.deviceTag.isEmpty() ? "unknown" : s.deviceTag)
                        .append(", re-authentications merged=").append(s.reauths).append('\n');
            }
            sb.append("  txWin=").append(s.txWin < 0 ? "unknown" : s.txWin)
                    .append(", tx window warnings=").append(s.txWindowWarnings)
                    .append(", staggered re-requests=").append(s.rerequests).append('\n');
            sb.append(legacyConditionLine(s));
            if (!s.auth.isEmpty()) sb.append("  auth: ").append(s.auth).append('\n');
            if (!s.firmware.isEmpty() || !s.model.isEmpty()) {
                sb.append("  firmware=").append(s.firmware.isEmpty() ? "unknown" : s.firmware)
                        .append(", model=").append(s.model.isEmpty() ? "unknown" : s.model).append('\n');
            }
            if (!s.notes.isEmpty()) sb.append("  notes: ").append(s.notes).append('\n');
        }
        final Session latest = all.get(all.size() - 1);
        // Workout type codes are no longer enumerated here; the
        // count summary in Remaining evidence and the
        // workoutTypes count note are the kept record.
        sb.append("\nCounters (latest connection)\n");
        sb.append("  received=").append(latest.received)
                .append(", valid=").append(latest.valid)
                .append(", processed=").append(latest.processed)
                .append(", unknown=").append(latest.unknown)
                .append(", parseFailures=").append(latest.parseFailures)
                .append(", decryptFailures=").append(latest.decryptFailures)
                .append(", unknownChannels=").append(latest.unknownChannels)
                .append(", duplicates=").append(latest.duplicates)
                .append(", seqGaps=").append(latest.seqGaps)
                .append(", forgottenUnacked=").append(latest.forgottenUnacked)
                .append(", preAuthDropped=").append(latest.preAuthDropped)
                .append(", badPayloadDropped=").append(latest.badPayloadDropped)
                .append(", badStatusDropped=").append(latest.badStatusDropped)
                .append(", heldPreAuthSends=").append(latest.heldPreAuthSends)
.append(", notificationsSent=").append(latest.notificationsSent)
                .append(", ackSent=").append(latest.ackSent)
                .append(", ackReceived=").append(latest.ackReceived)
                .append(", failed=").append(latest.failed)
                .append(", heldExpired=").append(latest.heldExpired)
                .append(", windowDropped=").append(latest.windowDropped)
                .append(", requestEvents=").append(latest.requestEvents)
                .append(", dataPacketsSent=").append(latest.dataPacketsSent)
                .append('\n');
        if (!latest.windowDroppedItems.isEmpty()) {
            sb.append("  window-dropped items (type:subtype x count): ")
                    .append(latest.windowDroppedItems).append('\n');
        }
        if (!latest.unhandled.isEmpty()) {
            sb.append("  unhandled commands: ").append(latest.unhandled).append('\n');
        }
        sb.append("  bad payload breakdown: emptyResponse=").append(latest.emptyResponseDropped)
                .append(", missingRequired=").append(latest.missingRequiredDropped)
                .append(", noSubtype=").append(latest.noSubtypeDropped).append('\n');
        if (!latest.badPayloadItems.isEmpty()) {
            sb.append("  bad payload items (type:subtype x count): ")
                    .append(latest.badPayloadItems).append('\n');
        }
        if (!latest.watchedUnknown.isEmpty()) {
            sb.append("  watched unhandled subtypes received (record only): ")
                    .append(latest.watchedUnknown).append('\n');
        }
        sb.append("  standing data: daily summaries checked=").append(latest.standingChecked)
                .append(", present=").append(latest.standingSeen > 0 ? "yes" : "not yet")
                .append(" (value not recorded; standing hours are shown on this")
                .append(" screen only when present, not in the shared report)").append('\n');
        if (!latest.timings.isEmpty()) {
            sb.append("  capability response times (type:subtype+ms): ")
                    .append(latest.timings).append('\n');
        }
        if (!latest.events.isEmpty()) {
            sb.append("  events: ").append(latest.events).append('\n');
        }
        sb.append("\nCommand timeline (latest connection, newest ")
                .append(TIMELINE_MAX_ENTRIES)
                .append("; rx = received incl. unknown/unhandled,")
                .append(" tx = handed to transport; type:subtype and")
                .append(" payload length only)\n");
        if (latest.timelineDropped > 0) {
            sb.append("  (").append(latest.timelineDropped)
                    .append(" older entries omitted)\n");
        }
        if (latest.timeline.isEmpty()) {
            sb.append("  none recorded\n");
        } else {
            for (final String entry : latest.timeline.split("; ")) {
                sb.append("  ").append(entry).append('\n');
            }
        }
        sb.append("\nFindings (latest connection)\n");
        final XiaomiRobustnessPolicy.Evidence evidence = new XiaomiRobustnessPolicy.Evidence();
        evidence.capabilityRequests = latest.requests.size();
        evidence.capabilityResponses = latest.responses.size();
        evidence.parseFailures = latest.parseFailures;
        evidence.decryptFailures = latest.decryptFailures;
        evidence.unknownCommands = latest.unknown;
        evidence.unknownChannels = latest.unknownChannels;
        evidence.duplicates = latest.duplicates;
        evidence.seqGaps = latest.seqGaps;
        evidence.preAuthDropped = latest.preAuthDropped;
        evidence.received = latest.received;
        evidence.reauths = latest.reauths;
        evidence.standingFilesChecked = latest.standingChecked;
        evidence.standingDataChecked = latest.standingChecked > 0
                || latest.notes.contains("standingData");
        evidence.standingDataSeen = latest.standingSeen > 0
                || latest.notes.contains("standingData present=true");
        // Spontaneous means received with no outstanding request;
        // a response that answered a request is not evidence the
        // watch sends the command on its own.
        evidence.notSentReceived = hasSpontaneousRx(latest,
                XiaomiSystemService.COMMAND_TYPE + ":" + XiaomiSystemService.CMD_MISC_SETTING_GET)
                || hasSpontaneousRx(latest,
                XiaomiSystemService.COMMAND_TYPE + ":" + XiaomiSystemService.CMD_RAISE_TO_WAKE_GET)
                || hasSpontaneousRx(latest,
                XiaomiSystemService.COMMAND_TYPE + ":" + XiaomiSystemService.CMD_SIMPLE_WIDGETS_GET);
        evidence.heartRateAdoptedRecorded = !realtimeObservation().isEmpty()
                || latest.notes.contains("heartRateAdopted");
        evidence.rerequests = latest.rerequests;
        for (final String finding : XiaomiRobustnessPolicy.findings(evidence)) {
            sb.append("  ").append(finding).append('\n');
        }
        sb.append("\nSettings UI and notification checks (latest connection)\n");
        sb.append("  feat keys appeared: ")
                .append(latest.featKeys.isEmpty() ? "(none recorded)" : latest.featKeys)
                .append('\n');
        // One-share summary of the remaining evidence items, so a
        // single diagnostic share settles what can be settled.
        // Counts, presence and event names only: no notification
        // text, numbers or health values.
        sb.append("\nRemaining evidence (latest connection)\n");
        sb.append("  burst: ").append(batterySummary(latest))
                .append(", firstBurstResponses=").append(latest.firstBurstResponses)
                .append(", capabilityResponses=").append(latest.responses.size())
                .append(", emptyResponse=").append(latest.emptyResponseDropped)
                .append(", reauths=").append(latest.reauths)
                .append(latest.reauths > 0
                        ? " (re-authenticated)" : "")
                .append('\n');
        // Keys come from the service constants, never literals,
        // and presence is judged from dedicated counters, not
        // from searching the bounded event list (judicial audit
        // 2026-12-29, point 4). Device-state priority matches
        // the capability list below: a real response outranks
        // an empty-payload answer, and both are shown when
        // both happened.
        final String deviceStateKey = XiaomiSystemService.COMMAND_TYPE
                + ":" + XiaomiSystemService.CMD_DEVICE_STATE_GET;
        final int deviceStateEmpty = countedCount(latest.emptyItems, deviceStateKey);
        sb.append("  device state [").append(deviceStateKey).append("]: ")
                .append(latest.responses.contains(deviceStateKey)
                        ? "responded"
                                + (deviceStateEmpty > 0
                                        ? " (also empty payload x" + deviceStateEmpty
                                                + ", dropped)" : "")
                        : deviceStateEmpty > 0
                                ? "responded with empty payload x" + deviceStateEmpty
                                        + " (dropped; not a capability answer)"
                                : latest.requests.contains(deviceStateKey)
                                        ? "requested, no response yet"
                                        : "not requested")
                .append('\n');
        final String dndKey = XiaomiSystemService.COMMAND_TYPE
                + ":" + XiaomiSystemService.CMD_MISC_SETTING_GET;
        final String raiseKey = XiaomiSystemService.COMMAND_TYPE
                + ":" + XiaomiSystemService.CMD_RAISE_TO_WAKE_GET;
        final String widgetsKey = XiaomiSystemService.COMMAND_TYPE
                + ":" + XiaomiSystemService.CMD_SIMPLE_WIDGETS_GET;
        sb.append("  probe-only (explicit tap, read-only): DND sync [").append(dndKey)
                .append("] spontaneous=")
                .append(hasSpontaneousRx(latest, dndKey) ? "yes" : "no")
                .append(", raise to wake [").append(raiseKey)
                .append("] spontaneous=")
                .append(hasSpontaneousRx(latest, raiseKey) ? "yes" : "no")
                .append(", simple widgets [").append(widgetsKey)
                .append("] spontaneous=")
                .append(hasSpontaneousRx(latest, widgetsKey) ? "yes" : "no")
                .append('\n');
        sb.append("  unsent3 neighbours watched (counted on every path,")
                .append(" incl. pre-auth): raise set [2:25] x")
                .append(countedCount(latest.watchedUnknown, "2:25"))
                .append(", simple widgets set [2:27] x")
                .append(countedCount(latest.watchedUnknown, "2:27"))
                .append(", DND status [2:34] x")
                .append(countedCount(latest.watchedUnknown, "2:34"))
                .append('\n');
        sb.append("  unsent3 evidence (record only, numeric skeleton,")
                .append(" seq+epochMs): ")
                .append(latest.unsent3Evidence.isEmpty()
                        ? "none received" : latest.unsent3Evidence)
                .append('\n');
        sb.append("  layout summary (latest only): ")
                .append(latest.layoutSummary.isEmpty()
                        ? "not reported" : latest.layoutSummary)
                .append('\n');
        // Camera shutter, call answer/end and vibration preset/test
        // have no evidenced watch path yet: the toggle/GET answers
        // and the watched-unknown counts are the evidence, gathered
        // in one share. Meanings of the unknown subtypes stay
        // unconfirmed; nothing here is sent or acted on.
        final String cameraKey = XiaomiSystemService.COMMAND_TYPE
                + ":" + XiaomiSystemService.CMD_CAMERA_REMOTE_GET;
        final String vibrationKey = XiaomiSystemService.COMMAND_TYPE
                + ":" + XiaomiSystemService.CMD_VIBRATION_PATTERNS_GET;
        sb.append("  camera remote [").append(cameraKey).append("]: ")
                .append(latest.responses.contains(cameraKey) ? "responded"
                        : latest.requests.contains(cameraKey)
                                ? "requested, no response yet" : "not requested")
                .append("; vibration patterns [").append(vibrationKey).append("]: ")
                .append(latest.responses.contains(vibrationKey) ? "responded"
                        : latest.requests.contains(vibrationKey)
                                ? "requested, no response yet (open the vibration"
                                        + " patterns screen once to request it)"
                                : "not requested (open the vibration patterns"
                                        + " screen once to request it)")
                .append('\n');
        sb.append("  watched unknown (record only, meaning unconfirmed):")
                .append(" call-control candidates [")
                .append(XiaomiNotificationService.COMMAND_TYPE).append(':')
                .append(XiaomiNotificationService.CMD_UNKNOWN_3).append("]x")
                .append(countedCount(latest.watchedUnknown,
                        XiaomiNotificationService.COMMAND_TYPE + ":"
                                + XiaomiNotificationService.CMD_UNKNOWN_3))
                .append(" [")
                .append(XiaomiNotificationService.COMMAND_TYPE).append(':')
                .append(XiaomiNotificationService.CMD_UNKNOWN_4).append("]x")
                .append(countedCount(latest.watchedUnknown,
                        XiaomiNotificationService.COMMAND_TYPE + ":"
                                + XiaomiNotificationService.CMD_UNKNOWN_4))
                .append(", vibration preset/test [")
                .append(XiaomiSystemService.COMMAND_TYPE).append(':')
                .append(XiaomiSystemService.CMD_VIBRATION_SET_PRESET).append("]x")
                .append(countedCount(latest.watchedUnknown,
                        XiaomiSystemService.COMMAND_TYPE + ":"
                                + XiaomiSystemService.CMD_VIBRATION_SET_PRESET))
                .append(" [")
                .append(XiaomiSystemService.COMMAND_TYPE).append(':')
                .append(XiaomiSystemService.CMD_VIBRATION_TEST).append("]x")
                .append(countedCount(latest.watchedUnknown,
                        XiaomiSystemService.COMMAND_TYPE + ":"
                                + XiaomiSystemService.CMD_VIBRATION_TEST))
                .append('\n');
        sb.append("  standing: summariesChecked=").append(latest.standingChecked)
                .append(", present=").append(latest.standingSeen > 0 ? "yes" : "not yet")
                .append(" (hours and summary date are screen-only, not shared)\n");
        sb.append("  workout types: ")
                .append(latest.workoutTypes.isEmpty() ? "not reported"
                        : XiaomiRobustnessPolicy.workoutTypesSummary(latest.workoutTypes))
                .append("; blood pressure sample: ")
                .append(latest.bloodPressureSampleReceived > 0
                        ? "received x" + latest.bloodPressureSampleReceived
                                + " (length in events, value not recorded)"
                        : "not received")
                .append("\n");
        sb.append("\nNext checks (one operation each; probe items are sent"
                + " only by the explicit probe tap)\n");
        sb.append("  raise to wake / DND sync / app layout: tap the"
                + " read-only probe once on this screen, wait a few seconds,"
                + " then share this report; the response shape above is the"
                + " evidence. No setting is changed by the probe.\n");
        sb.append("  camera shutter / call answer or end / vibration:")
                .append(" with camera remote on, press the watch shutter")
                .append(" once; during one real incoming call, answer or")
                .append(" end it from the watch once; open the vibration")
                .append(" patterns screen once. The counts above then show")
                .append(" what the watch sent on its own; unknown subtypes")
                .append(" are recorded, never acted on.\n");
        sb.append("\nCapability responses (latest connection)\n");
        sb.append("  responded = a command with that number was received; it may")
                .append(" have been sent by the watch on its own, not only as a reply.\n");
        sb.append("  last rx = last handled receive (clock time, and ms from")
                .append(" authentication); after-request = it answered an")
                .append(" outstanding request, spontaneous = none was")
                .append(" outstanding (watch sent it on its own, or an")
                .append(" extra answer). No correlation id exists, so a")
                .append(" delayed answer and a spontaneous report cannot")
                .append(" be told apart with certainty; these counts are")
                .append(" evidence, not proof. Times and counts only.\n");
        final SimpleDateFormat rxFmt =
                new SimpleDateFormat("HH:mm:ss", Locale.ROOT);
        for (final Capability cap : CAPABILITIES) {
            final String key = cap.key();
            final String state;
            if (latest.responses.contains(key)) {
                state = "responded";
            } else if (countedCount(latest.emptyItems, key) > 0) {
                state = "responded with empty payload x"
                        + countedCount(latest.emptyItems, key)
                        + " (dropped; not counted as a capability answer)";
            } else if (countedCount(latest.missingItems, key) > 0) {
                state = "responded without required field x"
                        + countedCount(latest.missingItems, key)
                        + " (dropped; not counted as a capability answer)";
            } else if (cap.mode == Mode.PROBE) {
                state = latest.requests.contains(key)
                        ? "probe requested, no response yet"
                        : "probe not sent (explicit tap only)";
            } else if (latest.windowDroppedItems.contains(key + "x")) {
                // Distinguish a fail-closed window drop from a watch
                // that did not answer, and say what re-sends it.
                final boolean battery = cap.type == XiaomiSystemService.COMMAND_TYPE
                        && cap.subtype == XiaomiSystemService.CMD_BATTERY;
                final boolean canned = cap.type
                        == XiaomiNotificationService.COMMAND_TYPE
                        && cap.subtype
                        == XiaomiNotificationService.CMD_CANNED_MESSAGES_GET;
                state = "requested, dropped by send window (fail-closed); "
                        + (battery ? "battery retry re-sends it"
                                : canned ? "no automatic re-request (payload required)"
                                        : "staggered re-request re-sends it");
            } else if (latest.requests.contains(key)) {
                state = "requested, no response yet";
            } else {
                state = "not requested in this connection";
            }
            sb.append("  ").append(cap.label).append(" [").append(key).append("]: ").append(state);
            final long[] rx = capabilityRxEntry(latest.capabilityRx, key);
            if (rx != null) {
                final long rxFrom = latest.authMs > 0 ? latest.authMs : latest.startMs;
                sb.append("; last rx ").append(rxFmt.format(new Date(rx[0])))
                        .append(" (+").append(rx[0] - rxFrom).append("ms")
                        .append(latest.authMs > 0 ? " from auth" : " from recording start")
                        .append(") x").append(rx[1])
                        .append(" after-request=").append(rx[2])
                        .append(" spontaneous=").append(rx[3]);
            } else if (latest.responses.contains(key)) {
                // Record written before receive accounting existed.
                sb.append("; last rx not recorded in this record");
            }
            sb.append('\n');
        }
        return sb.toString();
    }
}
