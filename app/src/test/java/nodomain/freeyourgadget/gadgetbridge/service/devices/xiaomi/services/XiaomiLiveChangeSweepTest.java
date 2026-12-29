/*  Copyright (C) 2026 YuzuMikan404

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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;
import nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.XiaomiSupport;

/**
 * Live-change sweep: a set-type command arriving from the watch re-reads
 * the value with the existing GET, and opening the settings screen
 * re-fetches the existing GETs at most once per throttle window.
 */
public class XiaomiLiveChangeSweepTest {
    private final List<Integer> sentSubtypes = new ArrayList<>();

    private XiaomiSupport support() {
        final XiaomiSupport support = mock(XiaomiSupport.class);
        doAnswer(invocation -> {
            sentSubtypes.add(invocation.getArgument(2));
            return null;
        }).when(support).sendCommand(anyString(), anyInt(), anyInt());
        return support;
    }

    private static XiaomiProto.Command command(final int type, final int subtype) {
        return XiaomiProto.Command.newBuilder().setType(type).setSubtype(subtype).build();
    }

    @Test
    public void healthSetAckRequestsMatchingGetOncePerThrottleWindow() {
        final XiaomiHealthService service = new XiaomiHealthService(support());
        // CMD_CONFIG_HEART_RATE_SET -> CMD_CONFIG_HEART_RATE_GET
        service.handleCommand(command(XiaomiHealthService.COMMAND_TYPE, 11));
        service.handleCommand(command(XiaomiHealthService.COMMAND_TYPE, 11));
        assertEquals(List.of(10), sentSubtypes);
    }

    @Test
    public void systemSetAckRequestsMatchingGet() {
        final XiaomiSystemService service = new XiaomiSystemService(support());
        // CMD_CAMERA_REMOTE_SET -> CMD_CAMERA_REMOTE_GET,
        // CMD_DISPLAY_ITEMS_SET -> CMD_DISPLAY_ITEMS_GET,
        // CMD_PASSWORD_SET -> CMD_PASSWORD_GET
        service.handleCommand(command(XiaomiSystemService.COMMAND_TYPE, 8));
        service.handleCommand(command(XiaomiSystemService.COMMAND_TYPE, 30));
        service.handleCommand(command(XiaomiSystemService.COMMAND_TYPE, 21));
        assertEquals(List.of(7, 29, 9), sentSubtypes);
    }

    @Test
    public void miscSettingSetSendsNoSpeculativeGet() {
        final XiaomiSystemService service = new XiaomiSystemService(support());
        // CMD_MISC_SETTING_SET: the matching GET rests on a proto comment
        // only and is never sent.
        service.handleCommand(command(XiaomiSystemService.COMMAND_TYPE, 15));
        assertTrue(sentSubtypes.isEmpty());
    }

    @Test
    public void settingsEntryRefreshIsThrottled() {
        final XiaomiHealthService service = new XiaomiHealthService(support());
        assertTrue(service.onSendConfiguration(XiaomiHealthService.PREF_LIVE_REFRESH, null));
        final int firstBurst = sentSubtypes.size();
        assertTrue(firstBurst > 0);
        assertTrue(service.onSendConfiguration(XiaomiHealthService.PREF_LIVE_REFRESH, null));
        assertEquals(firstBurst, sentSubtypes.size());
    }
}
