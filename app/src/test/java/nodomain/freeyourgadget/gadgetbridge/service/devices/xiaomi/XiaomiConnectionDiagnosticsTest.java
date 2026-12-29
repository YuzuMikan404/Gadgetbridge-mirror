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

import org.junit.Assert;
import org.junit.Test;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.services.XiaomiScheduleService;
import nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.services.XiaomiSystemService;

public class XiaomiConnectionDiagnosticsTest {

    @Test
    public void sessionRoundTrips() {
        final XiaomiConnectionDiagnostics.Session session = new XiaomiConnectionDiagnostics.Session();
        session.startMs = 1767000000000L;
        session.batteryMs = 9000;
        session.batteryAttempts = 2;
        session.txWindowWarnings = 0;
        session.txWin = 3;
        session.auth = "subtype=27 status=-1 authStatus=-1 unknown1=true";
        session.firmware = "V2.2.111";
        session.model = "M2351W1";
        session.notes = "dndSync enabled=-1; raiseToWake mode=1 start=true end=false";
        session.rerequests = 7;
        session.requests.add("2:1");
        session.requests.add("17:10");
        session.responses.add("2:1");

        final XiaomiConnectionDiagnostics.Session restored =
                XiaomiConnectionDiagnostics.Session.deserialize(session.serialize());

        Assert.assertNotNull(restored);
        Assert.assertEquals(session.startMs, restored.startMs);
        Assert.assertEquals(9000, restored.batteryMs);
        Assert.assertEquals(2, restored.batteryAttempts);
        Assert.assertEquals(3, restored.txWin);
        Assert.assertEquals("V2.2.111", restored.firmware);
        Assert.assertTrue(restored.requests.contains("17:10"));
        Assert.assertTrue(restored.responses.contains("2:1"));
        Assert.assertFalse(restored.responses.contains("17:10"));
        Assert.assertEquals(session.notes, restored.notes);
        Assert.assertEquals(7, restored.rerequests);
        Assert.assertEquals(session.auth, restored.auth);
        Assert.assertEquals(session.model, restored.model);
    }

    @Test
    public void sanitizeStripsSeparatorsAndIdentifiers() {
        Assert.assertEquals("fwV2.2.111", XiaomiConnectionDiagnostics.sanitize("fw|V2.2.111\n"));
        Assert.assertEquals("", XiaomiConnectionDiagnostics.sanitize(null));
        Assert.assertEquals("a;b", XiaomiConnectionDiagnostics.sanitize("a;b"));
        // Serialised notes cannot break the line format.
        final XiaomiConnectionDiagnostics.Session session = new XiaomiConnectionDiagnostics.Session();
        session.startMs = 1L;
        session.notes = "x|y\nz";
        final XiaomiConnectionDiagnostics.Session restored =
                XiaomiConnectionDiagnostics.Session.deserialize(session.serialize());
        Assert.assertNotNull(restored);
        Assert.assertFalse(restored.notes.contains("|"));
        Assert.assertFalse(restored.notes.contains("\n"));
    }

    @Test
    public void capabilityTableUsesServiceConstantsAndReceiveOnlyEntries() {
        final Set<String> keys = new HashSet<>();
        int notSent = 0;
        for (final XiaomiConnectionDiagnostics.Capability cap : XiaomiConnectionDiagnostics.CAPABILITIES) {
            Assert.assertTrue("duplicate capability " + cap.key(), keys.add(cap.key()));
            Assert.assertTrue(XiaomiConnectionDiagnostics.isTracked(cap.type, cap.subtype));
            if (cap.mode == XiaomiConnectionDiagnostics.Mode.NOT_SENT) {
                notSent++;
            }
        }
        // DND sync, raise to wake and simple widgets are receive-only.
        Assert.assertEquals(3, notSent);
        Assert.assertTrue(keys.contains(XiaomiSystemService.COMMAND_TYPE + ":" + XiaomiSystemService.CMD_BATTERY));
        Assert.assertTrue(keys.contains(XiaomiSystemService.COMMAND_TYPE + ":" + XiaomiSystemService.CMD_MISC_SETTING_GET));
        // Vibration patterns: the existing screen already requests
        // them, so the answer (or its absence) is tracked too.
        Assert.assertTrue(keys.contains(XiaomiSystemService.COMMAND_TYPE
                + ":" + XiaomiSystemService.CMD_VIBRATION_PATTERNS_GET));
        // Unrelated traffic is not recorded.
        Assert.assertFalse(XiaomiConnectionDiagnostics.isTracked(7, 0));
        Assert.assertFalse(XiaomiConnectionDiagnostics.isTracked(18, 1));
        Assert.assertFalse(XiaomiConnectionDiagnostics.isTracked(8, 1));
    }

    @Test
    public void malformedLineIsDropped() {
        Assert.assertNull(XiaomiConnectionDiagnostics.Session.deserialize("not|a|session"));
        Assert.assertNull(XiaomiConnectionDiagnostics.Session.deserialize(""));
    }

    private static XiaomiConnectionDiagnostics.Session session(
            final long startMs, final long batteryMs, final String deviceTag) {
        final XiaomiConnectionDiagnostics.Session session =
                new XiaomiConnectionDiagnostics.Session();
        session.startMs = startMs;
        session.batteryMs = batteryMs;
        session.deviceTag = deviceTag;
        return session;
    }

    @Test
    public void reauthWithinWindowMergesIntoSameConnection() {
        // Observed split: a second authentication 5 s after the first,
        // with no disconnect in between, is one connection.
        final XiaomiConnectionDiagnostics.Session current = session(1_000_000L, -1, "abcd1234");
        Assert.assertTrue(XiaomiConnectionDiagnostics.shouldMergeReauth(current, 1_005_000L, "abcd1234"));
        Assert.assertTrue(XiaomiConnectionDiagnostics.shouldMergeReauth(
                current, 1_000_000L + XiaomiConnectionDiagnostics.REAUTH_MERGE_WINDOW_MS, "abcd1234"));
        Assert.assertFalse(XiaomiConnectionDiagnostics.shouldMergeReauth(
                current, 1_000_001L + XiaomiConnectionDiagnostics.REAUTH_MERGE_WINDOW_MS, "abcd1234"));
        Assert.assertFalse(XiaomiConnectionDiagnostics.shouldMergeReauth(null, 1_005_000L, "abcd1234"));
        Assert.assertFalse(XiaomiConnectionDiagnostics.shouldMergeReauth(current, 999_999L, "abcd1234"));
        // A different device authenticating in the window is not merged.
        Assert.assertFalse(XiaomiConnectionDiagnostics.shouldMergeReauth(
                current, 1_005_000L, "99999999"));
        // An empty tag (address unavailable) never merges, on either
        // side: it cannot prove both authentications are one device.
        final XiaomiConnectionDiagnostics.Session unknown = session(1_000_000L, -1, "");
        Assert.assertFalse(XiaomiConnectionDiagnostics.shouldMergeReauth(
                unknown, 1_005_000L, ""));
        Assert.assertFalse(XiaomiConnectionDiagnostics.shouldMergeReauth(
                unknown, 1_005_000L, "abcd1234"));
        Assert.assertFalse(XiaomiConnectionDiagnostics.shouldMergeReauth(
                current, 1_005_000L, ""));
    }

    @Test
    public void supersededIncompleteRecordIsExcludedFromVerdict() {
        // First record never got a battery and was replaced 5 s later;
        // it stays visible but must not count as a failed connection.
        final List<XiaomiConnectionDiagnostics.Session> all = Arrays.asList(
                session(1_000_000L, -1, "abcd1234"),
                session(1_005_000L, 600, "abcd1234"),
                session(2_000_000L, 9000, "abcd1234"),
                session(3_000_000L, 8000, "abcd1234"));
        Assert.assertTrue(XiaomiConnectionDiagnostics.isSuperseded(all, 0));
        Assert.assertFalse(XiaomiConnectionDiagnostics.isSuperseded(all, 1));
        Assert.assertEquals(3, XiaomiConnectionDiagnostics.verdictSessions(all).size());

        // An incomplete record that was not quickly replaced still counts.
        final List<XiaomiConnectionDiagnostics.Session> slow = Arrays.asList(
                session(1_000_000L, -1, "abcd1234"),
                session(1_000_000L + XiaomiConnectionDiagnostics.SUPERSEDED_WINDOW_MS + 1, 600, "abcd1234"));
        Assert.assertFalse(XiaomiConnectionDiagnostics.isSuperseded(slow, 0));
        Assert.assertEquals(2, XiaomiConnectionDiagnostics.verdictSessions(slow).size());

        // A different device connecting within the window does not
        // supersede this record, so a genuine failure stays visible
        // when this device is the latest one again.
        final List<XiaomiConnectionDiagnostics.Session> mixed = Arrays.asList(
                session(1_000_000L, -1, "abcd1234"),
                session(1_005_000L, 600, "99999999"),
                session(2_000_000L, 9000, "abcd1234"));
        Assert.assertFalse(XiaomiConnectionDiagnostics.isSuperseded(mixed, 0));
        Assert.assertEquals(2, XiaomiConnectionDiagnostics.verdictSessions(mixed).size());

        // An unknown device (empty tag) is not superseded either.
        final List<XiaomiConnectionDiagnostics.Session> unknownDevice = Arrays.asList(
                session(1_000_000L, -1, ""),
                session(1_005_000L, 600, ""));
        Assert.assertFalse(XiaomiConnectionDiagnostics.isSuperseded(unknownDevice, 0));
    }

    @Test
    public void verdictOnlyCountsLatestDevice() {
        final List<XiaomiConnectionDiagnostics.Session> all = Arrays.asList(
                session(1_000_000L, 600, "11111111"),
                session(2_000_000L, 600, "22222222"),
                session(3_000_000L, 600, "11111111"),
                session(4_000_000L, 600, "22222222"));
        final List<XiaomiConnectionDiagnostics.Session> verdict =
                XiaomiConnectionDiagnostics.verdictSessions(all);
        Assert.assertEquals(2, verdict.size());
        for (final XiaomiConnectionDiagnostics.Session s : verdict) {
            Assert.assertEquals("22222222", s.deviceTag);
        }
    }

    @Test
    public void deviceTagSeparatesWithoutStoringAddress() {
        final String tagA = XiaomiConnectionDiagnostics.deviceTagFor("salt", "AA:BB:CC:DD:EE:FF");
        final String tagB = XiaomiConnectionDiagnostics.deviceTagFor("salt", "11:22:33:44:55:66");
        Assert.assertEquals(8, tagA.length());
        Assert.assertNotEquals(tagA, tagB);
        Assert.assertEquals(tagA, XiaomiConnectionDiagnostics.deviceTagFor("salt", "AA:BB:CC:DD:EE:FF"));
        Assert.assertNotEquals(tagA, XiaomiConnectionDiagnostics.deviceTagFor("other-salt", "AA:BB:CC:DD:EE:FF"));
        Assert.assertEquals("", XiaomiConnectionDiagnostics.deviceTagFor("salt", null));
        Assert.assertEquals("", XiaomiConnectionDiagnostics.deviceTagFor("", "AA:BB:CC:DD:EE:FF"));
    }

    @Test
    public void newFieldsRoundTripAndOldLinesStillParse() {
        final XiaomiConnectionDiagnostics.Session session = session(1_000_000L, 600, "abcd1234");
        session.reauths = 1;
        session.workoutTypes = "1,2,3,100";
        final XiaomiConnectionDiagnostics.Session restored =
                XiaomiConnectionDiagnostics.Session.deserialize(session.serialize());
        Assert.assertNotNull(restored);
        Assert.assertEquals("abcd1234", restored.deviceTag);
        Assert.assertEquals(1, restored.reauths);
        Assert.assertEquals("1,2,3,100", restored.workoutTypes);

        // Lines written before these fields existed still parse.
        final XiaomiConnectionDiagnostics.Session old = XiaomiConnectionDiagnostics.Session
                .deserialize("1000000|600|2|0|3|auth|V2.2.111|M2351W1||2:1|2:1|0");
        Assert.assertNotNull(old);
        Assert.assertEquals("", old.deviceTag);
        Assert.assertEquals(0, old.reauths);
    }

    @Test
    public void worldClockCodesAreAllOrNothing() {
        Assert.assertEquals(Arrays.asList("C173", "C151"),
                XiaomiScheduleService.mapWorldClockCodes(
                        Arrays.asList("Europe/Lisbon", "Australia/Sydney")));
        // An unmapped timezone aborts the whole send instead of sending
        // a partial list that could replace the watch's clocks.
        Assert.assertNull(XiaomiScheduleService.mapWorldClockCodes(
                Arrays.asList("Europe/Lisbon", "America/Denver")));
        Assert.assertNull(XiaomiScheduleService.worldClockCodeFor("America/Denver"));
        // The abort note counts unmapped cities without naming them.
        Assert.assertEquals(0, XiaomiScheduleService.unmappedWorldClockCount(
                Arrays.asList("Europe/Lisbon", "Australia/Sydney")));
        Assert.assertEquals(2, XiaomiScheduleService.unmappedWorldClockCount(
                Arrays.asList("Europe/Lisbon", "America/Denver", "Europe/Madrid")));
        // Duplicated rows cannot send the same city twice.
        Assert.assertEquals(Arrays.asList("Asia/Tokyo", "Asia/Tehran"),
                XiaomiScheduleService.deduplicatedTimeZoneIds(
                        Arrays.asList("Asia/Tokyo", "Asia/Tehran", "Asia/Tokyo")));
    }

    @Test
    public void realtimeObservationIsTimestampedAndCleared() {
        XiaomiConnectionDiagnostics.clearRealtimeObservation();
        Assert.assertEquals("", XiaomiConnectionDiagnostics.realtimeObservation());
        XiaomiConnectionDiagnostics.onRealtimeObservation("packet #1");
        final String observed = XiaomiConnectionDiagnostics.realtimeObservation();
        Assert.assertTrue(observed.matches("Observed at \\d{2}:\\d{2}:\\d{2}: packet #1"));
        // Clearing records and disconnecting both drop the observation,
        // so a stale health value does not linger on the debug screen.
        XiaomiConnectionDiagnostics.clearRealtimeObservation();
        Assert.assertEquals("", XiaomiConnectionDiagnostics.realtimeObservation());
        XiaomiConnectionDiagnostics.onRealtimeObservation(null);
        Assert.assertEquals("", XiaomiConnectionDiagnostics.realtimeObservation());
    }

