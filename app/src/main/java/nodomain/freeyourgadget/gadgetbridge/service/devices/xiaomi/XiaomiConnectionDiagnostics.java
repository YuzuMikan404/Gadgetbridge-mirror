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

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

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
 * health values are recorded. Because no address is stored, records from
 * several Xiaomi devices are not separated; they share one list.
 */
public final class XiaomiConnectionDiagnostics {
    private static final String PREFS_NAME = "xiaomi_connection_diagnostics";
    private static final String PREF_SESSIONS = "sessions";
    private static final int MAX_SESSIONS = 10;
    public static final long BATTERY_TARGET_MS = 30_000L;

    /** How a capability is requested: an existing Java-side request that may
     * be re-sent, or receive-only (never sent by this code). */
    public enum Mode { EXISTING, NOT_SENT }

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
     * there is a single source. Entries marked NOT_SENT are receive-only:
     * their numbers (or, for DND sync, the setting number) rest on proto
     * comments only, so nothing is sent for them; a command the watch sends
     * on its own is recorded instead.
     */
    public static final Capability[] CAPABILITIES = {
            new Capability("Battery", XiaomiSystemService.COMMAND_TYPE, XiaomiSystemService.CMD_BATTERY, Mode.EXISTING),
            new Capability("Device info / firmware", XiaomiSystemService.COMMAND_TYPE, XiaomiSystemService.CMD_DEVICE_INFO, Mode.EXISTING),
            new Capability("Camera remote", XiaomiSystemService.COMMAND_TYPE, XiaomiSystemService.CMD_CAMERA_REMOTE_GET, Mode.EXISTING),
            new Capability("Password feature", XiaomiSystemService.COMMAND_TYPE, XiaomiSystemService.CMD_PASSWORD_GET, Mode.EXISTING),
            new Capability("DND sync (misc setting get)", XiaomiSystemService.COMMAND_TYPE, XiaomiSystemService.CMD_MISC_SETTING_GET, Mode.NOT_SENT),
            new Capability("Raise to wake", XiaomiSystemService.COMMAND_TYPE, XiaomiSystemService.CMD_RAISE_TO_WAKE_GET, Mode.NOT_SENT),
            new Capability("Simple widgets / app layout", XiaomiSystemService.COMMAND_TYPE, XiaomiSystemService.CMD_SIMPLE_WIDGETS_GET, Mode.NOT_SENT),
            new Capability("Display items / app layout", XiaomiSystemService.COMMAND_TYPE, XiaomiSystemService.CMD_DISPLAY_ITEMS_GET, Mode.EXISTING),
            new Capability("Workout types", XiaomiSystemService.COMMAND_TYPE, XiaomiSystemService.CMD_WORKOUT_TYPES_GET, Mode.EXISTING),
            new Capability("Widget screens", XiaomiSystemService.COMMAND_TYPE, XiaomiSystemService.CMD_WIDGET_SCREENS_GET, Mode.EXISTING),
            new Capability("Widget parts", XiaomiSystemService.COMMAND_TYPE, XiaomiSystemService.CMD_WIDGET_PARTS_GET, Mode.EXISTING),
            new Capability("Device state", XiaomiSystemService.COMMAND_TYPE, XiaomiSystemService.CMD_DEVICE_STATE_GET, Mode.EXISTING),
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

    private static final Set<String> TRACKED_KEYS = new LinkedHashSet<>();

    static {
        for (final Capability cap : CAPABILITIES) {
            TRACKED_KEYS.add(cap.key());
        }
    }

    /** Only capability-table commands are recorded; everything else (for
     * example notification, music and activity traffic) is ignored so that
     * recording does not run on every packet. */
    public static boolean isTracked(final int type, final int subtype) {
        return TRACKED_KEYS.contains(type + ":" + subtype);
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
        public final Set<String> requests = new LinkedHashSet<>();
        public final Set<String> responses = new LinkedHashSet<>();

        String serialize() {
            return startMs + "|" + batteryMs + "|" + batteryAttempts + "|"
                    + txWindowWarnings + "|" + txWin + "|" + sanitize(auth) + "|"
                    + sanitize(firmware) + "|" + sanitize(model) + "|" + sanitize(notes) + "|"
                    + String.join(",", requests) + "|" + String.join(",", responses)
                    + "|" + rerequests;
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
                return s;
            } catch (final NumberFormatException e) {
                return null;
            }
        }
    }

    private static Session current;
    private static List<Session> cachedSessions;
    private static String pendingAuth = "";
    private static int pendingTxWin = -1;
    private static int pendingTxWarnings;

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

    public static synchronized List<Session> sessions() {
        return new ArrayList<>(loadLocked());
    }

