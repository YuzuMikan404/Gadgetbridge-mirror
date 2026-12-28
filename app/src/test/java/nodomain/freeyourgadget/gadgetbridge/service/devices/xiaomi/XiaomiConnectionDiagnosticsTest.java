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
                Arrays.asList("Europe/Lisbon", "Asia/Tokyo")));
        Assert.assertNull(XiaomiScheduleService.worldClockCodeFor("Asia/Tokyo"));
        // The abort note counts unmapped cities without naming them.
        Assert.assertEquals(0, XiaomiScheduleService.unmappedWorldClockCount(
                Arrays.asList("Europe/Lisbon", "Australia/Sydney")));
        Assert.assertEquals(2, XiaomiScheduleService.unmappedWorldClockCount(
                Arrays.asList("Europe/Lisbon", "Asia/Tokyo", "Europe/Paris")));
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
}