    @Test
    public void countersAndConditionRoundTrip() {
        final XiaomiConnectionDiagnostics.Session session = new XiaomiConnectionDiagnostics.Session();
        session.startMs = 1767000000000L;
        session.received = 40;
        session.valid = 35;
        session.processed = 33;
        session.unknown = 2;
        session.parseFailures = 1;
        session.condition = "SINGLE_3S";
        session.events = "+0ms auth success; +3000ms single probe sent";
        session.timings = "2:2+3100";
        session.unhandled = "8:99";
        final XiaomiConnectionDiagnostics.Session restored =
                XiaomiConnectionDiagnostics.Session.deserialize(session.serialize());
        Assert.assertNotNull(restored);
        Assert.assertEquals(40, restored.received);
        Assert.assertEquals(35, restored.valid);
        Assert.assertEquals(33, restored.processed);
        Assert.assertEquals(2, restored.unknown);
        Assert.assertEquals(1, restored.parseFailures);
        Assert.assertEquals("SINGLE_3S", restored.condition);
        Assert.assertTrue(restored.events.contains("single probe"));
        Assert.assertEquals("8:99", restored.unhandled);
    }

    @Test
    public void windowIsFailClosed() {
        Assert.assertEquals(1, XiaomiRobustnessPolicy.effectiveWindowLimit(-1, true, 128));
        Assert.assertEquals(1, XiaomiRobustnessPolicy.effectiveWindowLimit(0, true, 128));
        Assert.assertEquals(3, XiaomiRobustnessPolicy.effectiveWindowLimit(3, true, 128));
        Assert.assertEquals(128, XiaomiRobustnessPolicy.effectiveWindowLimit(999, true, 128));
        Assert.assertEquals(-1, XiaomiRobustnessPolicy.effectiveWindowLimit(3, false, 128));
    }

    @Test
    public void authGateAndAbsentStatus() {
        Assert.assertTrue(XiaomiRobustnessPolicy.allowedPreAuth(1));
        Assert.assertFalse(XiaomiRobustnessPolicy.allowedPreAuth(2));
        Assert.assertFalse(XiaomiRobustnessPolicy.authStatusIsFailure(false, 0));
        Assert.assertFalse(XiaomiRobustnessPolicy.authStatusIsFailure(true, 1));
        Assert.assertTrue(XiaomiRobustnessPolicy.authStatusIsFailure(true, 7));
        Assert.assertEquals("absent", XiaomiRobustnessPolicy.statusDisplay(false, -1));
        Assert.assertTrue(XiaomiRobustnessPolicy.capabilityStatusIsFailure(true, 2));
        Assert.assertFalse(XiaomiRobustnessPolicy.capabilityStatusIsFailure(false, 0));
    }

    @Test
    public void receiveSeqDedupAndGap() {
        final XiaomiRobustnessPolicy.ReceiveSeqTracker tracker =
                new XiaomiRobustnessPolicy.ReceiveSeqTracker();
        Assert.assertEquals(0, tracker.check(10));
        Assert.assertEquals(0, tracker.check(11));
        Assert.assertEquals(1, tracker.check(11));
        // An old sequence resent go-back-N style is a duplicate too,
        // not only an exact repeat of the previous frame.
        Assert.assertEquals(1, tracker.check(10));
        Assert.assertEquals(2, tracker.check(14));
        Assert.assertEquals(1, tracker.check(12));
        Assert.assertEquals(0, tracker.check(15));
        Assert.assertEquals(3, tracker.duplicates());
        Assert.assertEquals(1, tracker.gaps());
        tracker.reset();
        Assert.assertEquals(0, tracker.check(14));
        // Wrap-around: 254, 255, 0 in order; 255 again is old.
        tracker.reset();
        Assert.assertEquals(0, tracker.check(254));
        Assert.assertEquals(0, tracker.check(255));
        Assert.assertEquals(0, tracker.check(0));
        Assert.assertEquals(1, tracker.check(255));
        Assert.assertEquals(0, tracker.check(1));
    }

    @Test
    public void resendGateSuppressesDuplicates() {
        final XiaomiRobustnessPolicy.ResendGate gate = new XiaomiRobustnessPolicy.ResendGate();
        Assert.assertTrue(gate.tryBegin(5, 1000L, 1000L));
        Assert.assertFalse(gate.tryBegin(5, 1100L, 1000L));
        gate.finish(5);
        // The minimum interval applies after finish() too: a nack
        // burst right after a resend does not queue it again.
        Assert.assertFalse(gate.tryBegin(5, 1200L, 1000L));
        Assert.assertFalse(gate.tryBegin(6, 1500L, 1000L));
        Assert.assertTrue(gate.tryBegin(5, 2000L, 1000L));
    }

    @Test
    public void conditionsAreOneVariableFromBaseline() {
        final XiaomiRobustnessPolicy.Condition base = XiaomiRobustnessPolicy.Condition.BASELINE;
        Assert.assertEquals(base, XiaomiRobustnessPolicy.Condition.fromName("nonsense"));
        Assert.assertFalse(XiaomiRobustnessPolicy.Condition.NO_WINDOW.windowPacing);
        Assert.assertTrue(XiaomiRobustnessPolicy.Condition.NO_WINDOW.retries);
        Assert.assertFalse(XiaomiRobustnessPolicy.Condition.NO_RETRY.retries);
        Assert.assertTrue(XiaomiRobustnessPolicy.Condition.NO_RETRY.windowPacing);
        Assert.assertEquals(10_000L, XiaomiRobustnessPolicy.Condition.BURST_DELAY_10S.initDelayMs);
        // SINGLE_* differs from BASELINE only in probe + delayed
        // init; retries and window pacing match BASELINE.
        Assert.assertTrue(XiaomiRobustnessPolicy.Condition.SINGLE_1S.retries);
        Assert.assertTrue(XiaomiRobustnessPolicy.Condition.SINGLE_3S.retries);
        Assert.assertTrue(XiaomiRobustnessPolicy.Condition.SINGLE_5S.retries);
        Assert.assertTrue(XiaomiRobustnessPolicy.Condition.SINGLE_1S.windowPacing);
        Assert.assertEquals(1_000L, XiaomiRobustnessPolicy.Condition.SINGLE_1S.singleProbeMs);
        Assert.assertEquals(3_000L, XiaomiRobustnessPolicy.Condition.SINGLE_3S.singleProbeMs);
        Assert.assertEquals(5_000L, XiaomiRobustnessPolicy.Condition.SINGLE_5S.singleProbeMs);
    }

    @Test
    public void findingsNeedEvidence() {
        final XiaomiRobustnessPolicy.Evidence e = new XiaomiRobustnessPolicy.Evidence();
        e.capabilityRequests = 23;
        e.firstBurstResponses = 0;
        e.batteryMs = 9000;
        e.batteryAttempts = 2;
        e.txWindowWarnings = 0;
        e.received = 30;
        e.authStatusAbsent = true;
        final String joined = String.join("\n", XiaomiRobustnessPolicy.findings(e));
        Assert.assertTrue(joined.contains("initial-burst-unanswered: CONFIRMED"));
        Assert.assertTrue(joined.contains("single-resend-answered: CONFIRMED"));
        Assert.assertTrue(joined.contains("tx-window-overflow-is-cause: REFUTED"));
        Assert.assertTrue(joined.contains("receive-side-loss: REFUTED"));
        Assert.assertTrue(joined.contains("auth-status-absent-not-failure: CONFIRMED"));
        Assert.assertTrue(joined.contains("standing-data: UNDECIDED"));
    }

    @Test
    public void delayedAndPacedBurstSuccessIsNotUnanswered() {
        // First-burst window follows the condition: a burst that
        // starts at +10 s answers inside its window, a probe answer
        // before the delayed init does not count as first-burst.
        Assert.assertTrue(XiaomiRobustnessPolicy.isFirstBurst(
                XiaomiRobustnessPolicy.Condition.BASELINE, 1_500L));
        Assert.assertFalse(XiaomiRobustnessPolicy.isFirstBurst(
                XiaomiRobustnessPolicy.Condition.BASELINE, 2_500L));
        Assert.assertTrue(XiaomiRobustnessPolicy.isFirstBurst(
                XiaomiRobustnessPolicy.Condition.BURST_DELAY_10S, 10_500L));
        Assert.assertFalse(XiaomiRobustnessPolicy.isFirstBurst(
                XiaomiRobustnessPolicy.Condition.BURST_DELAY_10S, 500L));
        Assert.assertTrue(XiaomiRobustnessPolicy.isFirstBurst(
                XiaomiRobustnessPolicy.Condition.PACED_1000MS, 8_000L));
        Assert.assertTrue(XiaomiRobustnessPolicy.isFirstBurst(
                XiaomiRobustnessPolicy.Condition.PACED_250MS, 3_000L));
        Assert.assertFalse(XiaomiRobustnessPolicy.isFirstBurst(
                XiaomiRobustnessPolicy.Condition.SINGLE_3S, 3_100L));
        Assert.assertTrue(XiaomiRobustnessPolicy.isFirstBurst(
                XiaomiRobustnessPolicy.Condition.SINGLE_3S, 10_500L));

        // Even with a zero first-burst counter, a delayed/paced run
        // where capabilities answered must not read as CONFIRMED
        // unanswered, nor support the re-auth rescue reading.
        for (final String condition : new String[]{"BURST_DELAY_10S", "PACED_1000MS"}) {
            final XiaomiRobustnessPolicy.Evidence e = new XiaomiRobustnessPolicy.Evidence();
            e.condition = condition;
            e.capabilityRequests = 23;
            e.capabilityResponses = 23;
            e.firstBurstResponses = 0;
            e.reauths = 0;
            final String joined = String.join("\n", XiaomiRobustnessPolicy.findings(e));
            Assert.assertTrue(condition, joined.contains("initial-burst-unanswered: REFUTED"));
            Assert.assertFalse(condition, joined.contains("initial-burst-unanswered: CONFIRMED"));
            Assert.assertFalse(condition, joined.contains("reauth-rescue-hypothesis: SUPPORTED"));
            Assert.assertFalse(condition, joined.contains("tx-window-overflow-is-cause: REFUTED"));
        }
    }

    private static void resetDiagnostics() {
        XiaomiConnectionDiagnostics.resetForTest();
        XiaomiConnectionDiagnostics.clear();
        XiaomiConnectionDiagnostics.setCondition(
                XiaomiRobustnessPolicy.Condition.BASELINE);
    }

    @Test
    public void preAuthRecordingIsAdoptedOnAuthSuccess() {
        resetDiagnostics();
        XiaomiConnectionDiagnostics.onConnectionAttempt();
        // Pre-auth traffic: one dropped command, one held send, a
        // re-auth trigger, then the auth command itself.
        XiaomiConnectionDiagnostics.onReceived();
        XiaomiConnectionDiagnostics.onProcessed(
                XiaomiRobustnessPolicy.HandleResult.DROPPED_PRE_AUTH, 2, 1);
        XiaomiConnectionDiagnostics.onHeldPreAuthSend();
        XiaomiConnectionDiagnostics.event("reauth start encrypted-handshake");
        XiaomiConnectionDiagnostics.onReceived();
        XiaomiConnectionDiagnostics.onValid();
        XiaomiConnectionDiagnostics.onProcessed(
                XiaomiRobustnessPolicy.HandleResult.HANDLED, 1, 27);
        XiaomiConnectionDiagnostics.onAuthStatus(
                "subtype=27 status=absent authStatus=absent unknown1=absent");
        Assert.assertTrue(XiaomiConnectionDiagnostics.onConnected(null));
        final List<XiaomiConnectionDiagnostics.Session> sessions =
                XiaomiConnectionDiagnostics.sessions();
        Assert.assertEquals(1, sessions.size());
        final XiaomiConnectionDiagnostics.Session s = sessions.get(0);
        Assert.assertEquals(1, s.authCompleted);
        Assert.assertTrue(s.authMs >= s.startMs);
        Assert.assertEquals(2, s.received);
        Assert.assertEquals(1, s.valid);
        Assert.assertEquals(1, s.processed);
        Assert.assertTrue(s.processed <= s.valid && s.valid <= s.received);
        Assert.assertEquals(1, s.preAuthDropped);
        Assert.assertEquals(1, s.heldPreAuthSends);
        Assert.assertTrue(s.events.contains("reauth start"));
        XiaomiConnectionDiagnostics.onDisconnected();
    }

    @Test
    public void preAuthRecordIsStoredWhenAttemptEnds() {
        resetDiagnostics();
        XiaomiConnectionDiagnostics.onConnectionAttempt();
        XiaomiConnectionDiagnostics.onReceived();
        XiaomiConnectionDiagnostics.onParseFailure();
        XiaomiConnectionDiagnostics.onProcessed(
                XiaomiRobustnessPolicy.HandleResult.FAILED, -1, -1);
        XiaomiConnectionDiagnostics.event("link lost generation=1");
        XiaomiConnectionDiagnostics.onDisconnected();
        final List<XiaomiConnectionDiagnostics.Session> sessions =
                XiaomiConnectionDiagnostics.sessions();
        Assert.assertEquals(1, sessions.size());
        Assert.assertEquals(0, sessions.get(0).authCompleted);
        Assert.assertEquals(1, sessions.get(0).parseFailures);
        Assert.assertEquals(1, sessions.get(0).failed);
        Assert.assertTrue(sessions.get(0).events.contains("link lost"));
        // Shown in the report, excluded from the battery verdict.
        Assert.assertEquals(0, XiaomiConnectionDiagnostics.verdictSessions(sessions).size());
        Assert.assertTrue(XiaomiConnectionDiagnostics.report()
                .contains("authentication did not complete"));
    }

