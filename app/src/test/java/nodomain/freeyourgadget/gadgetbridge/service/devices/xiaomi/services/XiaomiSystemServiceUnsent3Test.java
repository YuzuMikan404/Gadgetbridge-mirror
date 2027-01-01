/*  Copyright (C) 2026 Gadgetbridge contributors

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
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import android.content.Context;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.WearCommon;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiSystem;
import nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.XiaomiConnectionDiagnostics;
import nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.XiaomiRobustnessPolicy;
import nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.XiaomiSupport;

/**
 * Handler-level tests for the record-only unsent-3 evidence paths
 * (DND sync, raise to wake, simple widgets and their neighbours)
 * and the layout summaries: what the watch sends on its own is
 * recorded as a numeric skeleton, nothing is sent back, display
 * item names are never recorded and app codes are length-bounded.
 */
public class XiaomiSystemServiceUnsent3Test {
    private final List<Integer> sentSubtypes = new ArrayList<>();
    private XiaomiSystemService service;

    @Before
    public void setUp() {
        sentSubtypes.clear();
        final XiaomiSupport support = mock(XiaomiSupport.class);
        doAnswer(invocation -> {
            sentSubtypes.add(invocation.getArgument(2));
            return null;
        }).when(support).sendCommand(anyString(), anyInt(), anyInt());
        doAnswer(invocation -> {
            sentSubtypes.add(((XiaomiProto.Command) invocation.getArgument(1)).getSubtype());
            return null;
        }).when(support).sendCommand(anyString(), any(XiaomiProto.Command.class));
        final Context context = mock(Context.class);
        when(context.getString(anyInt())).thenReturn("More");
        when(support.getContext()).thenReturn(context);
        service = new XiaomiSystemService(support);

        XiaomiConnectionDiagnostics.resetForTest();
        XiaomiConnectionDiagnostics.clear();
        XiaomiConnectionDiagnostics.onConnectionAttempt();
        assertTrue(XiaomiConnectionDiagnostics.onConnected(null));
    }

    private static XiaomiProto.Command command(final int subtype,
                                               final XiaomiSystem.System system) {
        final XiaomiProto.Command.Builder builder = XiaomiProto.Command.newBuilder()
                .setType(XiaomiSystemService.COMMAND_TYPE)
                .setSubtype(subtype);
        if (system != null) builder.setSystem(system);
        return builder.build();
    }

    private static String evidence() {
        return XiaomiConnectionDiagnostics.sessions().get(0).unsent3Evidence;
    }

    private static String layoutSummary() {
        return XiaomiConnectionDiagnostics.sessions().get(0).layoutSummary;
    }

    @Test
    public void dndNeighboursAreRecordedAndNothingIsSent() {
        final XiaomiSystem.System dnd = XiaomiSystem.System.newBuilder()
                .setDndStatus(XiaomiSystem.DoNotDisturb.newBuilder().setStatus(0))
                .build();
        assertEquals(XiaomiRobustnessPolicy.HandleResult.HANDLED,
                service.handleCommand(command(XiaomiSystemService.CMD_DND_MODE_SET, dnd)));
        assertEquals(XiaomiRobustnessPolicy.HandleResult.HANDLED,
                service.handleCommand(command(XiaomiSystemService.CMD_DND_STATUS, dnd)));
        // Misc ack and misc get/from-band carry the DND-sync value
        // with its source subtype.
        assertEquals(XiaomiRobustnessPolicy.HandleResult.HANDLED,
                service.handleCommand(command(XiaomiSystemService.CMD_MISC_SETTING_SET,
                        XiaomiSystem.System.newBuilder().build())));
        final XiaomiSystem.System misc = XiaomiSystem.System.newBuilder()
                .setMiscSettingSet(XiaomiSystem.MiscSettingSet.newBuilder()
                        .setDndSync(XiaomiSystem.DndSync.newBuilder().setEnabled(1)))
                .build();
        assertEquals(XiaomiRobustnessPolicy.HandleResult.HANDLED,
                service.handleCommand(command(XiaomiSystemService.CMD_MISC_SETTING_GET, misc)));
        assertEquals(XiaomiRobustnessPolicy.HandleResult.HANDLED,
                service.handleCommand(command(
                        XiaomiSystemService.CMD_MISC_SETTING_SET_FROM_BAND, misc)));

        final String evidence = evidence();
        assertTrue(evidence.contains("2:23 hasDndStatus=true status=0"));
        assertTrue(evidence.contains("2:34 hasDndStatus=true status=0"));
        assertTrue(evidence.contains("2:15 ack status=-1"));
        assertTrue(evidence.contains("2:14 misc dndSync=1"));
        assertTrue(evidence.contains("2:42 misc dndSync=1"));
        assertTrue("record only: nothing sent", sentSubtypes.isEmpty());
    }

