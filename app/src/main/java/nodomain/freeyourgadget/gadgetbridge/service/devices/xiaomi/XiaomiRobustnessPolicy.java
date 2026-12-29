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

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;

/**
 * Pure decision logic for Xiaomi robustness and diagnostics. Kept free of
 * Android types so every rule can be unit-tested locally: authentication
 * gating, fail-closed send window, receive-sequence de-duplication,
 * resend de-duplication, A/B experiment conditions and the verdicts that
 * turn recorded counters into confirmed / refuted / undecided findings.
 * No rule here sends anything; callers act on the returned decision.
 */
public final class XiaomiRobustnessPolicy {
    private XiaomiRobustnessPolicy() {
    }

    /** Outcome of handling one received command. */
    public enum HandleResult {
        HANDLED,
        UNKNOWN_TYPE,
        UNKNOWN_SUBTYPE,
        DROPPED_NO_SUBTYPE,
        DROPPED_PRE_AUTH,
        DROPPED_BAD_PAYLOAD,
        /** Tracked capability response without its top-level payload. */
        DROPPED_EMPTY_RESPONSE,
        /** Payload present but a required nested field is absent. */
        DROPPED_MISSING_REQUIRED,
        DROPPED_BAD_STATUS,
        DROPPED_DUPLICATE,
        FAILED
    }

    /**
     * One-variable A/B conditions selectable on the diagnostics screen.
     * BASELINE is the current behaviour (burst, window pacing, retries).
     * Every other condition differs from BASELINE in exactly the named
     * variable, so a difference in outcome can be attributed. Conditions
     * are never enabled automatically; the default is BASELINE.
     */
    public enum Condition {
        BASELINE(true, true, 0L, 0L, -1L),
        /** Window pacing off; retries stay on. */
        NO_WINDOW(false, true, 0L, 0L, -1L),
        /** Battery retry and staggered re-requests off; window stays on. */
        NO_RETRY(true, false, 0L, 0L, -1L),
        /** Whole initialization burst delayed by 10 s. */
        BURST_DELAY_10S(true, true, 10_000L, 0L, -1L),
        /** Services initialized one at a time, 250 ms apart. */
        PACED_250MS(true, true, 0L, 250L, -1L),
        /** Services initialized one at a time, 1000 ms apart. */
        PACED_1000MS(true, true, 0L, 1_000L, -1L),
        /** Single device-info probe at +1 s, full init at +10 s.
         * Retries stay on, exactly as in BASELINE: the only changed
         * variable is probe-plus-delayed-init, so an outcome
         * difference is attributable to that alone. */
        SINGLE_1S(true, true, 10_000L, 0L, 1_000L),
        SINGLE_3S(true, true, 10_000L, 0L, 3_000L),
        SINGLE_5S(true, true, 10_000L, 0L, 5_000L);

        public final boolean windowPacing;
        public final boolean retries;
        public final long initDelayMs;
        public final long paceMs;
        /** Delay of the single probe, or -1 for none. */
        public final long singleProbeMs;

        Condition(final boolean windowPacing, final boolean retries,
                  final long initDelayMs, final long paceMs, final long singleProbeMs) {
            this.windowPacing = windowPacing;
            this.retries = retries;
            this.initDelayMs = initDelayMs;
            this.paceMs = paceMs;
            this.singleProbeMs = singleProbeMs;
        }

        public static Condition fromName(final String name) {
            if (name != null) {
                for (final Condition c : values()) {
                    if (c.name().equals(name)) {
                        return c;
                    }
                }
            }
            return BASELINE;
        }
    }

    /**
     * Effective unacked limit for capability/data traffic. Fail-closed:
     * an unannounced or non-positive window never means unlimited; it
     * means one frame at a time until the watch announces a window.
     * Returns -1 only when window pacing is disabled by the selected
     * A/B condition (an explicit experiment choice, recorded as such).
     */
    public static int effectiveWindowLimit(final int announcedTxWin,
                                           final boolean windowPacing,
                                           final int maxTracked) {
        if (!windowPacing) {
            return -1;
        }
        if (announcedTxWin <= 0) {
            return 1;
        }
        return Math.min(announcedTxWin, maxTracked);
    }

    /**
     * Whether a capability response at {@code msSinceAuth} belongs to
     * the first initialization burst under this condition. The burst
     * starts at the condition's init delay (10 s for BURST_DELAY_10S
     * and SINGLE_*, 0 otherwise) and, for paced conditions, spreads
     * over the per-service pace, so the window is delay + pace span +
     * 2 s. A fixed 2 s window after authentication would count a
     * successful delayed/paced burst as zero first-burst responses
     * and the findings would call that success "unanswered".
     * A SINGLE_* probe answer before the delayed init is not a
     * first-burst response.
     */
    public static boolean isFirstBurst(final Condition condition, final long msSinceAuth) {
        final long start = condition.initDelayMs;
        final long end = start + condition.paceMs * 16L + 2_000L;
        return msSinceAuth >= start && msSinceAuth < end;
    }

    /** Held pre-auth sends older than this are dropped, not flushed:
     * a stale command (for example an old notification) must not be
     * sent after a long authentication as if it were fresh. */
    public static final long HELD_SEND_TTL_MS = 30_000L;

    public static boolean heldSendExpired(final long queuedMs, final long nowMs) {
        return nowMs - queuedMs > HELD_SEND_TTL_MS;
    }

    /**
     * Strict absent-status check on the recorded auth string: both
     * status fields must be recorded absent. A substring search
     * would also match "unknown1=absent" alone, which proves
     * nothing about the status fields.
     */
    public static boolean authStatusAbsent(final String auth) {
        if (auth == null) {
            return false;
        }
        boolean statusAbsent = false;
        boolean authStatusAbsent = false;
        for (final String token : auth.split(" ")) {
            if (token.equals("status=absent")) {
                statusAbsent = true;
            } else if (token.equals("authStatus=absent")) {
                authStatusAbsent = true;
            }
        }
        return statusAbsent && authStatusAbsent;
    }

    /**
     * Which unacked frames one resend writes: the oldest frame
     * always (go-back-N expects it first), plus a rotating slice of
     * the remaining frames so later frames are not starved forever
     * behind an unacked head when the window allows more than one.
     * {@code attempt} counts resends without ack progress.
     */
    public static int[] resendIndices(final int frameCount, final int limit,
                                      final int attempt) {
        if (frameCount <= 0 || limit == 0) {
            return new int[0];
        }
        final int count = limit < 0 ? frameCount : Math.min(frameCount, limit);
        final int[] indices = new int[count];
        indices[0] = 0;
        if (frameCount == 1 || count == 1) {
            return indices;
        }
        final int tail = frameCount - 1;
        final int start = 1 + (int) (((long) Math.max(0, attempt) * (count - 1)) % tail);
        for (int i = 1; i < count; i++) {
            indices[i] = 1 + (start - 1 + i - 1) % tail;
        }
        return indices;
    }