    @Test
    public void resendRotationDoesNotStarveTail() {
        // Window 3 of 7 frames: head always, tail rotates.
        Assert.assertArrayEquals(new int[]{0, 1, 2},
                XiaomiRobustnessPolicy.resendIndices(7, 3, 0));
        Assert.assertArrayEquals(new int[]{0, 3, 4},
                XiaomiRobustnessPolicy.resendIndices(7, 3, 1));
        Assert.assertArrayEquals(new int[]{0, 5, 6},
                XiaomiRobustnessPolicy.resendIndices(7, 3, 2));
        Assert.assertArrayEquals(new int[]{0},
                XiaomiRobustnessPolicy.resendIndices(7, 1, 5));
        Assert.assertArrayEquals(new int[]{0, 1, 2, 3},
                XiaomiRobustnessPolicy.resendIndices(4, -1, 0));
        Assert.assertEquals(0, XiaomiRobustnessPolicy.resendIndices(0, 3, 0).length);
    }

    @Test
    public void heldExpiryAndStrictAbsentStatus() {
        Assert.assertFalse(XiaomiRobustnessPolicy.heldSendExpired(1_000L, 1_000L
                + XiaomiRobustnessPolicy.HELD_SEND_TTL_MS));
        Assert.assertTrue(XiaomiRobustnessPolicy.heldSendExpired(1_000L, 1_001L
                + XiaomiRobustnessPolicy.HELD_SEND_TTL_MS));
        Assert.assertTrue(XiaomiRobustnessPolicy.authStatusAbsent(
                "subtype=27 status=absent authStatus=absent unknown1=true"));
        // unknown1 absent alone proves nothing about status fields.
        Assert.assertFalse(XiaomiRobustnessPolicy.authStatusAbsent(
                "subtype=27 status=0 authStatus=0 unknown1=absent"));
        Assert.assertFalse(XiaomiRobustnessPolicy.authStatusAbsent(
                "subtype=27 status=absent authStatus=1"));
        Assert.assertFalse(XiaomiRobustnessPolicy.authStatusAbsent(null));
    }

    @Test
    public void findingsEvidenceBoundaries() {
        // Unknown commands keep receive-side loss undecided.
        final XiaomiRobustnessPolicy.Evidence e = new XiaomiRobustnessPolicy.Evidence();
        e.received = 30;
        e.unknownCommands = 1;
        String joined = String.join("\n", XiaomiRobustnessPolicy.findings(e));
        Assert.assertTrue(joined.contains("receive-side-loss: UNDECIDED"));
        e.unknownCommands = 0;
        e.seqGaps = 1;
        joined = String.join("\n", XiaomiRobustnessPolicy.findings(e));
        Assert.assertTrue(joined.contains("receive-side-loss: UNDECIDED"));
        e.seqGaps = 0;
        e.preAuthDropped = 2;
        joined = String.join("\n", XiaomiRobustnessPolicy.findings(e));
        Assert.assertTrue(joined.contains("receive-side-loss: UNDECIDED"));

        // One standing file cannot refute; two can.
        final XiaomiRobustnessPolicy.Evidence st = new XiaomiRobustnessPolicy.Evidence();
        st.standingFilesChecked = 1;
        Assert.assertTrue(String.join("\n", XiaomiRobustnessPolicy.findings(st))
                .contains("standing-data: UNDECIDED"));
        st.standingFilesChecked = 2;
        Assert.assertTrue(String.join("\n", XiaomiRobustnessPolicy.findings(st))
                .contains("standing-data: REFUTED"));
        st.standingDataSeen = true;
        Assert.assertTrue(String.join("\n", XiaomiRobustnessPolicy.findings(st))
                .contains("standing-data: CONFIRMED"));

        // Window drops block the TX-window refutation.
        final XiaomiRobustnessPolicy.Evidence w = new XiaomiRobustnessPolicy.Evidence();
        w.capabilityRequests = 23;
        w.capabilityResponses = 2;
        w.firstBurstResponses = 0;
        w.windowDropped = 5;
        joined = String.join("\n", XiaomiRobustnessPolicy.findings(w));
        Assert.assertTrue(joined.contains("initial-burst-unanswered: CONFIRMED"));
        Assert.assertFalse(joined.contains("tx-window-overflow-is-cause: REFUTED"));
    }

    @Test
    public void eventAndTimingRepeatsKeepCounts() {
        String events = XiaomiConnectionDiagnostics.appendEvent("", 100L,
                "window full, packet dropped fail-closed 2:2");
        events = XiaomiConnectionDiagnostics.appendEvent(events, 250L,
                "window full, packet dropped fail-closed 2:2");
        events = XiaomiConnectionDiagnostics.appendEvent(events, 400L,
                "window full, packet dropped fail-closed 2:2");
        Assert.assertTrue(events.contains("(x3, last +400ms)"));
        Assert.assertTrue(events.startsWith("+100ms"));
        String timings = XiaomiConnectionDiagnostics.appendTiming("", 2, 2, 3100L);
        timings = XiaomiConnectionDiagnostics.appendTiming(timings, 2, 2, 5200L);
        timings = XiaomiConnectionDiagnostics.appendTiming(timings, 2, 1, 100L);
        Assert.assertTrue(timings.contains("2:2+3100..5200x2"));
        Assert.assertTrue(timings.contains("2:1+100"));
    }

    @Test
    public void conditionIsOneShotButAppliesDuringConnection() {
        resetDiagnostics();
        XiaomiConnectionDiagnostics.setCondition(
                XiaomiRobustnessPolicy.Condition.NO_WINDOW);
        XiaomiConnectionDiagnostics.onConnectionAttempt();
        Assert.assertTrue(XiaomiConnectionDiagnostics.onConnected(null));
        // Consumed: stored selection back to BASELINE for the next
        // connection, while this connection keeps NO_WINDOW.
        XiaomiConnectionDiagnostics.setCondition(
                XiaomiRobustnessPolicy.Condition.BASELINE);
        Assert.assertEquals(XiaomiRobustnessPolicy.Condition.BASELINE,
                XiaomiConnectionDiagnostics.condition());
        Assert.assertEquals(XiaomiRobustnessPolicy.Condition.NO_WINDOW,
                XiaomiConnectionDiagnostics.effectiveCondition());
        Assert.assertEquals("NO_WINDOW",
                XiaomiConnectionDiagnostics.sessions().get(0).condition);
        XiaomiConnectionDiagnostics.onDisconnected();
        Assert.assertEquals(XiaomiRobustnessPolicy.Condition.BASELINE,
                XiaomiConnectionDiagnostics.effectiveCondition());
    }

    @Test
    public void windowDroppedRecordedPerItem() {
        resetDiagnostics();
        XiaomiConnectionDiagnostics.onConnectionAttempt();
        XiaomiConnectionDiagnostics.onWindowDropped(2, 2);
        XiaomiConnectionDiagnostics.onWindowDropped(2, 2);
        XiaomiConnectionDiagnostics.onWindowDropped(17, 10);
        Assert.assertTrue(XiaomiConnectionDiagnostics.onConnected(null));
        final XiaomiConnectionDiagnostics.Session s =
                XiaomiConnectionDiagnostics.sessions().get(0);
        Assert.assertEquals(3, s.windowDropped);
        Assert.assertTrue(s.windowDroppedItems.contains("2:2x2"));
        Assert.assertTrue(s.windowDroppedItems.contains("17:10x1"));
        final String report = XiaomiConnectionDiagnostics.report();
        Assert.assertTrue(report.contains("dropped by send window"));
        Assert.assertTrue(report.contains("staggered re-request re-sends it"));
        // Round-trip keeps the new counters.
        final XiaomiConnectionDiagnostics.Session restored =
                XiaomiConnectionDiagnostics.Session.deserialize(s.serialize());
        Assert.assertNotNull(restored);
        Assert.assertEquals(3, restored.windowDropped);
        Assert.assertEquals(s.windowDroppedItems, restored.windowDroppedItems);
        Assert.assertEquals(s.authMs, restored.authMs);
        XiaomiConnectionDiagnostics.onDisconnected();
    }

    @Test
    public void repliesAllowedExperimentGate() {
        // Off by default, never during a call, never with a phone
        // number in the notification text.
        Assert.assertFalse(XiaomiRobustnessPolicy.repliesAllowedForAppNotification(
                false, false, "hello", "body", "app"));
        Assert.assertTrue(XiaomiRobustnessPolicy.repliesAllowedForAppNotification(
                true, false, "hello", "body", "app"));
        Assert.assertFalse(XiaomiRobustnessPolicy.repliesAllowedForAppNotification(
                true, true, "hello", "body", "app"));
        Assert.assertFalse(XiaomiRobustnessPolicy.repliesAllowedForAppNotification(
                true, false, "call 090-1234-5678", "body", "app"));
        Assert.assertFalse(XiaomiRobustnessPolicy.repliesAllowedForAppNotification(
                true, false, "hello", "+81 90 1234 5678", "app"));
        Assert.assertTrue(XiaomiRobustnessPolicy.looksLikePhoneNumber("090-1234-5678"));
        Assert.assertFalse(XiaomiRobustnessPolicy.looksLikePhoneNumber("jp.naver.line.android"));
        Assert.assertFalse(XiaomiRobustnessPolicy.looksLikePhoneNumber("12345"));
        Assert.assertFalse(XiaomiRobustnessPolicy.looksLikePhoneNumber(null));
        Assert.assertFalse(XiaomiRobustnessPolicy.containsPhoneNumber("meeting at 12:30"));
        // Every call phase blocks the experiment, outgoing and
        // answered included, not only an incoming call.
        Assert.assertFalse(XiaomiRobustnessPolicy.CallPhase.NONE
                .blocksRepliesExperiment());
        Assert.assertTrue(XiaomiRobustnessPolicy.CallPhase.INCOMING_RINGING
                .blocksRepliesExperiment());
        Assert.assertTrue(XiaomiRobustnessPolicy.CallPhase.OUTGOING
                .blocksRepliesExperiment());
        Assert.assertTrue(XiaomiRobustnessPolicy.CallPhase.ANSWERED
                .blocksRepliesExperiment());
        Assert.assertFalse(XiaomiRobustnessPolicy.repliesAllowedForAppNotification(
                true,
                XiaomiRobustnessPolicy.CallPhase.OUTGOING.blocksRepliesExperiment(),
                "hello", "body", "app"));
    }

    @Test
    public void cannedSmsReplyOnlyForMatchingIncomingCall() {
        final XiaomiRobustnessPolicy.CallPhase none =
                XiaomiRobustnessPolicy.CallPhase.NONE;
        final XiaomiRobustnessPolicy.CallPhase ringing =
                XiaomiRobustnessPolicy.CallPhase.INCOMING_RINGING;
        // Experiment on, no call in progress, phone-shaped
        // destination: no SMS path. This is the case that must
        // stay record-only however the destination is shaped.
        Assert.assertFalse(XiaomiRobustnessPolicy.canSendCannedSmsReply(
                none, "090-1234-5678", "090-1234-5678"));
        Assert.assertFalse(XiaomiRobustnessPolicy.canSendCannedSmsReply(
                none, "09012345678", null));
        // Stage 2 guard: while the isCall test notification is
        // outstanding, even a ringing call with a matching
        // destination sends nothing.
        Assert.assertFalse(XiaomiRobustnessPolicy.canSendCannedSmsReply(
                ringing, "090-1234-5678", "090-1234-5678", true));
        Assert.assertTrue(XiaomiRobustnessPolicy.canSendCannedSmsReply(
                ringing, "090-1234-5678", "090-1234-5678", false));
        // Outgoing and answered calls never send either.
        Assert.assertFalse(XiaomiRobustnessPolicy.canSendCannedSmsReply(
                XiaomiRobustnessPolicy.CallPhase.OUTGOING,
                "090-1234-5678", "090-1234-5678"));
        Assert.assertFalse(XiaomiRobustnessPolicy.canSendCannedSmsReply(
                XiaomiRobustnessPolicy.CallPhase.ANSWERED,
                "090-1234-5678", "090-1234-5678"));
        // Ringing incoming call with a matching destination is
        // the only sending path; formatting and a trunk /
        // country-code difference still match.
        Assert.assertTrue(XiaomiRobustnessPolicy.canSendCannedSmsReply(
                ringing, "09012345678", "090-1234-5678"));
        Assert.assertTrue(XiaomiRobustnessPolicy.canSendCannedSmsReply(
                ringing, "+81 90 1234 5678", "090-1234-5678"));
        // A destination that does not match the ringing call,
        // an unknown ringing number, and a non-phone destination
        // are all record-only.
        Assert.assertFalse(XiaomiRobustnessPolicy.canSendCannedSmsReply(
                ringing, "080-9999-0000", "090-1234-5678"));
        Assert.assertFalse(XiaomiRobustnessPolicy.canSendCannedSmsReply(
                ringing, "090-1234-5678", null));
        Assert.assertFalse(XiaomiRobustnessPolicy.canSendCannedSmsReply(
                ringing, "090-1234-5678", "?"));
        Assert.assertFalse(XiaomiRobustnessPolicy.canSendCannedSmsReply(
                ringing, "jp.naver.line.android", "090-1234-5678"));
        Assert.assertFalse(XiaomiRobustnessPolicy.canSendCannedSmsReply(
                ringing, null, "090-1234-5678"));
        Assert.assertFalse(XiaomiRobustnessPolicy.phoneNumbersMatch(
                "12345678", "9012345678"));
    }