    @Test
    public void raiseAndSimpleWidgetsAreRecordedAndNothingIsSent() {
        final XiaomiSystem.System raise = XiaomiSystem.System.newBuilder()
                .setRaiseToWake(XiaomiSystem.RaiseToWake.newBuilder()
                        .setMode(1)
                        .setStart(WearCommon.HourMinute.newBuilder()
                                .setHour(7).setMinute(30))
                        .setEnd(WearCommon.HourMinute.newBuilder()
                                .setHour(22).setMinute(0)))
                .build();
        assertEquals(XiaomiRobustnessPolicy.HandleResult.HANDLED,
                service.handleCommand(command(XiaomiSystemService.CMD_RAISE_TO_WAKE_GET, raise)));
        assertEquals(XiaomiRobustnessPolicy.HandleResult.HANDLED,
                service.handleCommand(command(XiaomiSystemService.CMD_RAISE_TO_WAKE_SET, raise)));

        final XiaomiSystem.System widgets = XiaomiSystem.System.newBuilder()
                .setSimpleWidgets(XiaomiSystem.SimpleWidgets.newBuilder()
                        .setUnk2(41).setUnk3(3)
                        .addSimpleWidget(XiaomiSystem.SimpleWidget.newBuilder()
                                .setUnk1(1).setEnabled(true).setUnk3(0))
                        .addSimpleWidget(XiaomiSystem.SimpleWidget.newBuilder()
                                .setUnk1(2).setEnabled(false).setUnk3(0)))
                .build();
        assertEquals(XiaomiRobustnessPolicy.HandleResult.HANDLED,
                service.handleCommand(command(XiaomiSystemService.CMD_SIMPLE_WIDGETS_GET, widgets)));
        assertEquals(XiaomiRobustnessPolicy.HandleResult.HANDLED,
                service.handleCommand(command(XiaomiSystemService.CMD_SIMPLE_WIDGETS_SET, widgets)));

        final String evidence = evidence();
        assertTrue(evidence.contains("2:24 mode=1 start=7:30 end=22:00"));
        assertTrue(evidence.contains("2:25 mode=1 start=7:30 end=22:00"));
        assertTrue(evidence.contains("2:28 count=2 unk2=41 unk3=3 items=1:1:0:"));
        assertTrue(evidence.contains("2:27 count=2 unk2=41 unk3=3 items=1:1:0:"));
        assertTrue("record only: nothing sent", sentSubtypes.isEmpty());
    }

    @Test
    public void absentPayloadsAreDroppedButStillEvidenced() {
        assertEquals(XiaomiRobustnessPolicy.HandleResult.DROPPED_MISSING_REQUIRED,
                service.handleCommand(command(XiaomiSystemService.CMD_RAISE_TO_WAKE_SET,
                        XiaomiSystem.System.newBuilder().build())));
        assertEquals(XiaomiRobustnessPolicy.HandleResult.DROPPED_MISSING_REQUIRED,
                service.handleCommand(command(XiaomiSystemService.CMD_SIMPLE_WIDGETS_SET,
                        XiaomiSystem.System.newBuilder().build())));
        assertEquals(XiaomiRobustnessPolicy.HandleResult.DROPPED_MISSING_REQUIRED,
                service.handleCommand(command(XiaomiSystemService.CMD_DND_STATUS, null)));
        assertEquals(XiaomiRobustnessPolicy.HandleResult.DROPPED_MISSING_REQUIRED,
                service.handleCommand(command(XiaomiSystemService.CMD_MISC_SETTING_GET,
                        XiaomiSystem.System.newBuilder().build())));

        final String evidence = evidence();
        assertTrue(evidence.contains("2:25 raiseToWake absent hasSystem=true"));
        assertTrue(evidence.contains("2:27 simpleWidgets absent hasSystem=true"));
        assertTrue("record only: nothing sent", sentSubtypes.isEmpty());
    }