    /** Whether a command may be processed / sent before authentication. */
    public static boolean allowedPreAuth(final int type) {
        return type == 1; // authentication service
    }

    /**
     * Whether an explicit status value is a failure. Absent status is
     * not a failure: on the observed watch the auth status fields are
     * absent in a successful handshake, so absence must be reported as
     * "absent", never as -1 or as an error. Only a present, non-zero,
     * non-one value is treated as an explicit failure for auth, and a
     * present non-zero value for capability responses.
     */
    public static boolean authStatusIsFailure(final boolean present, final int value) {
        return present && value != 0 && value != 1;
    }

    public static boolean capabilityStatusIsFailure(final boolean present, final int value) {
        return present && value != 0;
    }

    public static String statusDisplay(final boolean present, final int value) {
        return present ? String.valueOf(value) : "absent";
    }

    /**
     * Receive-sequence tracker: duplicates must not repeat side
     * effects. Sequence numbers are 8-bit and the peer resends
     * go-back-N style, so any sequence behind the expected one
     * (within half the sequence space, serial-number arithmetic)
     * is an old frame being resent, not only an exact repeat of
     * the previous one. A sequence ahead of expected is a gap:
     * accepted and recorded, because dropping it would also drop
     * every following frame; no nack is sent for gaps (the ack
     * already sent is cumulative, so the peer learns what arrived).
     * The tracker is reset on dispose and on session-config
     * start-response, so a restarted session's sequence space is
     * not mistaken for old frames.
     */
    public static final class ReceiveSeqTracker {
        private int expectedSeq = -1;
        private int duplicates;
        private int gaps;

        /** @return 0 in order, 1 duplicate/old, 2 gap (accepted, recorded). */
        public synchronized int check(final int seq) {
            final int s = seq & 0xff;
            if (expectedSeq < 0) {
                expectedSeq = (s + 1) & 0xff;
                return 0;
            }
            final int ahead = (s - expectedSeq) & 0xff;
            if (ahead == 0) {
                expectedSeq = (s + 1) & 0xff;
                return 0;
            }
            if (ahead <= 127) {
                gaps++;
                expectedSeq = (s + 1) & 0xff;
                return 2;
            }
            duplicates++;
            return 1;
        }

        public synchronized boolean isDuplicate(final int seq) {
            return check(seq) == 1;
        }

        public synchronized void reset() {
            expectedSeq = -1;
        }

        public synchronized int duplicates() {
            return duplicates;
        }

        public synchronized int gaps() {
            return gaps;
        }
    }

    /**
     * Resend de-duplication: repeated nacks for the same expected
     * sequence while a resend is pending (or just ran) must not queue
     * the same frames again.
     */
    public static final class ResendGate {
        private int pendingSeq = -1;
        private long lastResendMs = -1;

        public synchronized boolean tryBegin(final int expectedSeq, final long nowMs,
                                             final long minIntervalMs) {
            if (pendingSeq == expectedSeq) {
                return false;
            }
            // Minimum interval applies even after finish(): a nack
            // burst right after a resend must not immediately queue
            // the same frames again. The resend timer stays armed,
            // so a suppressed resend is retried by the timeout path
            // rather than lost.
            if (lastResendMs >= 0 && nowMs - lastResendMs < minIntervalMs) {
                return false;
            }
            pendingSeq = expectedSeq;
            lastResendMs = nowMs;
            return true;
        }

        public synchronized void finish(final int expectedSeq) {
            if (pendingSeq == expectedSeq) {
                pendingSeq = -1;
            }
        }

        public synchronized void reset() {
            pendingSeq = -1;
            lastResendMs = -1;
        }
    }

    /**
     * Conservative phone-number shape check: an optional leading
     * +, then at least 7 digits allowing spaces, dashes and
     * parentheses, and nothing else. Used to keep the
     * repliesAllowed experiment away from anything that could be
     * a phone number, and to refuse SMS sending for a watch reply
     * whose destination is not phone-shaped.
     */
    public static boolean looksLikePhoneNumber(final String value) {
        if (value == null) {
            return false;
        }
        final String trimmed = value.trim();
        if (!trimmed.matches("\\+?[0-9][0-9 \\-()]*")) {
            return false;
        }
        int digits = 0;
        for (int i = 0; i < trimmed.length(); i++) {
            if (Character.isDigit(trimmed.charAt(i))) {
                digits++;
            }
        }
        return digits >= 7 && digits <= 15;
    }

