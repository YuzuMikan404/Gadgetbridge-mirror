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

import java.util.HashSet;
import java.util.Set;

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
}