    @Test
    public void repliesAllowedTestIsOneConnectionOnly() {
        resetDiagnostics();
        // Armed while disconnected: shows on, but is not active
        // for a connection until that connection authenticates.
        XiaomiConnectionDiagnostics.setRepliesAllowedTest(true);
        Assert.assertTrue(XiaomiConnectionDiagnostics.repliesAllowedTest());
        Assert.assertFalse(
                XiaomiConnectionDiagnostics.repliesAllowedTestForCurrentConnection());
        XiaomiConnectionDiagnostics.onConnectionAttempt();
        Assert.assertTrue(XiaomiConnectionDiagnostics.onConnected("AA:BB:CC:DD:EE:FF"));
        Assert.assertTrue(
                XiaomiConnectionDiagnostics.repliesAllowedTestForCurrentConnection());
        // Re-authentication in the same connection keeps it.
        Assert.assertFalse(XiaomiConnectionDiagnostics.onConnected("AA:BB:CC:DD:EE:FF"));
        Assert.assertTrue(
                XiaomiConnectionDiagnostics.repliesAllowedTestForCurrentConnection());
        // It ends with the connection and does not carry into
        // the next one.
        XiaomiConnectionDiagnostics.onDisconnected();
        Assert.assertFalse(XiaomiConnectionDiagnostics.repliesAllowedTest());
        XiaomiConnectionDiagnostics.onConnectionAttempt();
        Assert.assertTrue(XiaomiConnectionDiagnostics.onConnected(null));
        Assert.assertFalse(
                XiaomiConnectionDiagnostics.repliesAllowedTestForCurrentConnection());
        // Switched on during a connection: applies to this
        // connection only, then turns itself off.
        XiaomiConnectionDiagnostics.setRepliesAllowedTest(true);
        Assert.assertTrue(
                XiaomiConnectionDiagnostics.repliesAllowedTestForCurrentConnection());
        XiaomiConnectionDiagnostics.onDisconnected();
        Assert.assertFalse(XiaomiConnectionDiagnostics.repliesAllowedTest());
        // An attempt that ends before authentication also
        // consumes the arming instead of leaving it on.
        XiaomiConnectionDiagnostics.setRepliesAllowedTest(true);
        XiaomiConnectionDiagnostics.onConnectionAttempt();
        XiaomiConnectionDiagnostics.onDisconnected();
        Assert.assertFalse(XiaomiConnectionDiagnostics.repliesAllowedTest());
    }

    @Test
    public void manualRecordShapesAndStorage() {
        Assert.assertTrue(XiaomiRobustnessPolicy.validManualBloodPressure("120/80"));
        Assert.assertFalse(XiaomiRobustnessPolicy.validManualBloodPressure("80/120"));
        Assert.assertFalse(XiaomiRobustnessPolicy.validManualBloodPressure("120-80"));
        Assert.assertTrue(XiaomiRobustnessPolicy.validManualDate("2026-12-28"));
        Assert.assertFalse(XiaomiRobustnessPolicy.validManualDate("2026-13-40"));
        Assert.assertTrue(XiaomiRobustnessPolicy.validManualTravelMinutes("45"));
        Assert.assertFalse(XiaomiRobustnessPolicy.validManualTravelMinutes("1441"));
        // Cycle elapsed days: arithmetic only, future rejected.
        Assert.assertEquals(7, XiaomiRobustnessPolicy.cycleElapsedDays(
                "2026-12-22", "2026-12-29"));
        Assert.assertEquals(0, XiaomiRobustnessPolicy.cycleElapsedDays(
                "2026-12-29", "2026-12-29"));
        Assert.assertEquals(-1, XiaomiRobustnessPolicy.cycleElapsedDays(
                "2026-12-30", "2026-12-29"));
        Assert.assertEquals(-1, XiaomiRobustnessPolicy.cycleElapsedDays(
                "2026-13-40", "2026-12-29"));
        Assert.assertEquals("45 min (0:45)",
                XiaomiRobustnessPolicy.travelMinutesDisplay("45"));
        Assert.assertEquals("90 min (1:30)",
                XiaomiRobustnessPolicy.travelMinutesDisplay("90"));
        Assert.assertEquals("", XiaomiRobustnessPolicy.travelMinutesDisplay("1441"));
        Assert.assertTrue(XiaomiRobustnessPolicy.validManualWorkoutMemo("run"));
        Assert.assertFalse(XiaomiRobustnessPolicy.validManualWorkoutMemo("a\nb"));
        Assert.assertEquals("count=4 distinct=3 duplicates=1",
                XiaomiRobustnessPolicy.workoutTypesSummary("1,2,3,2"));
        Assert.assertEquals("count=0 distinct=0 duplicates=0",
                XiaomiRobustnessPolicy.workoutTypesSummary(""));
        Assert.assertEquals("count=2 distinct=2 duplicates=0 nonNumeric=1",
                XiaomiRobustnessPolicy.workoutTypesSummary("1,x"));
        Assert.assertEquals(3, XiaomiRobustnessPolicy.standingHours(0b10101));
        Assert.assertEquals(0, XiaomiRobustnessPolicy.standingHours(0));

        resetDiagnostics();
        Assert.assertFalse(XiaomiConnectionDiagnostics.repliesAllowedTest());
        XiaomiConnectionDiagnostics.setRepliesAllowedTest(true);
        Assert.assertTrue(XiaomiConnectionDiagnostics.repliesAllowedTest());
        XiaomiConnectionDiagnostics.setManualRecord(
                XiaomiConnectionDiagnostics.MANUAL_BLOOD_PRESSURE, "120/80");
        Assert.assertEquals("120/80", XiaomiConnectionDiagnostics.manualRecord(
                XiaomiConnectionDiagnostics.MANUAL_BLOOD_PRESSURE));
        // Manual values are screen-only: never in the shared report.
        Assert.assertFalse(XiaomiConnectionDiagnostics.report().contains("120/80"));
        Assert.assertTrue(XiaomiConnectionDiagnostics.manualRecordsDisplay()
                .contains("120/80"));
        // Clearing records deletes manual records too.
        XiaomiConnectionDiagnostics.clear();
        Assert.assertEquals("", XiaomiConnectionDiagnostics.manualRecord(
                XiaomiConnectionDiagnostics.MANUAL_BLOOD_PRESSURE));
        XiaomiConnectionDiagnostics.setRepliesAllowedTest(false);
    }

    @Test
    public void featAppearanceRecorded() {
        resetDiagnostics();
        XiaomiConnectionDiagnostics.onConnectionAttempt();
        XiaomiConnectionDiagnostics.onFeatAppeared("feat_display_items");
        XiaomiConnectionDiagnostics.onFeatAppeared("feat_display_items");
        XiaomiConnectionDiagnostics.onFeatAppeared("feat_widgets");
        Assert.assertTrue(XiaomiConnectionDiagnostics.onConnected(null));
        final XiaomiConnectionDiagnostics.Session s =
                XiaomiConnectionDiagnostics.sessions().get(0);
        Assert.assertEquals("feat_display_items,feat_widgets", s.featKeys);
        Assert.assertTrue(XiaomiConnectionDiagnostics.report()
                .contains("feat keys appeared: feat_display_items,feat_widgets"));
        final XiaomiConnectionDiagnostics.Session restored =
                XiaomiConnectionDiagnostics.Session.deserialize(s.serialize());
        Assert.assertNotNull(restored);
        Assert.assertEquals(s.featKeys, restored.featKeys);
        XiaomiConnectionDiagnostics.onDisconnected();
    }

    @Test
    public void badPayloadBreakdownAndItemsRecorded() {
        final XiaomiConnectionDiagnostics.Session s = new XiaomiConnectionDiagnostics.Session();
        s.startMs = 1767000000000L;
        s.emptyResponseDropped = 2;
        s.missingRequiredDropped = 3;
        s.noSubtypeDropped = 1;
        s.badPayloadDropped = 6;
        s.badPayloadItems = "2:1x2,8:8x3,17:-1x1";
        s.watchedUnknown = "17:2x1,12:9x2";
        final XiaomiConnectionDiagnostics.Session back =
                XiaomiConnectionDiagnostics.Session.deserialize(s.serialize());
        Assert.assertNotNull(back);
        Assert.assertEquals(2, back.emptyResponseDropped);
        Assert.assertEquals(3, back.missingRequiredDropped);
        Assert.assertEquals(1, back.noSubtypeDropped);
        Assert.assertEquals(s.badPayloadItems, back.badPayloadItems);
        Assert.assertEquals(s.watchedUnknown, back.watchedUnknown);
        Assert.assertEquals("2:1x1", XiaomiConnectionDiagnostics.appendCountedKey("", 2, 1));
        Assert.assertEquals("2:1x2", XiaomiConnectionDiagnostics.appendCountedKey("2:1x1", 2, 1));
        Assert.assertEquals("2:1x1,8:29x1",
                XiaomiConnectionDiagnostics.appendCountedKey("2:1x1", 8, 29));
    }

    @Test
    public void watchedUnknownSetIsExact() {
        final int[][] watched = {{17, 2}, {17, 3}, {17, 4}, {17, 5},
                {17, 11}, {17, 13}, {17, 17}, {17, 18},
                {7, 3}, {7, 4}, {2, 25}, {2, 27}, {2, 34}, {2, 47}, {2, 59},
                {20, 4}, {20, 7}, {20, 8},
                {12, 0}, {12, 99}};
        for (final int[] pair : watched) {
            Assert.assertTrue(pair[0] + ":" + pair[1],
                    XiaomiRobustnessPolicy.isWatchedUnknown(pair[0], pair[1]));
        }
        // Handled schedule subtypes (alarms get/create 0/1, sleep
        // mode get/set 8/9, world clocks get 10, reminders
        // get/create 14/15) stay unwatched: only the unhandled
        // schedule subtypes are recorded here.
        final int[][] notWatched = {{17, 0}, {17, 1}, {17, 6}, {17, 7},
                {17, 8}, {17, 9}, {17, 10}, {17, 12}, {17, 14}, {17, 15},
                {17, 16}, {7, 6}, {2, 1}, {2, 14}, {2, 23}, {2, 24}, {2, 28},
                {20, 0}, {8, 29}};
        for (final int[] pair : notWatched) {
            Assert.assertFalse(pair[0] + ":" + pair[1],
                    XiaomiRobustnessPolicy.isWatchedUnknown(pair[0], pair[1]));
        }
    }

    @Test
    public void unsent3EvidenceSeqBoundAndRoundTrip() {
        // Sequence numbers and times are kept in order, repeats
        // included; the bound keeps the newest entries.
        String evidence = "";
        for (int i = 0; i < 25; i++) {
            evidence = XiaomiConnectionDiagnostics.appendUnsent3(
                    evidence, 1000L + i, "2:24 mode=1 start=7:30 end=22:00 bytes=9");
        }
        final String[] entries = evidence.split(";");
        Assert.assertEquals(XiaomiConnectionDiagnostics.UNSENT3_MAX_ENTRIES,
                entries.length);
        Assert.assertTrue(entries[0].startsWith("6+1005 "));
        Assert.assertTrue(entries[entries.length - 1].startsWith("25+1024 "));
        // Merging (pre-auth absorb) keeps order and the bound.
        final String merged = XiaomiConnectionDiagnostics.mergeUnsent3(
                "1+100 marker sdk=35", evidence);
        Assert.assertEquals(XiaomiConnectionDiagnostics.UNSENT3_MAX_ENTRIES,
                merged.split(";").length);
        Assert.assertTrue(merged.endsWith(entries[entries.length - 1]));
        Assert.assertEquals(evidence,
                XiaomiConnectionDiagnostics.mergeUnsent3(evidence, ""));
        Assert.assertEquals(evidence,
                XiaomiConnectionDiagnostics.mergeUnsent3("", evidence));
        // Even a single over-long side is trimmed to the bound.
        final StringBuilder many = new StringBuilder();
        for (int i = 1; i <= 25; i++) {
            if (i > 1) many.append(';');
            many.append(i).append('+').append(i).append(" 2:28 count=1");
        }
        Assert.assertEquals(XiaomiConnectionDiagnostics.UNSENT3_MAX_ENTRIES,
                XiaomiConnectionDiagnostics.mergeUnsent3("", many.toString())
                        .split(";").length);

        // Recorded through the session, shown in the report and
        // kept across serialize/deserialize; older records
        // without the appended fields read as empty.
        resetDiagnostics();
        XiaomiConnectionDiagnostics.onConnectionAttempt();
        Assert.assertTrue(XiaomiConnectionDiagnostics.onConnected(null));
        XiaomiConnectionDiagnostics.onUnsent3Evidence(24,
                "mode=1 start=7:30 end=22:00 bytes=9", 123456L);
        XiaomiConnectionDiagnostics.onUnsent3Evidence(28,
                "count=2 unk2=41 unk3=3 items=1:1:0:4/2:0:0:4 bytes=14", 123999L);
        XiaomiConnectionDiagnostics.onLayoutSummary(
                "displayItems count=12 disabled=2 inMore=3 settings=1 bytes=200 codes=a:1:0:1");
        XiaomiConnectionDiagnostics.onLayoutSummary(
                "widgetScreens count=2 isFullList=1 caps=absent bytes=50 screens=1:256:2");
        XiaomiConnectionDiagnostics.onLayoutSummary(
                "displayItems count=13 disabled=2 inMore=3 settings=1 bytes=210 codes=a:1:0:1");
        final XiaomiConnectionDiagnostics.Session s =
                XiaomiConnectionDiagnostics.sessions().get(0);
        Assert.assertTrue(s.unsent3Evidence.contains("1+123456 2:24 mode=1"));
        Assert.assertTrue(s.unsent3Evidence.contains("2+123999 2:28 count=2"));
        // Both layout segments stay side by side; only the
        // display-items segment was overwritten.
        Assert.assertTrue(s.layoutSummary.contains("displayItems count=13"));
        Assert.assertTrue(s.layoutSummary.contains("widgetScreens count=2"));
        Assert.assertFalse(s.layoutSummary.contains("displayItems count=12"));
        final String report = XiaomiConnectionDiagnostics.report();
        Assert.assertTrue(report.contains("unsent3 evidence"));
        Assert.assertTrue(report.contains("2:24 mode=1"));
        Assert.assertTrue(report.contains("unsent3 neighbours watched"));
        Assert.assertTrue(report.contains("layout summary (latest only)"));
        final XiaomiConnectionDiagnostics.Session restored =
                XiaomiConnectionDiagnostics.Session.deserialize(s.serialize());
        Assert.assertNotNull(restored);
        Assert.assertEquals(s.unsent3Evidence, restored.unsent3Evidence);
        Assert.assertEquals(s.layoutSummary, restored.layoutSummary);
        final XiaomiConnectionDiagnostics.Session old =
                XiaomiConnectionDiagnostics.Session.deserialize(
                        "1000000|600|2|0|3|auth|V2.2.111|M2351W1||2:1|2:1|0");
        Assert.assertNotNull(old);
        Assert.assertEquals("", old.unsent3Evidence);
        Assert.assertEquals("", old.layoutSummary);
        XiaomiConnectionDiagnostics.onDisconnected();
    }