    @Test
    public void displayItemsSummaryBoundsCodesAndDropsNames() {
        final StringBuilder longCode = new StringBuilder();
        for (int i = 0; i < 5000; i++) longCode.append('x');
        final XiaomiSystem.System system = XiaomiSystem.System.newBuilder()
                .setDisplayItems(XiaomiSystem.DisplayItems.newBuilder()
                        .addDisplayItem(XiaomiSystem.DisplayItem.newBuilder()
                                .setCode(longCode.toString())
                                .setName("NameMustNotBeRecorded")
                                .setDisabled(false).setUnknown5(1))
                        .addDisplayItem(XiaomiSystem.DisplayItem.newBuilder()
                                .setCode("a;b|c/d:e f")
                                .setName("AlsoNotRecorded")
                                .setDisabled(true).setInMoreSection(true)
                                .setIsSettings(1)))
                .build();
        assertEquals(XiaomiRobustnessPolicy.HandleResult.HANDLED,
                service.handleCommand(command(XiaomiSystemService.CMD_DISPLAY_ITEMS_GET, system)));

        final String summary = layoutSummary();
        assertTrue(summary.startsWith("displayItems count=2 disabled=1 inMore=1 settings=1"));
        // The long code is capped with its original length marked;
        // separators in a code cannot break the summary format.
        assertTrue(summary.contains("~5000:1:0:1"));
        assertTrue(summary.contains("a_b_c_d_e_f:0:1:-1"));
        assertFalse(summary.contains(longCode.toString()));
        assertTrue(summary.length()
                <= XiaomiConnectionDiagnostics.LAYOUT_SEGMENT_MAX_CHARS + 6);
        assertFalse(summary.contains("NameMustNotBeRecorded"));
        assertFalse(summary.contains("AlsoNotRecorded"));
        assertTrue("record only: nothing sent", sentSubtypes.isEmpty());
    }

    @Test
    public void widgetScreensSummaryIsRecorded() {
        final XiaomiSystem.System system = XiaomiSystem.System.newBuilder()
                .setWidgetScreens(XiaomiSystem.WidgetScreens.newBuilder()
                        .setIsFullList(1)
                        .setWidgetsCapabilities(XiaomiSystem.WidgetsCapabilities.newBuilder()
                                .setMinWidgets(1).setMaxWidgets(7)
                                .setSupportedLayoutStyles(768))
                        .addWidgetScreen(XiaomiSystem.WidgetScreen.newBuilder()
                                .setId(1).setLayout(256)
                                .addWidgetPart(XiaomiSystem.WidgetPart.newBuilder().setType(1))
                                .addWidgetPart(XiaomiSystem.WidgetPart.newBuilder().setType(2))))
                .build();
        assertEquals(XiaomiRobustnessPolicy.HandleResult.HANDLED,
                service.handleCommand(command(XiaomiSystemService.CMD_WIDGET_SCREENS_GET, system)));

        final String summary = layoutSummary();
        assertTrue(summary.startsWith("widgetScreens count=1 isFullList=1"));
        assertTrue(summary.contains("min=1 max=7 layoutStyles=768"));
        assertTrue(summary.contains("screens=1:256:2"));
        assertTrue("record only: nothing sent", sentSubtypes.isEmpty());
    }

    @Test
    public void boundedDisplayCodeCapsAndSanitizes() {
        assertEquals("?", XiaomiSystemService.boundedDisplayCode(null));
        assertEquals("?", XiaomiSystemService.boundedDisplayCode(""));
        assertEquals("settings", XiaomiSystemService.boundedDisplayCode("settings"));
        assertEquals("a_b_c", XiaomiSystemService.boundedDisplayCode("a;b/c"));
        final StringBuilder code = new StringBuilder();
        for (int i = 0; i < 100; i++) code.append('y');
        final String bounded = XiaomiSystemService.boundedDisplayCode(code.toString());
        assertEquals(XiaomiSystemService.DISPLAY_CODE_MAX_CHARS + "~100".length(),
                bounded.length());
        assertTrue(bounded.endsWith("~100"));
    }
}