    /**
     * Whether text contains a phone-number-shaped run of digits.
     * Full-width digits and plus, dot separators and line breaks
     * inside the run are normalised first, so a number written
     * as 090.1234.5678, with full-width digits, or split across
     * lines is still caught (judicial audit 2026-12-29, point 3).
     * The check stays conservative: a long digit run separated
     * by dots (for example a date) also counts, which only
     * keeps that one notification out of the experiment.
     */
    public static boolean containsPhoneNumber(final String text) {
        if (text == null) {
            return false;
        }
        final StringBuilder normalized = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            final char c = text.charAt(i);
            if (c >= '０' && c <= '９') {
                normalized.append((char) ('0' + (c - '０')));
            } else if (c == '＋') {
                normalized.append('+');
            } else if (c == '－' || c == 'ー' || c == '‐' || c == '‑'
                    || c == '–' || c == '—' || c == '−') {
                normalized.append('-');
            } else if (c == '．' || c == '・') {
                normalized.append('.');
            } else if (c == '（') {
                normalized.append('(');
            } else if (c == '）') {
                normalized.append(')');
            } else if (c == '　') {
                normalized.append(' ');
            } else {
                normalized.append(c);
            }
        }
        final java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\\+?\\d[\\d .\\-()\\t\\r\\n]{5,}\\d")
                .matcher(normalized);
        while (m.find()) {
            // looksLikePhoneNumber does not allow dots or line
            // breaks; judge the digit count of the run instead.
            int digits = 0;
            final String run = m.group();
            for (int i = 0; i < run.length(); i++) {
                if (run.charAt(i) >= '0' && run.charAt(i) <= '9') {
                    digits++;
                }
            }
            if (digits >= 7 && digits <= 15) {
                return true;
            }
        }
        return false;
    }

    /** Call phase as far as reply safety is concerned. */
    public enum CallPhase {
        NONE,
        INCOMING_RINGING,
        OUTGOING,
        ANSWERED;

        /** Any call phase blocks the repliesAllowed experiment:
         * incoming, outgoing and answered calls alike. */
        public boolean blocksRepliesExperiment() {
            return this != NONE;
        }
    }

    private static String digitsOnly(final String value) {
        if (value == null) {
            return "";
        }
        final StringBuilder sb = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            if (Character.isDigit(value.charAt(i))) {
                sb.append(value.charAt(i));
            }
        }
        return sb.toString();
    }

    /**
     * Whether two phone numbers denote the same destination,
     * ignoring formatting. A trunk/country-code difference is
     * accepted only when the shorter form still has at least
     * 9 digits and is a suffix of the longer form (with or
     * without its leading trunk zero). Anything else, including
     * an unknown incoming number, does not match.
     */
    public static boolean phoneNumbersMatch(final String a, final String b) {
        final String da = digitsOnly(a);
        final String db = digitsOnly(b);
        if (da.isEmpty() || db.isEmpty()) {
            return false;
        }
        if (da.equals(db)) {
            return true;
        }
        final String shorter = da.length() <= db.length() ? da : db;
        final String longer = da.length() <= db.length() ? db : da;
        if (shorter.length() >= 9 && longer.endsWith(shorter)) {
            return true;
        }
        final String withoutTrunk = shorter.startsWith("0")
                ? shorter.substring(1) : shorter;
        return withoutTrunk.length() >= 9 && longer.endsWith(withoutTrunk);
    }

    /**
     * The only path that may send a canned SMS reply and reject
     * the call: an incoming call is ringing right now, the
     * destination returned by the watch is phone-shaped, and it
     * matches the ringing call's number. Every other reply --
     * including a phone-shaped destination returned for an app
     * notification under the repliesAllowed experiment, a reply
     * during an outgoing or answered call, and a reply whose
     * destination cannot be matched to the ringing call -- is
     * recorded by length only and never acted on.
     */
    public static boolean canSendCannedSmsReply(
            final CallPhase phase, final String destination,
            final String incomingCallNumber) {
        return canSendCannedSmsReply(phase, destination,
                incomingCallNumber, false);
    }

    /**
     * As above, plus the isCall experiment guard: while the one
     * app notification sent as a call (isCall + repliesAllowed,
     * stage 2 of the experiment) is still outstanding on the
     * watch, no canned SMS reply is sent at all, even if a real
     * incoming call starts ringing in the meantime and the
     * returned destination happens to match it. The guard clears
     * only when that notification is dismissed on the watch or
     * deleted on the phone, the experiment is switched off or
     * the records are cleared on the debug screen, or the
     * connection ends (see IsCallTestGuard). A returned reply
     * and a reject/ignore do not clear it, because the test
     * notification may still be on the watch; until it clears,
     * a real canned SMS reply and a watch reject/ignore are
     * recorded only, which the debug screen summary discloses.
     */
    public static boolean canSendCannedSmsReply(
            final CallPhase phase, final String destination,
            final String incomingCallNumber,
            final boolean isCallTestOutstanding) {
        return !isCallTestOutstanding
                && phase == CallPhase.INCOMING_RINGING
                && looksLikePhoneNumber(destination)
                && phoneNumbersMatch(destination, incomingCallNumber);
    }

    /**
     * repliesAllowed experiment gate for app notifications. All
     * conditions must hold: the experiment is explicitly enabled
     * for this one connection on the debug screen (never
     * automatic), no call is in progress (incoming, outgoing or
     * answered; the caller maps the call phase through
     * {@link CallPhase#blocksRepliesExperiment()}), and the
     * notification text contains no phone number. A watch reply
     * to such a notification is recorded by length only and
     * never acted on (see canSendCannedSmsReply), so enabling
     * this only measures whether the watch offers and returns
     * a reply.
     */
    public static boolean repliesAllowedForAppNotification(
            final boolean experimentEnabled, final boolean callInProgress,
            final String title, final String body, final String sender) {
        return repliesAllowedForAppNotification(experimentEnabled,
                callInProgress, title, body, sender, null, null);
    }

    /**
     * As above, with the app name and package name also checked
     * for a phone number (judicial audit 2026-12-29, point 3):
     * every text field sent with the notification is judged,
     * not only title, body and sender.
     */
    public static boolean repliesAllowedForAppNotification(
            final boolean experimentEnabled, final boolean callInProgress,
            final String title, final String body, final String sender,
            final String appName, final String packageName) {
        return experimentEnabled && !callInProgress
                && !containsPhoneNumber(title)
                && !containsPhoneNumber(body)
                && !containsPhoneNumber(sender)
                && !containsPhoneNumber(appName)
                && !containsPhoneNumber(packageName);
    }

    /**
     * State of the stage-2 isCall reply experiment for one
     * connection, as a pure state machine so every transition
     * is unit-tested (judicial audit 2026-12-29, point 2).
     *
     * Two separate facts are kept: whether the one test
     * notification of this connection has been sent (never
     * reset until disconnect, so no second notification is
     * sent as a call in the same connection, even after the
     * guard clears or the switch is turned off and on again),
     * and the id of the test notification still outstanding
     * on the watch (the guard that blocks canned SMS replies
     * and watch reject/ignore).
     *
     * The guard clears only on: dismiss of that id on the
     * watch, delete of that id on the phone, the experiment
     * being switched off or the records cleared on the debug
     * screen, or disconnect. A returned reply and a
     * reject/ignore do not clear it, because the test
     * notification may still be on the watch and a further
     * operation on it must not be mistaken for an operation
     * on a real call. While the guard is up, a watch
     * reject/ignore is recorded only in every call phase,
     * including a real incoming call: the reject command
     * carries no notification id, so it cannot be told apart
     * from a tap on the test notification, and passing it
     * through could reject a real call the user meant to
     * keep. The debug screen summary discloses this.
     */
    public static final class IsCallTestGuard {
        private Integer outstandingId;
        private boolean sentThisConnection;

        /** Mark the one test notification as sent; false when
         * this connection already sent one. */
        public synchronized boolean tryMarkSent(final int notificationId) {
            if (sentThisConnection) {
                return false;
            }
            sentThisConnection = true;
            outstandingId = notificationId;
            return true;
        }

        public synchronized boolean isOutstanding() {
            return outstandingId != null;
        }

        public synchronized boolean sentThisConnection() {
            return sentThisConnection;
        }

        /** Watch dismiss: clears only for the test id itself. */
        public synchronized boolean onDismissed(final int notificationId) {
            return this.clearIfMatches(notificationId);
        }

        /** Phone-side delete: clears only for the test id itself. */
        public synchronized boolean onDeleted(final int notificationId) {
            return this.clearIfMatches(notificationId);
        }

        private boolean clearIfMatches(final int notificationId) {
            if (outstandingId != null && outstandingId == notificationId) {
                outstandingId = null;
                return true;
            }
            return false;
        }

        /**
         * The experiment was switched off, or the records were
         * cleared, on the debug screen: the user stopped the
         * experiment, so the SMS/reject guard ends with it.
         * The sent mark stays, so switching it back on in the
         * same connection does not send a second test
         * notification. Returns true when a guard was up.
         */
        public synchronized boolean onExperimentStopped() {
            final boolean wasOutstanding = outstandingId != null;
            outstandingId = null;
            return wasOutstanding;
        }

        /**
         * A reply came back from the watch. Recorded by the
         * caller; the guard stays up while the test
         * notification may still be on the watch.
         */
        public synchronized boolean onReplyReturned() {
            return outstandingId != null;
        }

        /**
         * A watch reject/ignore arrived. Returns true when it
         * must be recorded only (guard up, any call phase);
         * false when it passes through as before (no test
         * notification outstanding). The guard stays up.
         */
        public synchronized boolean onRejectOrIgnore() {
            return outstandingId != null;
        }

        /** Disconnect ends the connection: both facts reset. */
        public synchronized void onDisconnect() {
            outstandingId = null;
            sentThisConnection = false;
        }
    }

    /** Standing hours from the 24-bit hourly bitmap (bit per hour). */
    public static int standingHours(final int packedBitmap) {
        return Integer.bitCount(packedBitmap & 0xffffff);
    }

    /**
     * Date (yyyy-MM-dd) of a daily summary in the sample's own
     * timezone, not the phone's (judicial audit 2026-12-29,
     * point 5): the standing-hours screen display is compared
     * with the watch display for the same day, so the date
     * must be the watch-side day. The sample timezone is an
     * offset in 15-minute blocks (XiaomiActivityFileId).
     * Returns "" for an offset outside -18:00..+18:00, so an
     * implausible value is shown as unknown, never as a date
     * in the wrong timezone.
     */
    public static String summaryDate(final long timestampMs,
                                     final int timezoneQuarterHours) {
        if (timezoneQuarterHours < -72 || timezoneQuarterHours > 72) {
            return "";
        }
        return java.time.Instant.ofEpochMilli(timestampMs)
                .atOffset(java.time.ZoneOffset.ofTotalSeconds(
                        timezoneQuarterHours * 15 * 60))
                .toLocalDate().toString();
    }

    /** Manual blood-pressure entry shape: "120/80" (systolic/diastolic). */
    public static boolean validManualBloodPressure(final String value) {
        if (value == null) {
            return false;
        }
        final java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("^(\\d{2,3})/(\\d{2,3})$").matcher(value.trim());
        if (!m.matches()) {
            return false;
        }
        final int systolic = Integer.parseInt(m.group(1));
        final int diastolic = Integer.parseInt(m.group(2));
        return systolic >= 60 && systolic <= 260
                && diastolic >= 30 && diastolic <= 160 && systolic > diastolic;
    }

    /** Manual cycle-start entry shape: ISO date yyyy-MM-dd. */
    public static boolean validManualDate(final String value) {
        if (value == null || !value.trim().matches("^\\d{4}-\\d{2}-\\d{2}$")) {
            return false;
        }
        try {
            java.time.LocalDate.parse(value.trim());
            return true;
        } catch (final Exception e) {
            return false;
        }
    }

    /** Manual travel-time entry shape: whole minutes, 0..1440. */
    public static boolean validManualTravelMinutes(final String value) {
        if (value == null || !value.trim().matches("^\\d{1,4}$")) {
            return false;
        }
        final int minutes = Integer.parseInt(value.trim());
        return minutes >= 0 && minutes <= 1440;
    }

    /**
     * Days from a manual cycle-start date to today, for the
     * screen-only display. Arithmetic only: no cycle length is
     * assumed and no next date is predicted, because neither is
     * evidenced. Returns -1 for an invalid or future date, so a
     * future start date is rejected at entry instead of showing
     * a negative count, and for a start more than
     * MAX_CYCLE_ELAPSED_DAYS ago: a start that old is a stale
     * record or a mistyped year, not the current cycle, and
     * showing a four-figure day count would hide that
     * (judicial audit 2026-12-29, point 6).
     */
    public static final long MAX_CYCLE_ELAPSED_DAYS = 366;

    public static long cycleElapsedDays(final String start, final String today) {
        if (!validManualDate(start) || !validManualDate(today)) {
            return -1;
        }
        final long days = java.time.temporal.ChronoUnit.DAYS.between(
                java.time.LocalDate.parse(start.trim()),
                java.time.LocalDate.parse(today.trim()));
        return days < 0 || days > MAX_CYCLE_ELAPSED_DAYS ? -1 : days;
    }

    /** Manual travel minutes as "45 min (0:45)"; "" when invalid. */
    public static String travelMinutesDisplay(final String value) {
        if (!validManualTravelMinutes(value)) {
            return "";
        }
        final int minutes = Integer.parseInt(value.trim());
        return minutes + " min (" + (minutes / 60) + ":"
                + String.format(java.util.Locale.ROOT, "%02d", minutes % 60) + ")";
    }

    /**
     * Manual workout memo shape: 1..80 characters and no
     * control or display-disrupting characters, so the
     * screen-only display stays one line and reads as typed.
     * Empty is not a memo (clearing the field is handled by
     * the caller before validation). Rejected: ISO controls,
     * Unicode format characters (bidirectional controls,
     * zero-width and directional marks, byte-order mark) and
     * line/paragraph separators (judicial audit 2026-12-29,
     * point 6). The memo is free text; it is never sent to
     * the watch (no evidenced workout-edit command).
     */
    public static boolean validManualWorkoutMemo(final String value) {
        if (value == null || value.trim().isEmpty()
                || value.codePointCount(0, value.length()) > 80) {
            return false;
        }
        for (int i = 0; i < value.length();) {
            final int cp = value.codePointAt(i);
            final int type = Character.getType(cp);
            if (Character.isISOControl(cp)
                    || type == Character.FORMAT
                    || type == Character.LINE_SEPARATOR
                    || type == Character.PARAGRAPH_SEPARATOR) {
                return false;
            }
            i += Character.charCount(cp);
        }
        return true;
    }

    /**
     * Count summary of the workout-type codes the watch reported
     * (comma-separated), e.g. "count=142 distinct=142
     * duplicates=0". Codes only; names come from the existing
     * XiaomiWorkoutType mapping where a screen shows them.
     * Non-numeric entries are counted separately, never guessed.
     */
    public static String workoutTypesSummary(final String codesCsv) {
        if (codesCsv == null || codesCsv.trim().isEmpty()) {
            return "count=0 distinct=0 duplicates=0";
        }
        final java.util.Set<String> distinct = new java.util.HashSet<>();
        int count = 0;
        int nonNumeric = 0;
        for (final String part : codesCsv.split(",")) {
            final String code = part.trim();
            if (code.isEmpty()) {
                continue;
            }
            count++;
            if (!code.matches("^\\d+$")) {
                nonNumeric++;
                distinct.add(code);
            } else {
                // Numeric codes compare by value: 001 and 1 are
                // the same workout type, not two distinct ones
                // (judicial audit 2026-12-29, point 6).
                final String normalized = code.replaceFirst("^0+(?!$)", "");
                distinct.add(normalized);
            }
        }
        String summary = "count=" + count + " distinct=" + distinct.size()
                + " duplicates=" + (count - distinct.size());
        if (nonNumeric > 0) {
            summary += " nonNumeric=" + nonNumeric;
        }
        return summary;
    }

    public enum Verdict { CONFIRMED, REFUTED, UNDECIDED }

    /** Counters a verdict is computed from; filled by diagnostics. */
    public static final class Evidence {
        public int capabilityRequests;
        public int capabilityResponses;
        public int firstBurstResponses;
        public int batteryAttempts;
        public long batteryMs = -1;
        public int txWindowWarnings;
        public int parseFailures;
        public int decryptFailures;
        public int unknownCommands;
        public int unknownChannels;
        public int duplicates;
        public int seqGaps;
        public int preAuthDropped;
        public int windowDropped;
        public int capabilityRequestEvents;
        public int standingFilesChecked;
        public int received;
        public int processed;
        public int reauths;
        public boolean authStatusAbsent;
        public boolean standingDataSeen;
        public boolean standingDataChecked;
        public boolean notSentReceived;
        public boolean heartRateAdoptedRecorded;
        public long firstResponseMs = -1;
        public long singleProbeResponseMs = -1;
        public String condition = Condition.BASELINE.name();
        public int rerequests;
    }

    /**
     * Findings with explicit decision rules. A finding is only
     * CONFIRMED or REFUTED when the recorded evidence meets the rule;
     * otherwise it stays UNDECIDED. Nothing is inferred from absence
     * of recording.
     */
    public static String[] findings(final Evidence e) {
        final java.util.List<String> out = new java.util.ArrayList<>();
        // Initial burst unanswered: many distinct requests, no
        // first-burst response, and few responses overall. The
        // overall-response guard keeps a successful delayed or
        // paced burst (BURST_DELAY_10S, PACED_*) from ever being
        // reported as unanswered, even if the first-burst counter
        // and the condition disagree.
        final boolean burstUnanswered = e.capabilityRequests >= 10
                && e.firstBurstResponses == 0 && e.capabilityResponses < 10;
        if (burstUnanswered) {
            out.add("initial-burst-unanswered: CONFIRMED (distinct requests="
                    + e.capabilityRequests + ", request events="
                    + e.capabilityRequestEvents + ", responses="
                    + e.capabilityResponses + ", first-burst responses=0"
                    + ", condition=" + e.condition
                    + ", window-dropped=" + e.windowDropped + ")");
        } else if (e.firstBurstResponses > 0 || e.capabilityResponses >= 10) {
            out.add("initial-burst-unanswered: REFUTED (first-burst responses="
                    + e.firstBurstResponses + ", responses="
                    + e.capabilityResponses + ", condition=" + e.condition + ")");
        } else {
            out.add("initial-burst-unanswered: UNDECIDED (too few requests recorded)");
        }
        // Single re-send answered: battery arrived only on a retry.
        if (e.batteryMs >= 0 && e.batteryAttempts > 1) {
            out.add("single-resend-answered: CONFIRMED (battery via request #"
                    + e.batteryAttempts + ")");
        } else if (e.batteryMs >= 0 && e.batteryAttempts == 1) {
            out.add("single-resend-answered: REFUTED for battery (first request answered)");
        } else {
            out.add("single-resend-answered: UNDECIDED (battery not received)");
        }
        // TX window overflow as cause: refuted when warnings are zero
        // yet the burst still went unanswered.
        if (e.txWindowWarnings == 0 && e.windowDropped == 0 && burstUnanswered) {
            out.add("tx-window-overflow-is-cause: REFUTED (warnings=0, window-dropped=0,"
                    + " still unanswered)");
        } else if ((e.txWindowWarnings > 0 || e.windowDropped > 0)
                && e.firstBurstResponses == 0) {
            out.add("tx-window-overflow-is-cause: UNDECIDED (warnings="
                    + e.txWindowWarnings + "; compare NO_WINDOW condition)");
        } else {
            out.add("tx-window-overflow-is-cause: UNDECIDED");
        }
        // No receive-side loss: every loss-shaped counter must be
        // zero, not only parse/decrypt. Unknown commands, unknown
        // channels, sequence gaps, duplicates (a resend means an
        // earlier frame did not get through) and pre-auth drops
        // each keep this from being refuted.
        final boolean noLossCounters = e.parseFailures == 0 && e.decryptFailures == 0
                && e.unknownCommands == 0 && e.unknownChannels == 0
                && e.seqGaps == 0 && e.duplicates == 0 && e.preAuthDropped == 0;
        if (e.received > 0 && noLossCounters) {
            out.add("receive-side-loss: REFUTED (received=" + e.received
                    + ", all loss counters=0)");
        } else if (e.parseFailures > 0 || e.decryptFailures > 0) {
            out.add("receive-side-loss: CONFIRMED possible (parse=" + e.parseFailures
                    + ", decrypt=" + e.decryptFailures + ")");
        } else if (e.received > 0) {
            out.add("receive-side-loss: UNDECIDED (unknown=" + e.unknownCommands
                    + ", unknownChannels=" + e.unknownChannels
                    + ", seqGaps=" + e.seqGaps + ", duplicates=" + e.duplicates
                    + ", preAuthDropped=" + e.preAuthDropped + ")");
        } else {
            out.add("receive-side-loss: UNDECIDED (nothing received yet)");
        }
        out.add(e.authStatusAbsent
                ? "auth-status-absent-not-failure: CONFIRMED (status fields absent in accepted handshake)"
                : "auth-status-absent-not-failure: UNDECIDED (absent status not observed this session)");
        // Not-ready window boundary from single-probe timing.
        if (e.singleProbeResponseMs >= 0) {
            out.add("post-auth-not-ready-boundary: probe answered at +"
                    + e.singleProbeResponseMs + " ms under " + e.condition
                    + " (boundary at or before this delay)");
        } else if (e.condition.startsWith("SINGLE_")) {
            out.add("post-auth-not-ready-boundary: probe unanswered under " + e.condition
                    + " (boundary after this delay)");
        } else {
            out.add("post-auth-not-ready-boundary: UNDECIDED (run SINGLE_1S/3S/5S)");
        }
        out.add("effect-attribution: condition=" + e.condition
                + " (compare one-variable conditions; no attribution from a single run)");
        out.add(e.reauths > 0
                ? "reauth-trigger: re-authentications=" + e.reauths + " (see events for trigger)"
                : "reauth-trigger: none this session");
        // Observed 2026-12-28: 20:38 re-authentication second burst
        // answered 23 capabilities; 21:20 no re-authentication
        // (merged=0) reproduced the unanswered initial burst with
        // only battery (via retry) and weather locations responding.
        // That pairing strengthens the post-auth not-ready window and
        // the re-authentication-as-rescue reading; neither is closed
        // until SINGLE_1S/3S/5S and BURST_DELAY_10S runs are recorded.
        if (e.reauths == 0 && burstUnanswered) {
            out.add("reauth-rescue-hypothesis: SUPPORTED (no re-authentication, "
                    + "initial burst unanswered reproduced)");
        } else if (e.reauths > 0 && e.capabilityResponses >= 10) {
            out.add("reauth-rescue-hypothesis: SUPPORTED (capabilities answered "
                    + "in a session with re-authentication)");
        } else {
            out.add("reauth-rescue-hypothesis: UNDECIDED");
        }
        if (e.rerequests == 0 && e.capabilityRequests >= 10
                && e.capabilityResponses < e.capabilityRequests) {
            out.add("staggered-rerequest: not yet fired at verdict time (count=0); "
                    + "unanswered items may still answer after it fires");
        }
        out.add(e.heartRateAdoptedRecorded
                ? "heart-rate-adopted-packet: recorded on screen (value not stored)"
                : "heart-rate-adopted-packet: UNDECIDED (no manual measurement recorded)");
        if (e.standingDataSeen) {
            out.add("standing-data: CONFIRMED present (value not stored, files checked="
                    + e.standingFilesChecked + ")");
        } else if (e.standingFilesChecked >= 2) {
            out.add("standing-data: REFUTED for checked files (files checked="
                    + e.standingFilesChecked + ", no standing bits)");
        } else if (e.standingFilesChecked == 1 || e.standingDataChecked) {
            out.add("standing-data: UNDECIDED (only one daily summary checked;"
                    + " one file cannot refute it)");
        } else {
            out.add("standing-data: UNDECIDED (daily summary not checked yet)");
        }
        out.add(e.notSentReceived
                ? "not-sent-commands-spontaneous: CONFIRMED (watch sent one unprompted)"
                : "not-sent-commands-spontaneous: UNDECIDED (none received; operate the watch setting once)");
        return out.toArray(new String[0]);
    }

    /** Subtypes with no handler that must still be recorded reliably
     * when received (record only, never processed or answered):
     * schedule 2/3/4/5/11/13/17/18 (alarm and reminder edit/delete
     * acks, the world-clocks set subtype 11, and the unhandled
     * schedule subtypes 3, 5 and 13, so a watch-side schedule
     * change that arrives under one of them is evidenced instead
     * of vanishing into the bounded generic unhandled list),
     * notification 3/4, system 25/27/34 (raise-to-wake set,
     * simple-widgets set and DND status: proto-comment numbers
     * only, never sent; counted here on every path including
     * pre-auth drops, with the numeric content recorded by the
     * system service when it is processed), system 47/59, RPK
     * launch/session/message, and every calendar command. */
    public static boolean isWatchedUnknown(final int type, final int subtype) {
        if (type == 12) {
            return true;
        }
        switch (type) {
            case 17: return subtype == 2 || subtype == 3 || subtype == 4
                    || subtype == 5 || subtype == 11 || subtype == 13
                    || subtype == 17 || subtype == 18;
            case 7: return subtype == 3 || subtype == 4;
            case 2: return subtype == 25 || subtype == 27 || subtype == 34
                    || subtype == 47 || subtype == 59;
            case 20: return subtype == 4 || subtype == 7 || subtype == 8;
            default: return false;
        }
    }

    /** breathingScore: 0 = unsupported, 1 = on, 2 = off (proto comment).
     * The toggle exists only when the field is present and non-zero,
     * matching irregularRhythmAlert / sleepRespiratoryRate. Confirmed
     * on device 2026-12-29: the breathing-score setting appeared in
     * the real settings screen under this gate. */
    public static boolean breathingScoreSupported(final boolean present, final int value) {
        return present && value != 0;
    }

    public static final int HR_SCREEN_BASE = 0;
    public static final int HR_SCREEN_STRESS = 1;
    public static final int HR_SCREEN_SPO2 = 2;
    public static final int HR_SCREEN_STRESS_SPO2 = 3;

    /** Heart-rate settings screen choice: SpO2 must not depend on the
     * stress feature flag, and vice versa. */
    public static int heartRateScreenChoice(final boolean featStress, final boolean featSpo2) {
        if (featStress && featSpo2) return HR_SCREEN_STRESS_SPO2;
        if (featSpo2) return HR_SCREEN_SPO2;
        if (featStress) return HR_SCREEN_STRESS;
        return HR_SCREEN_BASE;
    }

    /** DataUploadAck md5 verdict; the digest itself is never recorded. */
    public static String md5Verdict(final byte[] expected, final byte[] actual) {
        if (actual == null || actual.length == 0) return "absent";
        if (expected == null || expected.length == 0) return "no-upload";
        if (expected.length != actual.length) return "mismatch";
        int diff = 0;
        for (int i = 0; i < expected.length; i++) {
            diff |= expected[i] ^ actual[i];
        }
        return diff == 0 ? "match" : "mismatch";
    }

    // ---- Schedule live-refresh (world clocks / alarms / reminders /
    // sleep mode) ----
    // The watch does not reliably announce schedule changes made on
    // it while connected, and these items were only fetched once at
    // initialize. The rules below decide, purely, when an existing
    // GET may be re-sent (screen entry, invalidation signal) and
    // when a set send must verify freshness first so a stale phone
    // cache cannot overwrite a watch-side change. No rule here
    // invents a command: callers only re-send GET subtypes that are
    // already sent at initialize (17:0/8/10/14).

    /** Screen-entry re-GET throttle per schedule item. */
    public static final long SCHEDULE_REFRESH_THROTTLE_MS = 30_000L;
    /** A set/edit/delete subtype received within this window after
     * our own send of the same subtype is its ACK, not a watch-side
     * change signal. */
    public static final long SCHEDULE_ACK_WINDOW_MS = 5_000L;
    /** GETs for the same item closer than this are coalesced: the
     * in-flight response is awaited instead of sending again. */
    public static final long SCHEDULE_GET_COALESCE_MS = 2_000L;
    /** How long a freshness-verifying send waits for the GET
     * response before it is dropped rather than sent stale. */
    public static final long SCHEDULE_VERIFY_TIMEOUT_MS = 10_000L;

    /** Screen-entry refresh: send the GET unless one was sent for
     * this item within the throttle window. lastGetSentMs <= 0
     * means none sent yet this connection. */
    public static boolean shouldRefreshSchedule(final long lastGetSentMs, final long nowMs) {
        return lastGetSentMs <= 0 || nowMs - lastGetSentMs >= SCHEDULE_REFRESH_THROTTLE_MS;
    }

    /** Invalidation / forced refresh: send unless a GET for this
     * item is already in flight (sent within the coalesce window),
     * in which case its response settles the state. */
    public static boolean shouldForceRefreshSchedule(final long lastGetSentMs, final long nowMs) {
        return lastGetSentMs <= 0 || nowMs - lastGetSentMs >= SCHEDULE_GET_COALESCE_MS;
    }

    /** True when a received set/edit/delete subtype is explained as
     * the ACK of our own send of that subtype moments earlier. */
    public static boolean isOwnScheduleAck(final long lastSetSentMs, final long nowMs) {
        return lastSetSentMs > 0 && nowMs >= lastSetSentMs
                && nowMs - lastSetSentMs <= SCHEDULE_ACK_WINDOW_MS;
    }

    /**
     * Maps a received schedule set/edit/delete subtype to the
     * existing GET subtype that re-reads that item, or -1 when the
     * subtype carries no such meaning. Create subtypes (1/15) are
     * excluded: their ACK flow already re-GETs. Unknown subtypes
     * (3/5) are excluded: which item they belong to is unevidenced.
     * Receiving one of these is used only as an invalidation
     * signal; its payload is never applied.
     */
    public static int scheduleInvalidationGetSubtype(final int subtype) {
        switch (subtype) {
            case 2:  // alarm edit
            case 4:  // alarm delete
                return 0;   // alarms GET
            case 9:  // sleep mode set
                return 8;   // sleep mode GET
            case 11: // world clocks set
            case 13: // world clock delete (proto note)
                return 10;  // world clocks GET
            case 17: // reminder edit
            case 18: // reminder delete
                return 14;  // reminders GET
            default:
                return -1;
        }
    }

    public enum ScheduleSendDecision {
        /** Cache is fresh enough; send the set now. */
        SEND_NOW,
        /** Re-GET first and only send if the watch state still
         * matches the cache the edit was based on. */
        VERIFY_FIRST
    }

    /**
     * Freshness gate for schedule set sends (full-list world
     * clocks, diff-based alarms/reminders, sleep mode).
     *
     * @param invalidated a watch-side change signal arrived since
     *        the last GET response for this item
     * @param everVerified a GET response for this item was received
     *        at least once this connection
     * @param lastVerifiedMs when the last GET response arrived
     * @param lastGetSentMs when the last GET was sent
     */
    public static ScheduleSendDecision scheduleSendDecision(final boolean invalidated,
                                                            final boolean everVerified,
                                                            final long lastVerifiedMs,
                                                            final long lastGetSentMs,
                                                            final long nowMs) {
        if (invalidated) {
            return ScheduleSendDecision.VERIFY_FIRST;
        }
        if (!everVerified) {
            // A GET is in flight (initialize or screen entry): wait
            // for it rather than diffing against an empty cache.
            // If none was answered for a whole verify timeout, the
            // watch is not answering this GET; keep the previous
            // behaviour instead of making the item unsendable.
            if (lastGetSentMs > 0 && nowMs - lastGetSentMs < SCHEDULE_VERIFY_TIMEOUT_MS) {
                return ScheduleSendDecision.VERIFY_FIRST;
            }
            return ScheduleSendDecision.SEND_NOW;
        }
        if (nowMs - lastVerifiedMs > SCHEDULE_REFRESH_THROTTLE_MS) {
            return ScheduleSendDecision.VERIFY_FIRST;
        }
        return ScheduleSendDecision.SEND_NOW;
    }

    // Limits of the freshness gate (judicial audit 2026-12-29,
    // point 6): this is a stale-cache guard, not a proof that a
    // watch-side change can never be overwritten. A send within
    // SCHEDULE_REFRESH_THROTTLE_MS of the last verification goes
    // out unverified, so a change made on the watch inside that
    // window can still be overwritten. A never-verified item
    // whose GET stayed unanswered for a whole verify timeout also
    // sends unverified (previous behaviour, so the item stays
    // usable when the watch does not answer this GET). An own set
    // ACK inside SCHEDULE_ACK_WINDOW_MS counts as verified, which
    // cannot detect a partial application on the watch. Reports
    // and UI text must not claim more than this.

    /**
     * Generation-based bookkeeping for schedule GETs, held sends
     * and invalidation signals (judicial audit 2026-12-29,
     * point 1). The previous form compared cumulative sent and
     * response totals, so one unanswered GET (a known behaviour
     * of this watch) left the totals permanently apart and every
     * later verified send was silently dropped. Here each GET
     * carries a per-item generation; a response answers the
     * oldest outstanding generation, a held send is released by
     * the response to its own verify generation (or by a later
     * spontaneous report, whose state the caller's fingerprint
     * check still gates), and generations older than the verify
     * timeout are declared lost when a new GET is sent, so a
     * missing answer cannot wedge later sends. The protocol has
     * no correlation id, so a delayed answer and a spontaneous
     * report cannot be told apart with certainty; matching is
     * oldest-first and the fingerprint comparison remains the
     * guard against sending over a changed watch state.
     */
    public static final class ScheduleFreshnessTracker {
        private static final class Item {
            long lastGeneration;
            /** Outstanding [generation, sentMs], oldest first. */
            final ArrayDeque<long[]> outstanding = new ArrayDeque<>();
            boolean invalidated;
            long invalidatedAfterGeneration;
            long pendingGeneration = -1;
        }

        /** What one GET response settled. */
        public static final class ResponseOutcome {
            /** The held send's verify response arrived. */
            public final boolean releasePending;
            /** A GET sent after the invalidation signal is still
             * owed: every pre-signal GET is answered and none was
             * sent after the signal. */
            public final boolean needReGet;

            ResponseOutcome(final boolean releasePending, final boolean needReGet) {
                this.releasePending = releasePending;
                this.needReGet = needReGet;
            }
        }

        private final Map<Integer, Item> items = new HashMap<>();

        private Item item(final int getSubtype) {
            return items.computeIfAbsent(getSubtype, k -> new Item());
        }

        /** Generations unanswered for a whole verify timeout are
         * declared lost, so they cannot consume the answer to a
         * later GET or block a held send forever. */
        private static void pruneLost(final Item item, final long nowMs) {
            while (!item.outstanding.isEmpty()
                    && nowMs - item.outstanding.peekFirst()[1]
                            > SCHEDULE_VERIFY_TIMEOUT_MS) {
                item.outstanding.pollFirst();
            }
        }

        /** Records one sent GET; returns its generation. */
        public long noteGetSent(final int getSubtype, final long nowMs) {
            final Item item = item(getSubtype);
            pruneLost(item, nowMs);
            final long generation = ++item.lastGeneration;
            item.outstanding.addLast(new long[]{generation, nowMs});
            return generation;
        }

        /**
         * Records a watch-side change signal for the item.
         *
         * @return true when the caller should send a GET now (no
         *         GET sent after the signal is outstanding yet);
         *         the caller may still coalesce it against a very
         *         recent GET, in which case the response outcome
         *         reports needReGet instead
         */
        public boolean noteInvalidated(final int getSubtype, final long nowMs) {
            final Item item = item(getSubtype);
            pruneLost(item, nowMs);
            if (item.invalidated) {
                for (final long[] entry : item.outstanding) {
                    if (entry[0] > item.invalidatedAfterGeneration) {
                        return false;
                    }
                }
            }
            item.invalidated = true;
            item.invalidatedAfterGeneration = item.lastGeneration;
            return true;
        }

        public boolean isInvalidated(final int getSubtype) {
            final Item item = items.get(getSubtype);
            return item != null && item.invalidated;
        }

        /**
         * Holds a send until the response to the given verify
         * generation arrives.
         *
         * @return true when an earlier held send for the same item
         *         was superseded (the caller must tell the user;
         *         the earlier edit does not run)
         */
        public boolean holdSend(final int getSubtype, final long generation) {
            final Item item = item(getSubtype);
            final boolean superseded = item.pendingGeneration >= 0;
            item.pendingGeneration = generation;
            return superseded;
        }

        /** Records one GET response (or spontaneous report) for
         * the item, after the caller applied it to the cache. */
        public ResponseOutcome noteGetResponse(final int getSubtype) {
            final Item item = item(getSubtype);
            final long[] answered = item.outstanding.pollFirst();
            final long matched = answered == null ? -1 : answered[0];
            boolean releasePending = false;
            if (item.pendingGeneration >= 0
                    && (matched < 0 || matched >= item.pendingGeneration)) {
                item.pendingGeneration = -1;
                releasePending = true;
            }
            boolean needReGet = false;
            if (item.invalidated) {
                if (matched < 0
                        || matched > item.invalidatedAfterGeneration) {
                    // Answered by a GET sent after the signal (or
                    // by a report that arrived after it): settled.
                    item.invalidated = false;
                } else {
                    boolean postSignalOutstanding = false;
                    for (final long[] entry : item.outstanding) {
                        if (entry[0] > item.invalidatedAfterGeneration) {
                            postSignalOutstanding = true;
                            break;
                        }
                    }
                    needReGet = !postSignalOutstanding;
                }
            }
            return new ResponseOutcome(releasePending, needReGet);
        }

        /**
         * The verify timeout of a held send elapsed.
         *
         * @return true when that send was still held and is now
         *         dropped; its generation and every older
         *         outstanding generation are declared lost so the
         *         next edit is not wedged by the same silence
         */
        public boolean notePendingTimeout(final int getSubtype,
                                          final long generation) {
            final Item item = items.get(getSubtype);
            if (item == null || item.pendingGeneration != generation) {
                return false;
            }
            item.pendingGeneration = -1;
            item.outstanding.removeIf(entry -> entry[0] <= generation);
            return true;
        }

        public int outstandingCount(final int getSubtype) {
            final Item item = items.get(getSubtype);
            return item == null ? 0 : item.outstanding.size();
        }

        public void clear() {
            items.clear();
        }
    }

    // ---- Reminder report trust gate (judicial audit 2026-12-29,
    // point 2) ----
    // A reminder report drives DB deletions and overwrites, so it
    // is held to the same standard as world clocks: a malformed,
    // duplicated or oversized report, and an empty report while
    // watch-owned rows exist, delete and overwrite nothing. An
    // empty report can also mean the user deleted every reminder
    // on the watch; that state then stays unsynced until a
    // non-empty report or a phone-side send, which is the safe
    // direction (no data loss). A well-formed but partial report
    // cannot be recognised from one response, so deletions
    // additionally need the same missing set in two consecutive
    // trustworthy reports at least REMINDER_DELETION_CONFIRM_MS
    // apart: one partial answer deletes nothing, and a real
    // watch-side deletion is applied on the next refresh.

    /** Minimum separation of the two reports that confirm a
     * watch-side reminder deletion. */
    public static final long REMINDER_DELETION_CONFIRM_MS = 3_000L;

    public static boolean isTrustworthyReminderReport(
            final int reportCount, final int maxReminders,
            final int malformedCount, final int duplicateCount,
            final boolean hasExistingWatchRows) {
        if (malformedCount > 0 || duplicateCount > 0) {
            return false;
        }
        if (maxReminders > 0 && reportCount > maxReminders) {
            return false;
        }
        return reportCount > 0 || !hasExistingWatchRows;
    }

    /**
     * Whether the currently missing watch-owned reminder ids may
     * be deleted from the DB: the same non-empty missing set was
     * already seen in the previous trustworthy report, long
     * enough ago that it is a second observation, not a repeated
     * delivery of the same partial answer.
     */
    public static boolean reminderDeletionConfirmed(
            final String previousMissingFingerprint,
            final long previousMissingMs,
            final String currentMissingFingerprint,
            final long nowMs) {
        return currentMissingFingerprint != null
                && !currentMissingFingerprint.isEmpty()
                && currentMissingFingerprint.equals(previousMissingFingerprint)
                && previousMissingMs > 0
                && nowMs - previousMissingMs >= REMINDER_DELETION_CONFIRM_MS;
    }
}