    @Test
    public void breathingGateSpo2ScreenAndMd5Verdict() {
        Assert.assertFalse(XiaomiRobustnessPolicy.breathingScoreSupported(false, 1));
        Assert.assertFalse(XiaomiRobustnessPolicy.breathingScoreSupported(true, 0));
        Assert.assertTrue(XiaomiRobustnessPolicy.breathingScoreSupported(true, 1));
        Assert.assertTrue(XiaomiRobustnessPolicy.breathingScoreSupported(true, 2));

        Assert.assertEquals(XiaomiRobustnessPolicy.HR_SCREEN_STRESS_SPO2,
                XiaomiRobustnessPolicy.heartRateScreenChoice(true, true));
        Assert.assertEquals(XiaomiRobustnessPolicy.HR_SCREEN_SPO2,
                XiaomiRobustnessPolicy.heartRateScreenChoice(false, true));
        Assert.assertEquals(XiaomiRobustnessPolicy.HR_SCREEN_STRESS,
                XiaomiRobustnessPolicy.heartRateScreenChoice(true, false));
        Assert.assertEquals(XiaomiRobustnessPolicy.HR_SCREEN_BASE,
                XiaomiRobustnessPolicy.heartRateScreenChoice(false, false));

        Assert.assertEquals("match", XiaomiRobustnessPolicy.md5Verdict(
                new byte[]{1, 2, 3}, new byte[]{1, 2, 3}));
        Assert.assertEquals("mismatch", XiaomiRobustnessPolicy.md5Verdict(
                new byte[]{1, 2, 3}, new byte[]{1, 2, 4}));
        Assert.assertEquals("mismatch", XiaomiRobustnessPolicy.md5Verdict(
                new byte[]{1, 2}, new byte[]{1, 2, 3}));
        Assert.assertEquals("absent", XiaomiRobustnessPolicy.md5Verdict(
                new byte[]{1}, null));
        Assert.assertEquals("no-upload", XiaomiRobustnessPolicy.md5Verdict(
                null, new byte[]{1}));
    }

    @Test
    public void notesKeepNewestAndDedupeExactEntries() {
        Assert.assertEquals("a=1", XiaomiConnectionDiagnostics.appendNote("", "a=1"));
        // Exact duplicate is dropped; an entry merely extending an
        // earlier one is not.
        Assert.assertEquals("a=1", XiaomiConnectionDiagnostics.appendNote("a=1", "a=1"));
        Assert.assertEquals("a=1; a=12",
                XiaomiConnectionDiagnostics.appendNote("a=1", "a=12"));
        // When full, oldest whole entries go and the newest stays.
        String notes = "";
        for (int i = 0; i < 200; i++) {
            notes = XiaomiConnectionDiagnostics.appendNote(notes, "entry" + i + "=value");
        }
        Assert.assertTrue(notes.length() <= XiaomiConnectionDiagnostics.NOTES_MAX_LENGTH);
        Assert.assertTrue(notes.contains("entry199=value"));
        Assert.assertFalse(notes.contains("entry0=value"));
        // A single oversized entry is bounded, keeping its tail.
        final StringBuilder big = new StringBuilder();
        for (int i = 0; i < 2000; i++) big.append('x');
        big.append("TAIL");
        final String bounded = XiaomiConnectionDiagnostics.appendNote("", big.toString());
        Assert.assertEquals(XiaomiConnectionDiagnostics.NOTES_MAX_LENGTH, bounded.length());
        Assert.assertTrue(bounded.endsWith("TAIL"));
    }

    @Test
    public void countedKeyOverflowIsRecordedNotSilent() {
        String items = "";
        for (int i = 0; i < 200; i++) {
            items = XiaomiConnectionDiagnostics.appendCountedKey(items, 12, i);
        }
        Assert.assertTrue(items.contains("+overflowx"));
        // Existing keys still count up after the list is full.
        final String bumped = XiaomiConnectionDiagnostics.appendCountedKey(items, 12, 0);
        Assert.assertTrue(bumped.startsWith("12:0x2,"));
    }

    @Test
    public void receivedWorldClockCodesResolveOrStayByCode() {
        Assert.assertEquals("Australia/Sydney",
                XiaomiScheduleService.timeZoneForWorldClockCode("C151"));
        Assert.assertEquals("Europe/Lisbon",
                XiaomiScheduleService.timeZoneForWorldClockCode("C173"));
        // C325 evidenced on device as Wellington (Pacific/Auckland).
        Assert.assertEquals("Pacific/Auckland",
                XiaomiScheduleService.timeZoneForWorldClockCode("C325"));
        Assert.assertEquals("C325",
                XiaomiScheduleService.worldClockCodeFor("Pacific/Auckland"));
        // Unmapped codes are never assigned a guessed city: they are
        // stored by code so they show on screen and abort any send.
        Assert.assertNull(XiaomiScheduleService.timeZoneForWorldClockCode("C999"));
        Assert.assertEquals("C999",
                XiaomiScheduleService.storedTimeZoneIdForWorldClockCode("C999"));
        Assert.assertEquals("Australia/Sydney",
                XiaomiScheduleService.storedTimeZoneIdForWorldClockCode("C151"));
        Assert.assertNull(XiaomiScheduleService.mapWorldClockCodes(
                Arrays.asList("Australia/Sydney", "C999")));
    }

    @Test
    public void worldClockCodesFromDeviceShare20261229() {
        // One diagnostics share reported these 20 codes in this order,
        // with the city order confirmed on the watch. The previously
        // evidenced anchors match: C151 Sydney (18th), C325
        // Wellington (20th).
        final String[][] expected = {
                {"C67", "America/Los_Angeles"},
                {"C40", "America/Chicago"},
                {"C174", "Europe/London"},
                {"C128", "Asia/Yangon"},
                {"C266", "Africa/Johannesburg"},
                {"C182", "Europe/Paris"},
                {"C268", "America/Sao_Paulo"},
                {"C7", "Africa/Cairo"},
                {"C110", "Asia/Dubai"},
                {"C180", "Europe/Moscow"},
                {"C314", "Asia/Kolkata"},
                {"C267", "Asia/Karachi"},
                {"C105", "Asia/Bangkok"},
                {"C132", "Asia/Singapore"},
                {"C114", "Asia/Hong_Kong"},
                {"C252", "Asia/Shanghai"},
                {"C130", "Asia/Seoul"},
                {"C151", "Australia/Sydney"},
                {"C136", "Asia/Tokyo"},
                {"C325", "Pacific/Auckland"},
        };
        for (final String[] pair : expected) {
            Assert.assertEquals(pair[1],
                    XiaomiScheduleService.timeZoneForWorldClockCode(pair[0]));
            Assert.assertEquals(pair[0],
                    XiaomiScheduleService.worldClockCodeFor(pair[1]));
            Assert.assertEquals(pair[1],
                    XiaomiScheduleService.storedTimeZoneIdForWorldClockCode(pair[0]));
        }
    }

    @Test
    public void worldClockCodesFromDeviceFourCities20261229() {
        // The watch then held four cities, confirmed in this order
        // as Tehran, Athens, Honolulu and New York, reporting
        // C134, C305, C205, C77 in that order.
        final String[][] expected = {
                {"C134", "Asia/Tehran", "Tehran"},
                {"C305", "Europe/Athens", "Athens"},
                {"C205", "Pacific/Honolulu", "Honolulu"},
                {"C77", "America/New_York", "New York"},
        };
        for (final String[] row : expected) {
            Assert.assertEquals(row[1],
                    XiaomiScheduleService.timeZoneForWorldClockCode(row[0]));
            Assert.assertEquals(row[0],
                    XiaomiScheduleService.worldClockCodeFor(row[1]));
            Assert.assertEquals(row[2],
                    XiaomiScheduleService.worldClockLabelForCode(row[0]));
        }
        // Still not evidenced: never guessed.
        Assert.assertNull(XiaomiScheduleService.worldClockCodeFor("America/Denver"));
        Assert.assertNull(XiaomiScheduleService.worldClockCodeFor("Europe/Madrid"));
    }

    @Test
    public void worldClockLabelsUseWatchCityNames() {
        // The watch's city name, not the timezone's city part.
        Assert.assertEquals("Cape Town",
                XiaomiScheduleService.worldClockLabelForCode("C266"));
        Assert.assertEquals("Rio de Janeiro",
                XiaomiScheduleService.worldClockLabelForCode("C268"));
        Assert.assertEquals("New Delhi",
                XiaomiScheduleService.worldClockLabelForCode("C314"));
        Assert.assertEquals("Islamabad",
                XiaomiScheduleService.worldClockLabelForCode("C267"));
        Assert.assertEquals("Beijing",
                XiaomiScheduleService.worldClockLabelForCode("C252"));
        Assert.assertEquals("Wellington",
                XiaomiScheduleService.worldClockLabelForCode("C325"));
        Assert.assertEquals("Los Angeles",
                XiaomiScheduleService.worldClockLabelForCode("C67"));
        // Unmapped codes stay by code: no guessed city.
        Assert.assertEquals("C999",
                XiaomiScheduleService.worldClockLabelForCode("C999"));
        Assert.assertEquals("CAP",
                XiaomiScheduleService.worldClockShortCode("Cape Town"));
        Assert.assertEquals("RIO",
                XiaomiScheduleService.worldClockShortCode("Rio de Janeiro"));
    }

    @Test
    public void relabelOnlyAutoGeneratedSyncRows() {
        // Auto-generated label (timezone city part): relabel.
        Assert.assertEquals("Cape Town",
                XiaomiScheduleService.relabeledWorldClockLabel(
                        "xiaomi_wc_C266", "Africa/Johannesburg", "Johannesburg"));
        Assert.assertEquals("Rio de Janeiro",
                XiaomiScheduleService.relabeledWorldClockLabel(
                        "xiaomi_wc_C268", "America/Sao_Paulo", "Sao_Paulo"));
        Assert.assertEquals("New York",
                XiaomiScheduleService.relabeledWorldClockLabel(
                        "xiaomi_wc_C77", "C77", "C77"));
        // Already the watch name: nothing to do.
        Assert.assertNull(XiaomiScheduleService.relabeledWorldClockLabel(
                "xiaomi_wc_C266", "Africa/Johannesburg", "Cape Town"));
        // User-edited label: leave alone.
        Assert.assertNull(XiaomiScheduleService.relabeledWorldClockLabel(
                "xiaomi_wc_C266", "Africa/Johannesburg", "Home town"));
        // User-created row: leave alone.
        Assert.assertNull(XiaomiScheduleService.relabeledWorldClockLabel(
                "123e4567-e89b-12d3-a456-426614174000",
                "Africa/Johannesburg", "Johannesburg"));
        // Timezone changed away from the code's timezone: leave alone.
        Assert.assertNull(XiaomiScheduleService.relabeledWorldClockLabel(
                "xiaomi_wc_C266", "Europe/Paris", "Johannesburg"));
    }

    @Test
    public void staleSyncRowsDeletedOnlyUnderTrustworthyReport() {
        final java.util.List<String> fourCities =
                Arrays.asList("C134", "C305", "C205", "C77");
        Assert.assertTrue(
                XiaomiScheduleService.isTrustworthyWorldClockReport(fourCities));
        // Sync-owned row for a city the watch no longer reports: stale.
        Assert.assertTrue(XiaomiScheduleService.isStaleSyncedWorldClockRow(
                "xiaomi_wc_C136", fourCities));
        Assert.assertTrue(XiaomiScheduleService.isStaleSyncedWorldClockRow(
                "xiaomi_wc_C173", fourCities));
        // Reported city: kept.
        Assert.assertFalse(XiaomiScheduleService.isStaleSyncedWorldClockRow(
                "xiaomi_wc_C134", fourCities));
        // User-created row: never deleted by the receive sync.
        Assert.assertFalse(XiaomiScheduleService.isStaleSyncedWorldClockRow(
                "123e4567-e89b-12d3-a456-426614174000", fourCities));
        Assert.assertFalse(XiaomiScheduleService.isStaleSyncedWorldClockRow(
                null, fourCities));
        // Untrustworthy reports delete nothing: empty, oversized,
        // duplicated, malformed.
        Assert.assertFalse(XiaomiScheduleService.isStaleSyncedWorldClockRow(
                "xiaomi_wc_C136", Arrays.<String>asList()));
        final java.util.List<String> oversized = new java.util.ArrayList<>();
        for (int i = 0; i < XiaomiScheduleService.WORLD_CLOCK_MAX + 1; i++) {
            oversized.add("C" + i);
        }
        Assert.assertFalse(
                XiaomiScheduleService.isTrustworthyWorldClockReport(oversized));
        Assert.assertFalse(XiaomiScheduleService.isStaleSyncedWorldClockRow(
                "xiaomi_wc_C999", oversized));
        Assert.assertFalse(XiaomiScheduleService.isTrustworthyWorldClockReport(
                Arrays.asList("C134", "C134")));
        Assert.assertFalse(XiaomiScheduleService.isTrustworthyWorldClockReport(
                Arrays.asList("C134", "Tokyo")));
        Assert.assertFalse(XiaomiScheduleService.isTrustworthyWorldClockReport(
                Arrays.asList("C134", null)));
        Assert.assertFalse(XiaomiScheduleService.isTrustworthyWorldClockReport(null));
    }