    private static synchronized List<Session> loadLocked() {
        if (cachedSessions == null) {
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

    private static synchronized void persistLocked() {
        if (current == null) {
            return;
        }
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
        if (current != null) {
            current.auth = pendingAuth;
            persistLocked();
        }
    }

    public static synchronized void onSessionConfig(final int txWin) {
        pendingTxWin = txWin;
        if (current != null) {
            current.txWin = txWin;
            persistLocked();
        }
    }

    public static synchronized void onTxWindowWarning() {
        if (current != null) {
            current.txWindowWarnings++;
            persistLocked();
        } else {
            pendingTxWarnings++;
        }
    }

    /** Called when authentication succeeds and initialization is about to run. */
    public static synchronized void onConnected() {
        current = new Session();
        current.startMs = System.currentTimeMillis();
        current.auth = pendingAuth;
        current.txWin = pendingTxWin;
        current.txWindowWarnings = pendingTxWarnings;
        pendingTxWarnings = 0;
        persistLocked();
    }

    public static synchronized void onDisconnected() {
        // Keep the finished session visible until the next connection.
        persistLocked();
        current = null;
        pendingAuth = "";
        pendingTxWin = -1;
        pendingTxWarnings = 0;
    }

    public static synchronized void onRequest(final int type, final int subtype) {
        if (current == null || !isTracked(type, subtype)) {
            return;
        }
        boolean changed = current.requests.add(type + ":" + subtype);
        if (type == XiaomiSystemService.COMMAND_TYPE
                && subtype == XiaomiSystemService.CMD_BATTERY && current.batteryMs < 0) {
            current.batteryAttempts++;
            changed = true;
        }
        if (changed) {
            persistLocked();
        }
    }

    public static synchronized void onResponse(final int type, final int subtype) {
        if (current == null || !isTracked(type, subtype)) {
            return;
        }
        // A received command may also be one the watch sent on its own;
        // "responded" in the report means received, not necessarily a reply.
        if (current.responses.add(type + ":" + subtype)) {
            persistLocked();
        }
    }

    public static synchronized boolean hasResponded(final int type, final int subtype) {
        return current != null && current.responses.contains(type + ":" + subtype);
    }

    public static synchronized void onRerequest() {
        if (current != null) {
            current.rerequests++;
            persistLocked();
        }
    }

    public static synchronized void onBatteryLevel() {
        if (current == null || current.batteryMs >= 0) {
            return;
        }
        current.batteryMs = System.currentTimeMillis() - current.startMs;
        persistLocked();
    }

    public static synchronized void onDeviceInfo(final String firmware, final String model) {
        if (current == null) {
            return;
        }
        current.firmware = sanitize(firmware);
        current.model = sanitize(model);
        persistLocked();
    }

    public static synchronized void note(final String note) {
        if (current == null) {
            return;
        }
        final String clean = sanitize(note);
        if (clean.isEmpty() || current.notes.contains(clean)) {
            return;
        }
        current.notes = current.notes.isEmpty() ? clean : current.notes + "; " + clean;
        if (current.notes.length() > 300) {
            current.notes = current.notes.substring(0, 300);
        }
        persistLocked();
    }

    /**
     * Deletes stored records only. A connection in progress keeps recording
     * as the sole remaining session, so clearing during a connection does
     * not stop recording or make answered capabilities look unanswered.
     */
    public static synchronized void clear() {
        cachedSessions = new ArrayList<>();
        if (current != null) {
            cachedSessions.add(current);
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

    /** Masked plain-text report for one-tap sharing. Contains no identifiers. */
    public static synchronized String report() {
        final List<Session> all = sessions();
        final StringBuilder sb = new StringBuilder();
        sb.append("Xiaomi connection diagnostics (masked)\n");
        sb.append("Records are not separated per device.\n");
        if (all.isEmpty()) {
            sb.append("No connection recorded yet. Connect the watch, then reopen this screen.\n");
            return sb.toString();
        }
        final int from = Math.max(0, all.size() - 3);
        int pass = 0;
        for (int i = from; i < all.size(); i++) {
            if (all.get(i).batteryMs >= 0 && all.get(i).batteryMs <= BATTERY_TARGET_MS) {
                pass++;
            }
        }
        sb.append(String.format(Locale.ROOT,
                "Last %d connection(s): battery within 30 s in %d of them%s\n",
                all.size() - from, pass,
                all.size() - from >= 3 ? (pass == 3 ? " - 3/3 PASS" : " - not 3/3") : " (3 needed)"));
        final SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT);
        for (int i = all.size() - 1; i >= 0; i--) {
            final Session s = all.get(i);
            sb.append("\n#").append(i + 1).append(' ').append(fmt.format(new Date(s.startMs))).append('\n');
            sb.append("  ").append(batterySummary(s)).append('\n');
            sb.append("  txWin=").append(s.txWin < 0 ? "unknown" : s.txWin)
                    .append(", tx window warnings=").append(s.txWindowWarnings)
                    .append(", staggered re-requests=").append(s.rerequests).append('\n');
            if (!s.auth.isEmpty()) sb.append("  auth: ").append(s.auth).append('\n');
            if (!s.firmware.isEmpty() || !s.model.isEmpty()) {
                sb.append("  firmware=").append(s.firmware.isEmpty() ? "unknown" : s.firmware)
                        .append(", model=").append(s.model.isEmpty() ? "unknown" : s.model).append('\n');
            }
            if (!s.notes.isEmpty()) sb.append("  notes: ").append(s.notes).append('\n');
        }
        final Session latest = all.get(all.size() - 1);
        sb.append("\nCapability responses (latest connection)\n");
        sb.append("  responded = a command with that number was received; it may")
                .append(" have been sent by the watch on its own, not only as a reply.\n");
        for (final Capability cap : CAPABILITIES) {
            final String key = cap.key();
            final String state;
            if (latest.responses.contains(key)) {
                state = "responded";
            } else if (cap.mode == Mode.NOT_SENT) {
                state = "not sent (no Java-side evidence to send it)";
            } else if (latest.requests.contains(key)) {
                state = "requested, no response yet";
            } else {
                state = "not requested in this connection";
            }
            sb.append("  ").append(cap.label).append(" [").append(key).append("]: ").append(state).append('\n');
        }
        return sb.toString();
    }
}
