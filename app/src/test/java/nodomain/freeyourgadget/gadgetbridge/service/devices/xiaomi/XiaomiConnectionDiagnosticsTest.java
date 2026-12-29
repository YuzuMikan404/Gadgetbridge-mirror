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
        final int[][] watched = {{17, 2}, {17, 4}, {17, 17}, {17, 18},
                {7, 3}, {7, 4}, {2, 47}, {2, 59}, {20, 4}, {20, 7}, {20, 8},
                {12, 0}, {12, 99}};
        for (final int[] pair : watched) {
            Assert.assertTrue(pair[0] + ":" + pair[1],
                    XiaomiRobustnessPolicy.isWatchedUnknown(pair[0], pair[1]));
        }
        final int[][] notWatched = {{17, 0}, {17, 1}, {7, 6}, {2, 1}, {20, 0}, {8, 29}};
        for (final int[] pair : notWatched) {
            Assert.assertFalse(pair[0] + ":" + pair[1],
                    XiaomiRobustnessPolicy.isWatchedUnknown(pair[0], pair[1]));
        }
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
        XiaomiConnectionDiagnostics.onDisconnected();
    }
}