    @Test
    public void syncedWorldClockIdsKeepWatchOrder() {
        // Watch order Tehran, Athens, Honolulu, New York. The
        // screen reads rows ordered by world clock id, so the ids
        // must sort in watch order, not code-number order
        // (C134, C205, C305, C77 put Honolulu before Athens).
        final java.util.List<String> fourCities =
                Arrays.asList("C134", "C305", "C205", "C77");
        final java.util.List<String> ids = new java.util.ArrayList<>();
        for (int i = 0; i < fourCities.size(); i++) {
            ids.add(XiaomiScheduleService.syncedWorldClockId(i, fourCities.get(i)));
        }
        final java.util.List<String> sorted = new java.util.ArrayList<>(ids);
        java.util.Collections.sort(sorted);
        Assert.assertEquals(ids, sorted);
        Assert.assertEquals("xiaomi_wc_01_C305", ids.get(1));
        // Both id shapes parse back to the code; user rows do not.
        Assert.assertEquals("C305",
                XiaomiScheduleService.syncedWorldClockCode("xiaomi_wc_01_C305"));
        Assert.assertEquals("C305",
                XiaomiScheduleService.syncedWorldClockCode("xiaomi_wc_C305"));
        Assert.assertNull(XiaomiScheduleService.syncedWorldClockCode(
                "123e4567-e89b-12d3-a456-426614174000"));
        Assert.assertNull(XiaomiScheduleService.syncedWorldClockCode(null));
        Assert.assertNull(XiaomiScheduleService.syncedWorldClockCode("xiaomi_wc_1_C305"));
        // Old unpositioned rows move to their reported position,
        // and a swap moves both rows.
        Assert.assertEquals("xiaomi_wc_01_C305",
                XiaomiScheduleService.reorderedSyncedWorldClockId(
                        "xiaomi_wc_C305", fourCities));
        Assert.assertEquals("xiaomi_wc_02_C205",
                XiaomiScheduleService.reorderedSyncedWorldClockId(
                        "xiaomi_wc_01_C205", fourCities));
        // Already at the reported position: no rewrite.
        Assert.assertNull(XiaomiScheduleService.reorderedSyncedWorldClockId(
                "xiaomi_wc_00_C134", fourCities));
        // User-created row and unreported code: no rewrite.
        Assert.assertNull(XiaomiScheduleService.reorderedSyncedWorldClockId(
                "123e4567-e89b-12d3-a456-426614174000", fourCities));
        Assert.assertNull(XiaomiScheduleService.reorderedSyncedWorldClockId(
                "xiaomi_wc_C136", fourCities));
        // Untrustworthy reports rewrite nothing: empty, duplicated.
        Assert.assertNull(XiaomiScheduleService.reorderedSyncedWorldClockId(
                "xiaomi_wc_C305", Arrays.<String>asList()));
        Assert.assertNull(XiaomiScheduleService.reorderedSyncedWorldClockId(
                "xiaomi_wc_C305", Arrays.asList("C305", "C305")));
        // Stale and relabel checks understand positioned ids too.
        Assert.assertTrue(XiaomiScheduleService.isStaleSyncedWorldClockRow(
                "xiaomi_wc_04_C136", fourCities));
        Assert.assertFalse(XiaomiScheduleService.isStaleSyncedWorldClockRow(
                "xiaomi_wc_01_C305", fourCities));
        Assert.assertEquals("Cape Town",
                XiaomiScheduleService.relabeledWorldClockLabel(
                        "xiaomi_wc_03_C266", "Africa/Johannesburg", "Johannesburg"));
    }

    @Test
    public void placeholderRowsUpgradeOnceCodeIsMapped() {
        // Stored by code before the mapping existed: upgrade.
        Assert.assertEquals("Asia/Tokyo",
                XiaomiScheduleService.placeholderUpgradeTimeZoneId("C136", "C136"));
        Assert.assertEquals("Pacific/Auckland",
                XiaomiScheduleService.placeholderUpgradeTimeZoneId("C325", "C325"));
        // Already a real timezone (user-edited or already upgraded): leave.
        Assert.assertNull(
                XiaomiScheduleService.placeholderUpgradeTimeZoneId("Asia/Tokyo", "C136"));
        // Code still unmapped: leave as code.
        Assert.assertNull(
                XiaomiScheduleService.placeholderUpgradeTimeZoneId("C999", "C999"));
        Assert.assertNull(
                XiaomiScheduleService.placeholderUpgradeTimeZoneId(null, "C136"));
    }

    @Test
    public void badPayloadAccountingSumsToTotal() {
        resetDiagnostics();
        XiaomiConnectionDiagnostics.onConnectionAttempt();
        XiaomiConnectionDiagnostics.onProcessed(
                XiaomiRobustnessPolicy.HandleResult.DROPPED_EMPTY_RESPONSE, 2, 78);
        XiaomiConnectionDiagnostics.onProcessed(
                XiaomiRobustnessPolicy.HandleResult.DROPPED_EMPTY_RESPONSE, 2, 78);
        XiaomiConnectionDiagnostics.onProcessed(
                XiaomiRobustnessPolicy.HandleResult.DROPPED_MISSING_REQUIRED, 8, 29);
        XiaomiConnectionDiagnostics.onProcessed(
                XiaomiRobustnessPolicy.HandleResult.DROPPED_NO_SUBTYPE, 17, -1);
        Assert.assertTrue(XiaomiConnectionDiagnostics.onConnected(null));
        final XiaomiConnectionDiagnostics.Session s =
                XiaomiConnectionDiagnostics.sessions().get(0);
        Assert.assertEquals(4, s.badPayloadDropped);
        Assert.assertEquals(s.badPayloadDropped, s.emptyResponseDropped
                + s.missingRequiredDropped + s.noSubtypeDropped);
        Assert.assertTrue(s.badPayloadItems.contains("2:78x2"));
        // Result-specific items: empty (2:78) is told apart from
        // missing-required (8:29), in the record and in the report.
        Assert.assertEquals("2:78x2", s.emptyItems);
        Assert.assertEquals("8:29x1", s.missingItems);
        final String report = XiaomiConnectionDiagnostics.report();
        Assert.assertTrue(report.contains("Remaining evidence (latest connection)"));
        Assert.assertTrue(report.contains(
                "device state [2:78]: responded with empty payload x2"));
        Assert.assertTrue(report.contains(
                "responded with empty payload x2 (dropped; not counted"));
        Assert.assertTrue(report.contains("receive-only (not sent): DND sync [2:14] spontaneous=no"));
        Assert.assertTrue(report.contains("isCall reply test: sent=no"));
        Assert.assertTrue(report.contains("camera remote [2:7]: not requested"));
        Assert.assertTrue(report.contains("vibration patterns [2:46]: not requested"));
        Assert.assertTrue(report.contains(
                "watched unknown (record only, meaning unconfirmed):"
                        + " call-control candidates [7:3]x0 [7:4]x0,"
                        + " vibration preset/test [2:47]x0 [2:59]x0"));
        final XiaomiConnectionDiagnostics.Session back =
                XiaomiConnectionDiagnostics.Session.deserialize(s.serialize());
        Assert.assertNotNull(back);
        Assert.assertEquals(s.emptyItems, back.emptyItems);
        Assert.assertEquals(s.missingItems, back.missingItems);
        // Counted-list merge (re-auth absorb) sums per key.
        Assert.assertEquals("2:78x3,8:8x1", XiaomiConnectionDiagnostics
                .mergeCounted("2:78x2", "2:78x1,8:8x1"));
        Assert.assertEquals(2, XiaomiConnectionDiagnostics.countedCount("2:78x2", "2:78"));
        Assert.assertEquals(0, XiaomiConnectionDiagnostics.countedCount("2:78x2", "2:7"));
        XiaomiConnectionDiagnostics.onDisconnected();
    }

    @Test
    public void absorbPreservesAllFields() {
        final XiaomiConnectionDiagnostics.Session dst =
                new XiaomiConnectionDiagnostics.Session();
        dst.startMs = 1000;
        dst.authMs = 2000;
        dst.deviceTag = "dsttag";
        dst.condition = "NO_RETRY";
        dst.batteryMs = 5000;
        dst.batteryAttempts = 1;
        dst.firstBurstResponses = 3;
        dst.requestEvents = 10;
        dst.rerequests = 2;
        dst.standingChecked = 1;
        dst.dataPacketsSent = 4;
        dst.featKeys = "feat_a";
        dst.timings = "2:2+3000..5000x2";
        dst.unhandled = "9:9";
        dst.events = "+100ms first";
        dst.firstResponseMs = 3000;
        dst.workoutTypes = "1,2";
        dst.requests.add("2:2");
        dst.emptyItems = "2:78x1";
        dst.capabilityRx = "17:10+5000x2r1s1";
        dst.lastRequestTimes = "17:10+4000";
        dst.outstandingRequests = "2:2";

        final XiaomiConnectionDiagnostics.Session src =
                new XiaomiConnectionDiagnostics.Session();
        src.startMs = 500;
        src.authMs = 600;
        src.deviceTag = "srctag";
        src.condition = "BASELINE";
        src.firmware = "V1";
        src.model = "M1";
        src.auth = "auth-src";
        src.txWin = 3;
        src.batteryMs = 9000;
        src.batteryAttempts = 2;
        src.firstBurstResponses = 4;
        src.requestEvents = 5;
        src.rerequests = 1;
        src.standingChecked = 2;
        src.standingSeen = 1;
        src.dataPacketsSent = 6;
        src.featKeys = "feat_b,feat_a";
        src.timings = "2:2+2000..8000x3,2:78+4000";
        src.unhandled = "8:8,9:9";
        src.events = "+200ms second";
        src.firstResponseMs = 2000;
        src.singleProbeResponseMs = 700;
        src.workoutTypes = "2,3";
        src.requests.add("2:78");
        src.responses.add("2:78");
        src.emptyItems = "2:78x2";
        src.isCallTestSent = 1;
        src.isCallTestReplyReturned = 1;
        src.bloodPressureSampleReceived = 2;
        src.notes = "note-src";
        src.capabilityRx = "17:10+9000x1r1s0,2:2+8000x1r0s1";
        src.lastRequestTimes = "17:10+3000,2:2+7000";
        src.outstandingRequests = "17:10,2:2";

        XiaomiConnectionDiagnostics.absorb(dst, src);

        // Identity stays dst's; unset identity fields fill in.
        Assert.assertEquals(1000, dst.startMs);
        Assert.assertEquals(2000, dst.authMs);
        Assert.assertEquals("dsttag", dst.deviceTag);
        Assert.assertEquals("NO_RETRY", dst.condition);
        Assert.assertEquals("V1", dst.firmware);
        Assert.assertEquals("M1", dst.model);
        Assert.assertEquals("auth-src", dst.auth);
        Assert.assertEquals(3, dst.txWin);
        // First-arrival timings keep the earliest.
        Assert.assertEquals(5000, dst.batteryMs);
        Assert.assertEquals(2000, dst.firstResponseMs);
        Assert.assertEquals(700, dst.singleProbeResponseMs);
        // Counters add, including the ones absorb used to drop.
        Assert.assertEquals(3, dst.batteryAttempts);
        Assert.assertEquals(7, dst.firstBurstResponses);
        Assert.assertEquals(15, dst.requestEvents);
        Assert.assertEquals(3, dst.rerequests);
        Assert.assertEquals(3, dst.standingChecked);
        Assert.assertEquals(1, dst.standingSeen);
        Assert.assertEquals(10, dst.dataPacketsSent);
        Assert.assertEquals(1, dst.isCallTestSent);
        Assert.assertEquals(1, dst.isCallTestReplyReturned);
        Assert.assertEquals(2, dst.bloodPressureSampleReceived);
        // Lists union / sum; timings keep first, last, count.
        Assert.assertEquals("feat_a,feat_b", dst.featKeys);
        Assert.assertEquals("9:9,8:8", dst.unhandled);
        Assert.assertEquals("1,2,3", dst.workoutTypes);
        Assert.assertEquals("2:2+2000..8000x5,2:78+4000", dst.timings);
        Assert.assertTrue(dst.requests.contains("2:2"));
        Assert.assertTrue(dst.requests.contains("2:78"));
        Assert.assertTrue(dst.responses.contains("2:78"));
        Assert.assertEquals("2:78x3", dst.emptyItems);
        // Receive accounting merges: counts sum, last rx and last
        // request keep the latest, outstanding requests union.
        Assert.assertEquals("17:10+9000x3r2s1,2:2+8000x1r0s1",
                dst.capabilityRx);
        Assert.assertEquals("17:10+4000,2:2+7000", dst.lastRequestTimes);
        // Outstanding marks are not carried across authentication:
        // dst keeps its own, src's pre-auth marks are dropped.
        Assert.assertEquals("2:2", dst.outstandingRequests);
        Assert.assertTrue(dst.events.contains("first"));
        Assert.assertTrue(dst.events.contains("second"));
        Assert.assertTrue(dst.notes.contains("note-src"));
        // Events merge stays within its bound.
        final StringBuilder big = new StringBuilder();
        for (int i = 0; i < 200; i++) {
            if (big.length() > 0) big.append("; ");
            big.append("+").append(i).append("ms event-number-").append(i);
        }
        final String merged = XiaomiConnectionDiagnostics.mergeEvents(
                big.toString(), "+9999ms newest");
        Assert.assertTrue(merged.length()
                <= XiaomiConnectionDiagnostics.EVENTS_MAX_LENGTH);
        Assert.assertTrue(merged.contains("newest"));
    }

    @Test
    public void isCallTestGuardTransitions() {
        final XiaomiRobustnessPolicy.IsCallTestGuard guard =
                new XiaomiRobustnessPolicy.IsCallTestGuard();
        Assert.assertFalse(guard.isOutstanding());
        Assert.assertFalse(guard.onRejectOrIgnore());
        Assert.assertTrue(guard.tryMarkSent(42));
        Assert.assertTrue(guard.isOutstanding());
        // One per connection, even while outstanding.
        Assert.assertFalse(guard.tryMarkSent(43));
        // Reply and reject/ignore do not clear the guard.
        Assert.assertTrue(guard.onReplyReturned());
        Assert.assertTrue(guard.isOutstanding());
        Assert.assertTrue(guard.onRejectOrIgnore());
        Assert.assertTrue(guard.isOutstanding());
        // Dismiss/delete of another id do not clear it.
        Assert.assertFalse(guard.onDismissed(7));
        Assert.assertFalse(guard.onDeleted(7));
        Assert.assertTrue(guard.isOutstanding());
        // Switching the experiment off ends the guard but not
        // the one-per-connection sent mark.
        Assert.assertTrue(guard.onExperimentStopped());
        Assert.assertFalse(guard.isOutstanding());
        Assert.assertFalse(guard.tryMarkSent(44));
        Assert.assertFalse(guard.onRejectOrIgnore());
        // Disconnect resets both.
        guard.onDisconnect();
        Assert.assertTrue(guard.tryMarkSent(45));
        // Dismiss of the test id clears; no second send.
        Assert.assertTrue(guard.onDismissed(45));
        Assert.assertFalse(guard.isOutstanding());
        Assert.assertFalse(guard.tryMarkSent(46));
        guard.onDisconnect();
        Assert.assertTrue(guard.tryMarkSent(47));
        Assert.assertTrue(guard.onDeleted(47));
        Assert.assertFalse(guard.isOutstanding());
    }

    @Test
    public void phoneNumberShapesWidened() {
        Assert.assertTrue(XiaomiRobustnessPolicy
                .containsPhoneNumber("call 090.1234.5678"));
        Assert.assertTrue(XiaomiRobustnessPolicy
                .containsPhoneNumber("０９０-１２３４-５６７８"));
        Assert.assertTrue(XiaomiRobustnessPolicy
                .containsPhoneNumber("090\n1234\n5678"));
        Assert.assertTrue(XiaomiRobustnessPolicy
                .containsPhoneNumber("+81 90 1234 5678"));
        Assert.assertFalse(XiaomiRobustnessPolicy
                .containsPhoneNumber("meeting at 12:30"));
        Assert.assertFalse(XiaomiRobustnessPolicy
                .containsPhoneNumber("version 1.2.3"));
        // App name and package name are judged too.
        Assert.assertFalse(XiaomiRobustnessPolicy
                .repliesAllowedForAppNotification(true, false,
                        "hello", "body", "sender",
                        "090-1234-5678", "jp.example.app"));
        Assert.assertFalse(XiaomiRobustnessPolicy
                .repliesAllowedForAppNotification(true, false,
                        "hello", "body", "sender",
                        "App", "09012345678"));
        Assert.assertTrue(XiaomiRobustnessPolicy
                .repliesAllowedForAppNotification(true, false,
                        "hello", "body", "sender",
                        "App", "jp.example.app"));
    }

    @Test
    public void remainingEvidenceCountersAndPriority() {
        resetDiagnostics();
        XiaomiConnectionDiagnostics.onConnectionAttempt();
        Assert.assertTrue(XiaomiConnectionDiagnostics.onConnected(null));
        // Device state: empty answer and a real response both
        // happened; the real response outranks, both are shown.
        XiaomiConnectionDiagnostics.onRequest(
                XiaomiSystemService.COMMAND_TYPE,
                XiaomiSystemService.CMD_DEVICE_STATE_GET);
        XiaomiConnectionDiagnostics.onProcessed(
                XiaomiRobustnessPolicy.HandleResult.DROPPED_EMPTY_RESPONSE,
                XiaomiSystemService.COMMAND_TYPE,
                XiaomiSystemService.CMD_DEVICE_STATE_GET);
        XiaomiConnectionDiagnostics.onResponse(
                XiaomiSystemService.COMMAND_TYPE,
                XiaomiSystemService.CMD_DEVICE_STATE_GET);
        XiaomiConnectionDiagnostics.onIsCallTestSent();
        XiaomiConnectionDiagnostics.onIsCallTestReplyReturned(5);
        XiaomiConnectionDiagnostics.onIsCallTestRejectOrIgnore(true);
        XiaomiConnectionDiagnostics.onIsCallTestDismissedOrDeleted(true);
        XiaomiConnectionDiagnostics.onBloodPressureSampleReceived(7);
        // Push the evidence events out of the bounded event
        // list; the counters must still report yes.
        for (int i = 0; i < 200; i++) {
            XiaomiConnectionDiagnostics.event("filler event " + i);
        }
        final String report = XiaomiConnectionDiagnostics.report();
        Assert.assertTrue(report.contains(
                "device state [2:78]: responded (also empty payload x1, dropped)"));
        Assert.assertTrue(report.contains("isCall reply test: sent=yes"
                + ", replyReturned=yes, rejectOrIgnore=yes"
                + ", dismissedOrDeleted=yes"));
        Assert.assertTrue(report.contains("blood pressure sample: received x1"));
        // Counters survive a serialize round-trip.
        final XiaomiConnectionDiagnostics.Session s =
                XiaomiConnectionDiagnostics.sessions().get(0);
        final XiaomiConnectionDiagnostics.Session back =
                XiaomiConnectionDiagnostics.Session.deserialize(s.serialize());
        Assert.assertNotNull(back);
        Assert.assertEquals(1, back.isCallTestSent);
        Assert.assertEquals(1, back.bloodPressureSampleReceived);
        XiaomiConnectionDiagnostics.onDisconnected();
        // Armed for the next connection is not ON for the latest.
        XiaomiConnectionDiagnostics.setRepliesAllowedTest(true);
        final String armed = XiaomiConnectionDiagnostics.report();
        Assert.assertTrue(armed.contains(
                "armed for the next connection only"));
        XiaomiConnectionDiagnostics.setRepliesAllowedTest(false);
    }

    @Test
    public void standingSummaryDateUsesSampleTimezone() {
        // 2026-12-29T15:30:00Z is 2026-12-30 in Tokyo (+09:00,
        // 36 quarter-hours) and 2026-12-29 in UTC.
        final long ts = java.time.Instant.parse("2026-12-29T15:30:00Z")
                .toEpochMilli();
        Assert.assertEquals("2026-12-30",
                XiaomiRobustnessPolicy.summaryDate(ts, 36));
        Assert.assertEquals("2026-12-29",
                XiaomiRobustnessPolicy.summaryDate(ts, 0));
        Assert.assertEquals("2026-12-29",
                XiaomiRobustnessPolicy.summaryDate(ts, -20));
        Assert.assertEquals("", XiaomiRobustnessPolicy.summaryDate(ts, 100));
        Assert.assertEquals("", XiaomiRobustnessPolicy.summaryDate(ts, -100));
        // Newest day's observation wins regardless of order.
        resetDiagnostics();
        XiaomiConnectionDiagnostics.onStandingObservation("newer day", 2000);
        XiaomiConnectionDiagnostics.onStandingObservation("older day", 1000);
        Assert.assertEquals("newer day",
                XiaomiConnectionDiagnostics.standingObservation());
        XiaomiConnectionDiagnostics.onStandingObservation("newest day", 3000);
        Assert.assertEquals("newest day",
                XiaomiConnectionDiagnostics.standingObservation());
        XiaomiConnectionDiagnostics.clear();
        Assert.assertEquals("",
                XiaomiConnectionDiagnostics.standingObservation());
    }

    @Test
    public void manualRecordBoundaries() {
        final StringBuilder eighty = new StringBuilder();
        for (int i = 0; i < 80; i++) eighty.append('a');
        Assert.assertTrue(XiaomiRobustnessPolicy
                .validManualWorkoutMemo(eighty.toString()));
        Assert.assertFalse(XiaomiRobustnessPolicy
                .validManualWorkoutMemo(eighty.toString() + "a"));
        Assert.assertFalse(XiaomiRobustnessPolicy.validManualWorkoutMemo(""));
        Assert.assertFalse(XiaomiRobustnessPolicy.validManualWorkoutMemo("  "));
        Assert.assertFalse(XiaomiRobustnessPolicy
                .validManualWorkoutMemo("run\u202Eevil"));
        Assert.assertFalse(XiaomiRobustnessPolicy
                .validManualWorkoutMemo("run\u200Bzero"));
        Assert.assertFalse(XiaomiRobustnessPolicy
                .validManualWorkoutMemo("run\u2028line"));
        Assert.assertTrue(XiaomiRobustnessPolicy.validManualTravelMinutes("0"));
        Assert.assertTrue(XiaomiRobustnessPolicy
                .validManualTravelMinutes("1440"));
        Assert.assertFalse(XiaomiRobustnessPolicy
                .validManualTravelMinutes("1441"));
        Assert.assertFalse(XiaomiRobustnessPolicy
                .validManualTravelMinutes("-1"));
        Assert.assertEquals("0 min (0:00)",
                XiaomiRobustnessPolicy.travelMinutesDisplay("0"));
        Assert.assertEquals("1440 min (24:00)",
                XiaomiRobustnessPolicy.travelMinutesDisplay("1440"));
        // Cycle: 366 days is the oldest accepted start.
        Assert.assertEquals(366, XiaomiRobustnessPolicy.cycleElapsedDays(
                "2025-12-29", "2026-12-30"));
        Assert.assertEquals(-1, XiaomiRobustnessPolicy.cycleElapsedDays(
                "2025-12-28", "2026-12-30"));
        // Workout codes compare by numeric value.
        Assert.assertEquals("count=3 distinct=2 duplicates=1",
                XiaomiRobustnessPolicy.workoutTypesSummary("001,1,2"));
        Assert.assertEquals("count=2 distinct=1 duplicates=1",
                XiaomiRobustnessPolicy.workoutTypesSummary("0,00"));
    }

    @Test
    public void capabilityRxLastCountAndRequestClassification() {
        resetDiagnostics();
        XiaomiConnectionDiagnostics.onConnectionAttempt();
        Assert.assertTrue(XiaomiConnectionDiagnostics.onConnected(null));
        final long base = System.currentTimeMillis();
        final int schedule = XiaomiScheduleService.COMMAND_TYPE;
        final int worldClocks = XiaomiScheduleService.CMD_WORLD_CLOCKS_GET;
        // World clocks arrive before any get: spontaneous, and
        // the rx event says there was no get to time from.
        XiaomiConnectionDiagnostics.onResponse(schedule, worldClocks, base);
        // A get is sent; the answer 1234 ms later is
        // after-request and the event carries sinceGetMs.
        XiaomiConnectionDiagnostics.onRequest(schedule, worldClocks, base + 1000);
        XiaomiConnectionDiagnostics.onResponse(
                schedule, worldClocks, base + 1000 + 1234);
        // A further list with no request outstanding is
        // spontaneous again (watch-side change), not after-request.
        XiaomiConnectionDiagnostics.onResponse(
                schedule, worldClocks, base + 5000);
        // A receive-only capability is spontaneous by construction.
        XiaomiConnectionDiagnostics.onResponse(
                XiaomiSystemService.COMMAND_TYPE,
                XiaomiSystemService.CMD_MISC_SETTING_GET, base + 6000);
        // A request dropped by the send window never reached the
        // watch, so the next battery receive is spontaneous.
        XiaomiConnectionDiagnostics.onRequest(
                XiaomiSystemService.COMMAND_TYPE,
                XiaomiSystemService.CMD_BATTERY, base + 7000);
        XiaomiConnectionDiagnostics.onWindowDropped(
                XiaomiSystemService.COMMAND_TYPE,
                XiaomiSystemService.CMD_BATTERY);
        XiaomiConnectionDiagnostics.onResponse(
                XiaomiSystemService.COMMAND_TYPE,
                XiaomiSystemService.CMD_BATTERY, base + 8000);
        // An empty-payload answer consumes the outstanding
        // request; only the re-request makes the handled answer
        // after-request.
        XiaomiConnectionDiagnostics.onRequest(
                XiaomiSystemService.COMMAND_TYPE,
                XiaomiSystemService.CMD_DEVICE_STATE_GET, base + 9000);
        XiaomiConnectionDiagnostics.onProcessed(
                XiaomiRobustnessPolicy.HandleResult.DROPPED_EMPTY_RESPONSE,
                XiaomiSystemService.COMMAND_TYPE,
                XiaomiSystemService.CMD_DEVICE_STATE_GET);
        XiaomiConnectionDiagnostics.onResponse(
                XiaomiSystemService.COMMAND_TYPE,
                XiaomiSystemService.CMD_DEVICE_STATE_GET, base + 9500);
        XiaomiConnectionDiagnostics.onRequest(
                XiaomiSystemService.COMMAND_TYPE,
                XiaomiSystemService.CMD_DEVICE_STATE_GET, base + 10000);
        XiaomiConnectionDiagnostics.onResponse(
                XiaomiSystemService.COMMAND_TYPE,
                XiaomiSystemService.CMD_DEVICE_STATE_GET, base + 10500);

        final XiaomiConnectionDiagnostics.Session s =
                XiaomiConnectionDiagnostics.sessions().get(0);
        Assert.assertTrue(s.events.contains(
                "world clocks rx sinceGetMs=none spontaneous"));
        Assert.assertTrue(s.events.contains(
                "world clocks rx sinceGetMs=1234 after-request"));
        Assert.assertTrue(s.events.contains(
                "world clocks rx sinceGetMs=4000 spontaneous"));
        final long[] worldRx = XiaomiConnectionDiagnostics
                .capabilityRxEntry(s.capabilityRx, schedule + ":" + worldClocks);
        Assert.assertNotNull(worldRx);
        Assert.assertEquals(base + 5000, worldRx[0]);
        Assert.assertEquals(3, worldRx[1]);
        Assert.assertEquals(1, worldRx[2]);
        Assert.assertEquals(2, worldRx[3]);
        Assert.assertEquals(base + 1000, XiaomiConnectionDiagnostics
                .lastRequestMs(s.lastRequestTimes, schedule + ":" + worldClocks));
        Assert.assertTrue(XiaomiConnectionDiagnostics.hasSpontaneousRx(
                s, XiaomiSystemService.COMMAND_TYPE + ":"
                        + XiaomiSystemService.CMD_MISC_SETTING_GET));
        final String report = XiaomiConnectionDiagnostics.report();
        Assert.assertTrue(report.contains("World clocks [17:10]: responded"
                + "; last rx "));
        Assert.assertTrue(report.contains(
                "x3 after-request=1 spontaneous=2"));
        Assert.assertTrue(report.contains(
                "x1 after-request=0 spontaneous=1"));
        Assert.assertTrue(report.contains(
                "x2 after-request=1 spontaneous=1"));
        Assert.assertTrue(report.contains("DND sync [2:14] spontaneous=yes"));
        // Receive accounting survives a serialize round-trip, and
        // a record written before it existed still parses with
        // empty accounting.
        final XiaomiConnectionDiagnostics.Session back =
                XiaomiConnectionDiagnostics.Session.deserialize(s.serialize());
        Assert.assertNotNull(back);
        Assert.assertEquals(s.capabilityRx, back.capabilityRx);
        Assert.assertEquals(s.lastRequestTimes, back.lastRequestTimes);
        Assert.assertEquals(s.outstandingRequests, back.outstandingRequests);
        final XiaomiConnectionDiagnostics.Session old =
                XiaomiConnectionDiagnostics.Session.deserialize(
                        "1000000|600|2|0|3|auth|V2.2.111|M2351W1||17:10|17:10|0");
        Assert.assertNotNull(old);
        Assert.assertEquals("", old.capabilityRx);
        Assert.assertNull(XiaomiConnectionDiagnostics
                .capabilityRxEntry(old.capabilityRx, "17:10"));
        // Exact-entry key matching: 7:1 must not match inside 17:10.
        Assert.assertEquals(0, XiaomiConnectionDiagnostics
                .outstandingCount("17:10x2", "7:1"));
        Assert.assertEquals(2, XiaomiConnectionDiagnostics
                .outstandingCount("2:2x1,17:10x2", "17:10"));
        // A plain legacy entry reads as one outstanding request.
        Assert.assertEquals(1, XiaomiConnectionDiagnostics
                .outstandingCount("17:10", "17:10"));
        XiaomiConnectionDiagnostics.onDisconnected();
    }

    @Test
    public void scheduleRefreshThrottleAndAckWindow() {
        final long t = 1_000_000L;
        // Screen entry: first entry and after 30 s send the GET,
        // entries inside the window are throttled.
        Assert.assertTrue(XiaomiRobustnessPolicy.shouldRefreshSchedule(0, t));
        Assert.assertFalse(XiaomiRobustnessPolicy.shouldRefreshSchedule(t, t + 29_999));
        Assert.assertTrue(XiaomiRobustnessPolicy.shouldRefreshSchedule(t, t + 30_000));
        // Forced refresh coalesces only an in-flight GET.
        Assert.assertFalse(XiaomiRobustnessPolicy.shouldForceRefreshSchedule(t, t + 1_999));
        Assert.assertTrue(XiaomiRobustnessPolicy.shouldForceRefreshSchedule(t, t + 2_000));
        // Own ACK window: 5 s after our send, not before it.
        Assert.assertFalse(XiaomiRobustnessPolicy.isOwnScheduleAck(0, t));
        Assert.assertTrue(XiaomiRobustnessPolicy.isOwnScheduleAck(t, t));
        Assert.assertTrue(XiaomiRobustnessPolicy.isOwnScheduleAck(t, t + 5_000));
        Assert.assertFalse(XiaomiRobustnessPolicy.isOwnScheduleAck(t, t + 5_001));
        Assert.assertFalse(XiaomiRobustnessPolicy.isOwnScheduleAck(t, t - 1));
    }

    @Test
    public void scheduleInvalidationMappingIsExact() {
        Assert.assertEquals(0, XiaomiRobustnessPolicy.scheduleInvalidationGetSubtype(2));
        Assert.assertEquals(0, XiaomiRobustnessPolicy.scheduleInvalidationGetSubtype(4));
        Assert.assertEquals(8, XiaomiRobustnessPolicy.scheduleInvalidationGetSubtype(9));
        Assert.assertEquals(10, XiaomiRobustnessPolicy.scheduleInvalidationGetSubtype(11));
        Assert.assertEquals(10, XiaomiRobustnessPolicy.scheduleInvalidationGetSubtype(13));
        Assert.assertEquals(14, XiaomiRobustnessPolicy.scheduleInvalidationGetSubtype(17));
        Assert.assertEquals(14, XiaomiRobustnessPolicy.scheduleInvalidationGetSubtype(18));
        // Create ACKs already re-GET; GET subtypes and unevidenced
        // unknown subtypes never trigger a re-GET.
        for (final int subtype : new int[]{0, 1, 3, 5, 8, 10, 14, 15, 99}) {
            Assert.assertEquals("subtype " + subtype, -1,
                    XiaomiRobustnessPolicy.scheduleInvalidationGetSubtype(subtype));
        }
    }

    @Test
    public void scheduleSendFreshnessGate() {
        final long t = 1_000_000L;
        final XiaomiRobustnessPolicy.ScheduleSendDecision verify =
                XiaomiRobustnessPolicy.ScheduleSendDecision.VERIFY_FIRST;
        final XiaomiRobustnessPolicy.ScheduleSendDecision send =
                XiaomiRobustnessPolicy.ScheduleSendDecision.SEND_NOW;
        // Invalidated always verifies, however fresh the cache is.
        Assert.assertEquals(verify, XiaomiRobustnessPolicy.scheduleSendDecision(
                true, true, t, t, t + 1_000));
        // Fresh verified cache sends now; stale cache verifies.
        Assert.assertEquals(send, XiaomiRobustnessPolicy.scheduleSendDecision(
                false, true, t, t, t + 30_000));
        Assert.assertEquals(verify, XiaomiRobustnessPolicy.scheduleSendDecision(
                false, true, t, t, t + 30_001));
        // Never verified but a GET is in flight: wait for it.
        Assert.assertEquals(verify, XiaomiRobustnessPolicy.scheduleSendDecision(
                false, false, 0, t, t + 9_999));
        // Never verified and the GET went unanswered for the whole
        // verify timeout: previous behaviour, item stays sendable.
        Assert.assertEquals(send, XiaomiRobustnessPolicy.scheduleSendDecision(
                false, false, 0, t, t + 10_000));
        Assert.assertEquals(send, XiaomiRobustnessPolicy.scheduleSendDecision(
                false, false, 0, 0, t));
    }
    @Test
    public void outstandingRequestsAreCounted() {
        // Two requests awaiting two answers: both answers are
        // after-request, the third receive is spontaneous
        // (judicial audit 2026-12-29, point 4).
        String items = "";
        items = XiaomiConnectionDiagnostics.outstandingAdd(items, "17:10");
        items = XiaomiConnectionDiagnostics.outstandingAdd(items, "17:10");
        items = XiaomiConnectionDiagnostics.outstandingAdd(items, "2:2");
        Assert.assertEquals(2, XiaomiConnectionDiagnostics
                .outstandingCount(items, "17:10"));
        items = XiaomiConnectionDiagnostics.outstandingConsume(items, "17:10");
        Assert.assertEquals(1, XiaomiConnectionDiagnostics
                .outstandingCount(items, "17:10"));
        items = XiaomiConnectionDiagnostics.outstandingConsume(items, "17:10");
        Assert.assertEquals(0, XiaomiConnectionDiagnostics
                .outstandingCount(items, "17:10"));
        Assert.assertEquals(1, XiaomiConnectionDiagnostics
                .outstandingCount(items, "2:2"));
        // Consuming with none outstanding is a no-op.
        Assert.assertEquals(items, XiaomiConnectionDiagnostics
                .outstandingConsume(items, "17:10"));
    }

    @Test
    public void freshnessTrackerSurvivesUnansweredGet() {
        // Audit point 1: one unanswered GET must not wedge every
        // later verified send.
        final XiaomiRobustnessPolicy.ScheduleFreshnessTracker tracker =
                new XiaomiRobustnessPolicy.ScheduleFreshnessTracker();
        final long t = 1_000_000L;
        // Initialize GET, never answered.
        tracker.noteGetSent(14, t);
        // Edit a minute later: the verify GET's own answer
        // releases the held send.
        final long verify = tracker.noteGetSent(14, t + 60_000);
        Assert.assertFalse(tracker.holdSend(14, verify));
        Assert.assertTrue(tracker.noteGetResponse(14).releasePending);
    }

    @Test
    public void freshnessTrackerMatchesOldestFirst() {
        final XiaomiRobustnessPolicy.ScheduleFreshnessTracker tracker =
                new XiaomiRobustnessPolicy.ScheduleFreshnessTracker();
        final long t = 1_000_000L;
        tracker.noteGetSent(0, t);
        final long verify = tracker.noteGetSent(0, t + 1_000);
        tracker.holdSend(0, verify);
        // Answer to the earlier GET does not release the send.
        Assert.assertFalse(tracker.noteGetResponse(0).releasePending);
        // Answer to the verify GET does.
        Assert.assertTrue(tracker.noteGetResponse(0).releasePending);
    }

    @Test
    public void freshnessTrackerTimeoutUnwedgesNextEdit() {
        final XiaomiRobustnessPolicy.ScheduleFreshnessTracker tracker =
                new XiaomiRobustnessPolicy.ScheduleFreshnessTracker();
        final long t = 1_000_000L;
        tracker.noteGetSent(10, t);
        final long verify = tracker.noteGetSent(10, t + 1_000);
        tracker.holdSend(10, verify);
        // Only one answer arrives (the earlier GET was lost): the
        // held send is not released and times out, which declares
        // the generations lost instead of wedging the next edit.
        Assert.assertFalse(tracker.noteGetResponse(10).releasePending);
        Assert.assertTrue(tracker.notePendingTimeout(10, verify));
        Assert.assertEquals(0, tracker.outstandingCount(10));
        final long verify2 = tracker.noteGetSent(10, t + 30_000);
        tracker.holdSend(10, verify2);
        Assert.assertTrue(tracker.noteGetResponse(10).releasePending);
        // A stale timeout for an already-released send is a no-op.
        Assert.assertFalse(tracker.notePendingTimeout(10, verify2));
    }

    @Test
    public void freshnessTrackerInvalidationGenerations() {
        final XiaomiRobustnessPolicy.ScheduleFreshnessTracker tracker =
                new XiaomiRobustnessPolicy.ScheduleFreshnessTracker();
        final long t = 1_000_000L;
        tracker.noteGetSent(8, t);
        // Signal while a GET is in flight: a post-signal GET is owed.
        Assert.assertTrue(tracker.noteInvalidated(8, t + 100));
        Assert.assertTrue(tracker.isInvalidated(8));
        tracker.noteGetSent(8, t + 200);
        // A second signal while the post-signal GET is outstanding
        // owes no further GET.
        Assert.assertFalse(tracker.noteInvalidated(8, t + 300));
        // Pre-signal answer: still invalidated, no extra GET owed.
        Assert.assertFalse(tracker.noteGetResponse(8).needReGet);
        Assert.assertTrue(tracker.isInvalidated(8));
        // Post-signal answer settles the item.
        tracker.noteGetResponse(8);
        Assert.assertFalse(tracker.isInvalidated(8));

        // Coalesced form: the caller sends no post-signal GET, so
        // the pre-signal answer reports needReGet.
        tracker.noteGetSent(8, t + 10_000);
        Assert.assertTrue(tracker.noteInvalidated(8, t + 10_100));
        Assert.assertTrue(tracker.noteGetResponse(8).needReGet);
        Assert.assertTrue(tracker.isInvalidated(8));
        tracker.noteGetSent(8, t + 10_200);
        tracker.noteGetResponse(8);
        Assert.assertFalse(tracker.isInvalidated(8));
    }

    @Test
    public void freshnessTrackerSpontaneousAndSupersede() {
        final XiaomiRobustnessPolicy.ScheduleFreshnessTracker tracker =
                new XiaomiRobustnessPolicy.ScheduleFreshnessTracker();
        final long t = 1_000_000L;
        final long verify = tracker.noteGetSent(14, t);
        Assert.assertFalse(tracker.holdSend(14, verify));
        // A newer held edit supersedes the earlier one, and the
        // caller is told so it can notify the user.
        final long verify2 = tracker.noteGetSent(14, t + 1_000);
        Assert.assertTrue(tracker.holdSend(14, verify2));
        // Answers arrive oldest-first; only the verify answer of
        // the surviving send releases it.
        Assert.assertFalse(tracker.noteGetResponse(14).releasePending);
        Assert.assertTrue(tracker.noteGetResponse(14).releasePending);
        // A spontaneous report (nothing outstanding for the item)
        // also releases a held send; the fingerprint check still
        // gates the actual send in the service.
        final XiaomiRobustnessPolicy.ScheduleFreshnessTracker fresh =
                new XiaomiRobustnessPolicy.ScheduleFreshnessTracker();
        fresh.holdSend(0, 1);
        Assert.assertTrue(fresh.noteGetResponse(0).releasePending);
    }

    @Test
    public void reminderReportTrustGate() {
        // Audit point 2: empty/malformed/duplicated/oversized
        // reports delete and overwrite nothing.
        Assert.assertTrue(XiaomiRobustnessPolicy.isTrustworthyReminderReport(
                3, 10, 0, 0, true));
        Assert.assertTrue(XiaomiRobustnessPolicy.isTrustworthyReminderReport(
                0, 10, 0, 0, false));
        Assert.assertFalse(XiaomiRobustnessPolicy.isTrustworthyReminderReport(
                0, 10, 0, 0, true));
        Assert.assertFalse(XiaomiRobustnessPolicy.isTrustworthyReminderReport(
                3, 10, 1, 0, true));
        Assert.assertFalse(XiaomiRobustnessPolicy.isTrustworthyReminderReport(
                3, 10, 0, 1, true));
        Assert.assertFalse(XiaomiRobustnessPolicy.isTrustworthyReminderReport(
                11, 10, 0, 0, true));
        // Unknown slot count (max <= 0) does not reject by size.
        Assert.assertTrue(XiaomiRobustnessPolicy.isTrustworthyReminderReport(
                11, 0, 0, 0, true));
    }

    @Test
    public void reminderDeletionNeedsTwoReports() {
        final long t = 1_000_000L;
        // First observation never deletes.
        Assert.assertFalse(XiaomiRobustnessPolicy.reminderDeletionConfirmed(
                "", 0, "xiaomi_1", t));
        // Same missing set, too soon: not a second observation.
        Assert.assertFalse(XiaomiRobustnessPolicy.reminderDeletionConfirmed(
                "xiaomi_1", t, "xiaomi_1", t + 2_999));
        // Same missing set after the separation: confirmed.
        Assert.assertTrue(XiaomiRobustnessPolicy.reminderDeletionConfirmed(
                "xiaomi_1", t, "xiaomi_1", t + 3_000));
        // A different missing set restarts the observation.
        Assert.assertFalse(XiaomiRobustnessPolicy.reminderDeletionConfirmed(
                "xiaomi_1", t, "xiaomi_1,xiaomi_2", t + 60_000));
        // Nothing missing never confirms.
        Assert.assertFalse(XiaomiRobustnessPolicy.reminderDeletionConfirmed(
                "", t, "", t + 60_000));
    }

}
