/*  Copyright (C) 2023-2024 Andreas Shimokawa, José Rebelo, LuK1337,
    Yoran Vulker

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

import android.app.NotificationManager;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;

import com.google.protobuf.InvalidProtocolBufferException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.GregorianCalendar;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

import nodomain.freeyourgadget.gadgetbridge.GBApplication;
import nodomain.freeyourgadget.gadgetbridge.R;
import nodomain.freeyourgadget.gadgetbridge.activities.devicesettings.DeviceSettingsPreferenceConst;
import nodomain.freeyourgadget.gadgetbridge.activities.devicesettings.DeviceSettingsUtils;
import nodomain.freeyourgadget.gadgetbridge.capabilities.password.PasswordCapabilityImpl;
import nodomain.freeyourgadget.gadgetbridge.deviceevents.GBDeviceEventBatteryInfo;
import nodomain.freeyourgadget.gadgetbridge.deviceevents.GBDeviceEventFindPhone;
import nodomain.freeyourgadget.gadgetbridge.deviceevents.GBDeviceEventSleepStateDetection;
import nodomain.freeyourgadget.gadgetbridge.deviceevents.GBDeviceEventUpdateDeviceInfo;
import nodomain.freeyourgadget.gadgetbridge.deviceevents.GBDeviceEventUpdatePreferences;
import nodomain.freeyourgadget.gadgetbridge.deviceevents.GBDeviceEventVersionInfo;
import nodomain.freeyourgadget.gadgetbridge.deviceevents.GBDeviceEventWearState;
import nodomain.freeyourgadget.gadgetbridge.devices.huami.HuamiConst;
import nodomain.freeyourgadget.gadgetbridge.devices.xiaomi.XiaomiFWHelper;
import nodomain.freeyourgadget.gadgetbridge.impl.GBDevice;
import nodomain.freeyourgadget.gadgetbridge.model.BatteryState;
import nodomain.freeyourgadget.gadgetbridge.model.SleepState;
import nodomain.freeyourgadget.gadgetbridge.model.WearingState;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.WearCommon;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiSystem;
import nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.XiaomiConnectionDiagnostics;
import nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.XiaomiPreferences;
import nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.XiaomiRobustnessPolicy;
import nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.XiaomiSupport;
import nodomain.freeyourgadget.gadgetbridge.util.CheckSums;
import nodomain.freeyourgadget.gadgetbridge.util.GB;
import nodomain.freeyourgadget.gadgetbridge.util.Prefs;
import nodomain.freeyourgadget.gadgetbridge.util.SilentMode;
import nodomain.freeyourgadget.gadgetbridge.util.StringUtils;
import nodomain.freeyourgadget.gadgetbridge.util.preferences.DevicePrefs;

public class XiaomiSystemService extends AbstractXiaomiService implements XiaomiDataUploadService.Callback {
    private static final Logger LOG = LoggerFactory.getLogger(XiaomiSystemService.class);

    // We persist the settings code when receiving the display items,
    // so we can enforce it when sending them
    private static final String PREF_SETTINGS_DISPLAY_ITEM_CODE = "xiaomi_settings_display_item_code";

    public static final int COMMAND_TYPE = 2;

    public static final int CMD_BATTERY = 1;
    public static final int CMD_DEVICE_INFO = 2;
    public static final int CMD_CLOCK = 3;
    public static final int CMD_FIRMWARE_INSTALL = 5;
    public static final int CMD_LANGUAGE = 6;
    public static final int CMD_CAMERA_REMOTE_GET = 7;
    public static final int CMD_CAMERA_REMOTE_SET = 8;
    public static final int CMD_PASSWORD_GET = 9;
    public static final int CMD_MISC_SETTING_GET = 14;
    public static final int CMD_MISC_SETTING_SET = 15;
    public static final int CMD_FIND_PHONE = 17;
    public static final int CMD_FIND_WATCH = 18;
    public static final int CMD_PASSWORD_SET = 21;
    public static final int CMD_DND_MODE_SET = 23;
    public static final int CMD_DISPLAY_ITEMS_GET = 29;
    public static final int CMD_DISPLAY_ITEMS_SET = 30;
    public static final int CMD_WORKOUT_TYPES_GET = 39;
    public static final int CMD_MISC_SETTING_SET_FROM_BAND = 42;
    public static final int CMD_SILENT_MODE_GET = 43;
    public static final int CMD_SILENT_MODE_SET_FROM_PHONE = 44;
    public static final int CMD_SILENT_MODE_SET_FROM_WATCH = 45;
    // Vibration patterns are fetched by the existing vibration
    // screen (XiaomiVibrationManager); the preset/test subtypes
    // below are proto-comment numbers, recorded only if the watch
    // sends them on its own, never sent by this code.
    public static final int CMD_VIBRATION_PATTERNS_GET = 46;
    public static final int CMD_VIBRATION_SET_PRESET = 47;
    public static final int CMD_VIBRATION_TEST = 59;
    public static final int CMD_WIDGET_SCREENS_GET = 51;
    public static final int CMD_WIDGET_SCREENS_SET = 52;
    public static final int CMD_WIDGET_PARTS_GET = 53;
    public static final int CMD_DEVICE_STATE_GET = 78;
    // Probe-only: these numbers come from the proto comments, so they are
    // never sent automatically. Only the explicit diagnostics probe tap
    // sends the three GETs once (read-only, no SET, no preference change).
    // If a watch sends them on its own, record instead of warn.
    // The set/status neighbours (25/27/34) are recorded the same way and
    // are also counted as watched unknowns on every dispatch path.
    public static final int CMD_RAISE_TO_WAKE_GET = 24;
    public static final int CMD_RAISE_TO_WAKE_SET = 25;
    public static final int CMD_SIMPLE_WIDGETS_SET = 27;
    public static final int CMD_SIMPLE_WIDGETS_GET = 28;
    public static final int CMD_DND_STATUS = 34;
    // App layout get: number from independent OSS schemas and an
    // official-app catalogue (layout 1=list, 2=grid); probe-only
    // like the three above, the set neighbour (41) is never sent.
    public static final int CMD_APP_LAYOUT_GET = 31;
    public static final int CMD_DEVICE_STATE = 79;

    // Action key: re-fetch the settings below when the device settings
    // screen is opened (throttled in AbstractXiaomiService).
    public static final String PREF_LIVE_REFRESH = "xiaomi_live_refresh_system";
    // Action key: explicit diagnostics probe of the three
    // proto-comment GETs (DND sync / raise to wake / simple
    // widgets). Read-only, one tap = one round, never automatic.
    public static final String PREF_UNSENT3_PROBE = "xiaomi_unsent3_probe";

    // Not null if we're installing a firmware
    private XiaomiFWHelper fwHelper = null;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable batteryStateRequestRunnable = () -> {
        getSupport().sendCommand("get device status", COMMAND_TYPE, CMD_DEVICE_STATE_GET);
        getSupport().sendCommand("get battery state", COMMAND_TYPE, CMD_BATTERY);
        // Rearm here as well as on response, so polling continues even if a request
        // goes unanswered instead of stopping until the next reconnect.
        rearmBatteryStateRequestTimer();
    };
    private volatile boolean batteryLevelReceived = false;
    private final Runnable batteryInitialRetryRunnable = () -> {
        if (!batteryLevelReceived) {
            LOG.info("No battery level yet, retrying battery state request");
            getSupport().sendCommand("get battery state", COMMAND_TYPE, CMD_BATTERY);
        }
    };

    private WearingState currentWearingState = WearingState.UNKNOWN;
    private BatteryState currentBatteryState = BatteryState.UNKNOWN;
    private SleepState currentSleepDetectionState = SleepState.UNKNOWN;

    private final XiaomiVibrationManager vibrationManager;

    public XiaomiSystemService(final XiaomiSupport support) {
        super(support);
        this.vibrationManager = new XiaomiVibrationManager(support);
    }

    @Override
    public void initialize() {
        fwHelper = null;
        handler.removeCallbacksAndMessages(null);
        currentWearingState = WearingState.UNKNOWN;
        currentBatteryState = BatteryState.UNKNOWN;
        currentSleepDetectionState = SleepState.UNKNOWN;
        batteryLevelReceived = false;

        // Request device info and configs
        getSupport().sendCommand("get device info", COMMAND_TYPE, CMD_DEVICE_INFO);
        getSupport().sendCommand("get device status", COMMAND_TYPE, CMD_DEVICE_STATE_GET);
        // device status request may initialize wearing, charger, sleeping, and activity state, so
        // get battery level as a failsafe for devices that don't support CMD_DEVICE_STATE_SET command
        getSupport().sendCommand("get battery state", COMMAND_TYPE, CMD_BATTERY);
        getSupport().sendCommand("get password", COMMAND_TYPE, CMD_PASSWORD_GET);
        getSupport().sendCommand("get display items", COMMAND_TYPE, CMD_DISPLAY_ITEMS_GET);
        getSupport().sendCommand("get camera remote", COMMAND_TYPE, CMD_CAMERA_REMOTE_GET);
        getSupport().sendCommand("get widgets", COMMAND_TYPE, CMD_WIDGET_SCREENS_GET);
        getSupport().sendCommand("get widget parts", COMMAND_TYPE, CMD_WIDGET_PARTS_GET);
        getSupport().sendCommand("get workout types", COMMAND_TYPE, CMD_WORKOUT_TYPES_GET);
        markSettingsFetched();
        recordPhoneDndEnvironment();

        // The initial battery request can be dropped with the rest of the initialization
        // burst on some watches, leaving the level unknown until the next polling interval.
        // Retry just the battery request shortly after connecting until a level arrives.
        handler.postDelayed(batteryInitialRetryRunnable, 8_000L);
        handler.postDelayed(batteryInitialRetryRunnable, 20_000L);

        rearmBatteryStateRequestTimer();
    }

    private void onBatteryLevelReceived() {
        batteryLevelReceived = true;
        handler.removeCallbacks(batteryInitialRetryRunnable);
    }

    @Override
    public void dispose() {
        handler.removeCallbacksAndMessages(null);
    }

    @Override
    public XiaomiRobustnessPolicy.HandleResult handleCommand(final XiaomiProto.Command cmd) {
        switch (cmd.getSubtype()) {
            case CMD_DEVICE_INFO:
                if (!(cmd.hasSystem() && cmd.getSystem().hasDeviceInfo())) return XiaomiRobustnessPolicy.HandleResult.DROPPED_MISSING_REQUIRED;
                handleDeviceInfo(cmd.getSystem().getDeviceInfo());
                return XiaomiRobustnessPolicy.HandleResult.HANDLED;
            case CMD_BATTERY:
                if (!(cmd.hasSystem() && cmd.getSystem().hasPower() && cmd.getSystem().getPower().hasBattery())) return XiaomiRobustnessPolicy.HandleResult.DROPPED_MISSING_REQUIRED;
                handleBattery(cmd.getSystem().getPower().getBattery());
                return XiaomiRobustnessPolicy.HandleResult.HANDLED;
            case CMD_FIRMWARE_INSTALL:
                if (!(cmd.hasSystem() && cmd.getSystem().hasFirmwareInstallResponse())) return XiaomiRobustnessPolicy.HandleResult.DROPPED_MISSING_REQUIRED;
                final int installStatus = cmd.getSystem().getFirmwareInstallResponse().getStatus();
                if (installStatus != 0) {
                    LOG.warn("Invalid firmware install status {} for {}", installStatus, fwHelper.getId());
                    return XiaomiRobustnessPolicy.HandleResult.HANDLED;
                }

                LOG.debug("Firmware install status 0, uploading");
                setDeviceBusy();
                getSupport().getDataUploadService().setCallback(this);
                getSupport().getDataUploadService().requestUpload(XiaomiDataUploadService.TYPE_FIRMWARE, fwHelper.getBytes());
                return XiaomiRobustnessPolicy.HandleResult.HANDLED;
            case CMD_PASSWORD_GET:
                if (!(cmd.hasSystem() && cmd.getSystem().hasPassword())) return XiaomiRobustnessPolicy.HandleResult.DROPPED_MISSING_REQUIRED;
                handlePassword(cmd.getSystem().getPassword());
                return XiaomiRobustnessPolicy.HandleResult.HANDLED;
            case CMD_DND_MODE_SET:
                if (!cmd.hasSystem()) return XiaomiRobustnessPolicy.HandleResult.DROPPED_MISSING_REQUIRED;
                LOG.debug("Got set DND, status={}", cmd.getSystem().getDndStatus());
                XiaomiConnectionDiagnostics.onUnsent3Evidence(CMD_DND_MODE_SET,
                        dndStatusDetail(cmd));
                return XiaomiRobustnessPolicy.HandleResult.HANDLED;
            case CMD_APP_LAYOUT_GET:
                // Record only: no proto field for app layout yet, so
                // the numeric skeleton is size and presence only.
                XiaomiConnectionDiagnostics.onUnsent3Evidence(CMD_APP_LAYOUT_GET,
                        "appLayout hasSystem=" + cmd.hasSystem()
                                + " bytes=" + (cmd.hasSystem()
                                        ? cmd.getSystem().getSerializedSize() : -1)
                                + " " + unknownSkeleton(cmdSystemUnknown(cmd)));
                return cmd.hasSystem()
                        ? XiaomiRobustnessPolicy.HandleResult.HANDLED
                        : XiaomiRobustnessPolicy.HandleResult.DROPPED_MISSING_REQUIRED;
            case CMD_DND_STATUS:
                // Record only (proto-comment number, never sent):
                // counted as a watched unknown by the dispatcher;
                // the numeric content is recorded here.
                if (!cmd.hasSystem()) return XiaomiRobustnessPolicy.HandleResult.DROPPED_MISSING_REQUIRED;
                XiaomiConnectionDiagnostics.onUnsent3Evidence(CMD_DND_STATUS,
                        dndStatusDetail(cmd));
                return XiaomiRobustnessPolicy.HandleResult.HANDLED;
            case CMD_MISC_SETTING_SET:
                LOG.debug("Got misc setting set ack, status={}", cmd.getStatus());
                XiaomiConnectionDiagnostics.onUnsent3Evidence(CMD_MISC_SETTING_SET,
                        "ack status=" + (cmd.hasStatus() ? cmd.getStatus() : -1)
                                + " hasMiscSettingSet=" + (cmd.hasSystem()
                                        && cmd.getSystem().hasMiscSettingSet()));
                return XiaomiRobustnessPolicy.HandleResult.HANDLED;
            case CMD_MISC_SETTING_GET:
                // Record only. This request is never sent by this code (the
                // setting number rests on a proto comment), and a response
                // must not change stored preferences such as wearing mode.
                LOG.debug("Got misc setting get response, hasMiscSettingSet={}",
                        cmd.hasSystem() && cmd.getSystem().hasMiscSettingSet());
                if (!(cmd.hasSystem() && cmd.getSystem().hasMiscSettingSet())) return XiaomiRobustnessPolicy.HandleResult.DROPPED_MISSING_REQUIRED;
                recordMiscSettingNotes(cmd.getSystem().getMiscSettingSet(),
                        CMD_MISC_SETTING_GET);
                return XiaomiRobustnessPolicy.HandleResult.HANDLED;
            case CMD_RAISE_TO_WAKE_GET:
            case CMD_RAISE_TO_WAKE_SET:
                // Record only (proto-comment numbers, never sent).
                // The set neighbour is also counted as a watched
                // unknown by the dispatcher.
                if (!(cmd.hasSystem() && cmd.getSystem().hasRaiseToWake())) {
                    XiaomiConnectionDiagnostics.onUnsent3Evidence(cmd.getSubtype(),
                            "raiseToWake absent hasSystem=" + cmd.hasSystem());
                    return XiaomiRobustnessPolicy.HandleResult.DROPPED_MISSING_REQUIRED;
                }
                final XiaomiSystem.RaiseToWake raise = cmd.getSystem().getRaiseToWake();
                XiaomiConnectionDiagnostics.note("raiseToWake mode="
                        + (raise.hasMode() ? raise.getMode() : -1)
                        + " start=" + raise.hasStart() + " end=" + raise.hasEnd());
                XiaomiConnectionDiagnostics.onUnsent3Evidence(cmd.getSubtype(),
                        raiseToWakeDetail(cmd, raise));
                return XiaomiRobustnessPolicy.HandleResult.HANDLED;
            case CMD_SIMPLE_WIDGETS_GET:
            case CMD_SIMPLE_WIDGETS_SET:
                // Record only (proto-comment numbers, never sent).
                // The set neighbour is also counted as a watched
                // unknown by the dispatcher.
                if (!(cmd.hasSystem() && cmd.getSystem().hasSimpleWidgets())) {
                    XiaomiConnectionDiagnostics.onUnsent3Evidence(cmd.getSubtype(),
                            "simpleWidgets absent hasSystem=" + cmd.hasSystem());
                    return XiaomiRobustnessPolicy.HandleResult.DROPPED_MISSING_REQUIRED;
                }
                XiaomiConnectionDiagnostics.note("simpleWidgets count="
                        + cmd.getSystem().getSimpleWidgets().getSimpleWidgetCount());
                XiaomiConnectionDiagnostics.onUnsent3Evidence(cmd.getSubtype(),
                        simpleWidgetsDetail(cmd.getSystem().getSimpleWidgets()));
                return XiaomiRobustnessPolicy.HandleResult.HANDLED;
            case CMD_CAMERA_REMOTE_GET:
                if (!(cmd.hasSystem() && cmd.getSystem().hasCamera())) return XiaomiRobustnessPolicy.HandleResult.DROPPED_MISSING_REQUIRED;
                handleCameraRemote(cmd.getSystem().getCamera());
                return XiaomiRobustnessPolicy.HandleResult.HANDLED;
            case CMD_CAMERA_REMOTE_SET:
                LOG.debug("Got camera remote set ack, status={}", cmd.getStatus());
                requestGetAfterSet("get camera remote", COMMAND_TYPE, CMD_CAMERA_REMOTE_GET);
                return XiaomiRobustnessPolicy.HandleResult.HANDLED;
            case CMD_PASSWORD_SET:
                LOG.debug("Got password set ack, status={}", cmd.getStatus());
                requestGetAfterSet("get password", COMMAND_TYPE, CMD_PASSWORD_GET);
                return XiaomiRobustnessPolicy.HandleResult.HANDLED;
            case CMD_DISPLAY_ITEMS_SET:
                LOG.debug("Got display items set ack, status={}", cmd.getStatus());
                requestGetAfterSet("get display items", COMMAND_TYPE, CMD_DISPLAY_ITEMS_GET);
                return XiaomiRobustnessPolicy.HandleResult.HANDLED;
            case CMD_FIND_PHONE:
                if (!cmd.hasSystem()) return XiaomiRobustnessPolicy.HandleResult.DROPPED_MISSING_REQUIRED;
                if (cmd.hasSystem()) {
                    LOG.debug("Got find phone: {}", cmd.getSystem().getFindDevice());
                    final GBDeviceEventFindPhone findPhoneEvent = new GBDeviceEventFindPhone();
                    if (cmd.getSystem().getFindDevice() == 0) {
                        findPhoneEvent.event = GBDeviceEventFindPhone.Event.START;
                    } else {
                        findPhoneEvent.event = GBDeviceEventFindPhone.Event.STOP;
                    }
                    getSupport().evaluateGBDeviceEvent(findPhoneEvent);
                }
                return XiaomiRobustnessPolicy.HandleResult.HANDLED;
            case CMD_FIND_WATCH:
                if (!cmd.hasSystem()) return XiaomiRobustnessPolicy.HandleResult.DROPPED_MISSING_REQUIRED;
                if (cmd.hasSystem()) {
                    LOG.debug("Got find device: {}", cmd.getSystem().getFindDevice());
                    // Record only: there is no Gadgetbridge device event
                    // to mark the watch as found, so the response is
                    // counted here instead of being silently dropped.
                    XiaomiConnectionDiagnostics.event("find watch response value="
                            + cmd.getSystem().getFindDevice());
                }
                return XiaomiRobustnessPolicy.HandleResult.HANDLED;
            case CMD_DISPLAY_ITEMS_GET:
                if (!(cmd.hasSystem() && cmd.getSystem().hasDisplayItems() && cmd.getSystem().getDisplayItems().getDisplayItemCount() > 0)) return XiaomiRobustnessPolicy.HandleResult.DROPPED_MISSING_REQUIRED;
                handleDisplayItems(cmd.getSystem().getDisplayItems());
                return XiaomiRobustnessPolicy.HandleResult.HANDLED;
            case CMD_WORKOUT_TYPES_GET:
                if (!(cmd.hasSystem() && cmd.getSystem().hasWorkoutTypes())) return XiaomiRobustnessPolicy.HandleResult.DROPPED_MISSING_REQUIRED;
                handleWorkoutTypes(cmd.getSystem().getWorkoutTypes());
                return XiaomiRobustnessPolicy.HandleResult.HANDLED;
            case CMD_MISC_SETTING_SET_FROM_BAND:
                if (!(cmd.hasSystem() && cmd.getSystem().hasMiscSettingSet())) return XiaomiRobustnessPolicy.HandleResult.DROPPED_MISSING_REQUIRED;
                handleMiscSettingSet(cmd.getSystem().getMiscSettingSet());
                return XiaomiRobustnessPolicy.HandleResult.HANDLED;
            case CMD_SILENT_MODE_GET:
                handlePhoneSilentModeGet();
                return XiaomiRobustnessPolicy.HandleResult.HANDLED;
            case CMD_SILENT_MODE_SET_FROM_WATCH:
                if (!(cmd.hasSystem() && cmd.getSystem().hasPhoneSilentModeSet())) return XiaomiRobustnessPolicy.HandleResult.DROPPED_MISSING_REQUIRED;
                handlePhoneSilentModeSet(cmd.getSystem().getPhoneSilentModeSet());
                return XiaomiRobustnessPolicy.HandleResult.HANDLED;
            case CMD_WIDGET_SCREENS_GET:
                if (!(cmd.hasSystem() && cmd.getSystem().hasWidgetScreens() && cmd.getSystem().getWidgetScreens().getWidgetScreenCount() > 0)) return XiaomiRobustnessPolicy.HandleResult.DROPPED_MISSING_REQUIRED;
                handleWidgetScreens(cmd.getSystem().getWidgetScreens());
                return XiaomiRobustnessPolicy.HandleResult.HANDLED;
            case CMD_WIDGET_SCREENS_SET:
                LOG.debug("Got widget screens set ack, status={}", cmd.getStatus());
                requestGetAfterSet("get widgets", COMMAND_TYPE, CMD_WIDGET_SCREENS_GET);
                return XiaomiRobustnessPolicy.HandleResult.HANDLED;
            case CMD_WIDGET_PARTS_GET:
                if (!(cmd.hasSystem() && cmd.getSystem().hasWidgetParts() && cmd.getSystem().getWidgetParts().getWidgetPartCount() > 0)) return XiaomiRobustnessPolicy.HandleResult.DROPPED_MISSING_REQUIRED;
                handleWidgetParts(cmd.getSystem().getWidgetParts());
                return XiaomiRobustnessPolicy.HandleResult.HANDLED;
            case XiaomiVibrationManager.CMD_GET:
                if (!(cmd.hasSystem() && cmd.getSystem().hasVibrationPatterns())) return XiaomiRobustnessPolicy.HandleResult.DROPPED_MISSING_REQUIRED;
                return vibrationManager.handleCommand(cmd)
                        ? XiaomiRobustnessPolicy.HandleResult.HANDLED
                        : XiaomiRobustnessPolicy.HandleResult.UNKNOWN_SUBTYPE;
            case XiaomiVibrationManager.CMD_ADD:
            case XiaomiVibrationManager.CMD_REMOVE:
                if (!(cmd.hasSystem() && cmd.getSystem().hasVibrationPatternAck())) return XiaomiRobustnessPolicy.HandleResult.DROPPED_MISSING_REQUIRED;
                final boolean vibrationHandled = vibrationManager.handleCommand(cmd);
                if (vibrationHandled) {
                    requestGetAfterSet("get vibration patterns", COMMAND_TYPE, XiaomiVibrationManager.CMD_GET);
                }
                return vibrationHandled
                        ? XiaomiRobustnessPolicy.HandleResult.HANDLED
                        : XiaomiRobustnessPolicy.HandleResult.UNKNOWN_SUBTYPE;
            case CMD_DEVICE_STATE_GET:
                if (!(cmd.hasSystem() && cmd.getSystem().hasBasicDeviceState())) {
                    // Keep the existing battery fallback for an empty
                    // basic state, but do not count the empty
                    // response as handled or as a capability answer.
                    handleBasicDeviceState(null);
                    return XiaomiRobustnessPolicy.HandleResult.DROPPED_MISSING_REQUIRED;
                }
                handleBasicDeviceState(cmd.getSystem().getBasicDeviceState());
                return XiaomiRobustnessPolicy.HandleResult.HANDLED;
            case CMD_DEVICE_STATE:
                if (!(cmd.hasSystem() && cmd.getSystem().hasDeviceState())) return XiaomiRobustnessPolicy.HandleResult.DROPPED_MISSING_REQUIRED;
                handleDeviceState(cmd.getSystem().getDeviceState());
                return XiaomiRobustnessPolicy.HandleResult.HANDLED;
        }

        LOG.warn("Unknown system command {}", cmd.getSubtype());
        return XiaomiRobustnessPolicy.HandleResult.UNKNOWN_SUBTYPE;
    }

    @Override
    public boolean onSendConfiguration(final String config, final Prefs prefs) {
        switch (config) {
            case PREF_LIVE_REFRESH:
                refreshSettingsFromWatch();
                return true;
            case PREF_UNSENT3_PROBE:
                probeUnsent3();
                return true;
            case DeviceSettingsPreferenceConst.PREF_BATTERY_POLLING_ENABLE:
            case DeviceSettingsPreferenceConst.PREF_BATTERY_POLLING_INTERVAL:
                rearmBatteryStateRequestTimer();
                break;
            case DeviceSettingsPreferenceConst.PREF_WEARMODE:
                setWearMode();
                return true;
            case DeviceSettingsPreferenceConst.PREF_CAMERA_REMOTE:
                setCameraRemoteConfig();
                return true;
            case DeviceSettingsPreferenceConst.PREF_LANGUAGE:
                setLanguage();
                return true;
            case DeviceSettingsPreferenceConst.PREF_TIMEFORMAT:
                setCurrentTime();
                return true;
            case PasswordCapabilityImpl.PREF_PASSWORD_ENABLED:
            case PasswordCapabilityImpl.PREF_PASSWORD:
                setPassword();
                return true;
            case HuamiConst.PREF_DISPLAY_ITEMS_SORTABLE:
                setDisplayItems();
                return true;
            case DeviceSettingsPreferenceConst.PREF_WIDGETS:
                setWidgets();
                return true;
            case XiaomiVibrationManager.PREF_REFRESH:
            case XiaomiVibrationManager.PREF_ADD:
            case XiaomiVibrationManager.PREF_REMOVE:
                return vibrationManager.onSendConfiguration(config);
        }

        return super.onSendConfiguration(config, prefs);
    }

    public void setLanguage() {
        String localeString = GBApplication.getDeviceSpecificSharedPrefs(getSupport().getDevice().getAddress()).getString(
                DeviceSettingsPreferenceConst.PREF_LANGUAGE, DeviceSettingsPreferenceConst.PREF_LANGUAGE_AUTO
        );
        if (DeviceSettingsPreferenceConst.PREF_LANGUAGE_AUTO.equals(localeString)) {
            String language = Locale.getDefault().getLanguage();
            String country = Locale.getDefault().getCountry();

            if (StringUtils.isNullOrEmpty(country)) {
                // sometimes country is null, no idea why, guess it.
                country = language;
            }
            localeString = language + "_" + country.toUpperCase(Locale.ROOT);
        }

        LOG.info("Set language: {}", localeString);

        getSupport().sendCommand(
                "set language",
                XiaomiProto.Command.newBuilder()
                        .setType(COMMAND_TYPE)
                        .setSubtype(CMD_LANGUAGE)
                        .setSystem(XiaomiSystem.System.newBuilder().setLanguage(
                                XiaomiSystem.Language.newBuilder().setCode(localeString.toLowerCase(Locale.ROOT))
                        ))
                        .build()
        );
    }

    public void setCurrentTime() {
        LOG.debug("Setting current time");

        final Calendar now = GregorianCalendar.getInstance();
        final TimeZone tz = TimeZone.getDefault();

        final String timeFormat = getDevicePrefs().getTimeFormat();
        final boolean is24hour = DeviceSettingsPreferenceConst.PREF_TIMEFORMAT_24H.equals(timeFormat);

        final var clock = XiaomiSystem.Clock.newBuilder()
                .setTime(WearCommon.Time.newBuilder()
                        .setHour(now.get(Calendar.HOUR_OF_DAY))
                        .setMinute(now.get(Calendar.MINUTE))
                        .setSecond(now.get(Calendar.SECOND))
                        .setMillisecond(now.get(Calendar.MILLISECOND))
                        .build())
                .setDate(WearCommon.Date.newBuilder()
                        .setYear(now.get(Calendar.YEAR))
                        .setMonth(now.get(Calendar.MONTH) + 1)
                        .setDay(now.get(Calendar.DATE))
                        .build())
                .setTimezone(WearCommon.TimeZone.newBuilder()
                        .setZoneOffset(((now.get(Calendar.ZONE_OFFSET) / 1000) / 60) / 15)
                        .setDstOffset(((now.get(Calendar.DST_OFFSET) / 1000) / 60) / 15)
                        .setName(tz.getID())
                        .build())
                .setIsNot24Hour(!is24hour)
                .build();

        getSupport().sendCommand(
                "set time",
                XiaomiProto.Command.newBuilder()
                        .setType(COMMAND_TYPE)
                        .setSubtype(CMD_CLOCK)
                        .setSystem(XiaomiSystem.System.newBuilder().setClock(clock).build())
                        .build()
        );
    }

    private void handleDeviceInfo(final XiaomiSystem.DeviceInfo deviceInfo) {
        LOG.debug("Got device info: fw={} hw={}", deviceInfo.getFirmware(), deviceInfo.getModel());
        XiaomiConnectionDiagnostics.onDeviceInfo(deviceInfo.getFirmware(), deviceInfo.getModel());

        final GBDeviceEventVersionInfo gbDeviceEventVersionInfo = new GBDeviceEventVersionInfo();
        gbDeviceEventVersionInfo.fwVersion = deviceInfo.getFirmware();
        //gbDeviceEventVersionInfo.fwVersion2 = "N/A";
        gbDeviceEventVersionInfo.hwVersion = deviceInfo.getModel();
        getSupport().evaluateGBDeviceEvent(gbDeviceEventVersionInfo);

        final GBDeviceEventUpdateDeviceInfo gbDeviceEventUpdateDeviceInfo = new GBDeviceEventUpdateDeviceInfo("SERIAL: ", deviceInfo.getSerialNumber());
        getSupport().evaluateGBDeviceEvent(gbDeviceEventUpdateDeviceInfo);
    }

    private BatteryState convertBatteryStateFromRawValue(int chargerState) {
        switch (chargerState) {
            case 1:
                return BatteryState.BATTERY_CHARGING;
            case 2:
            case 3:
                return BatteryState.BATTERY_NORMAL;
        }

        return BatteryState.UNKNOWN;
    }

    private void handleBattery(final XiaomiSystem.Battery battery) {
        LOG.debug("Got battery: {}", battery.getLevel());
        // Presence only; the last-charge timestamp itself is not recorded.
        XiaomiConnectionDiagnostics.note("battery lastCharge present=" + battery.hasLastCharge()
                + " timestampPresent=" + (battery.hasLastCharge()
                        && battery.getLastCharge().hasTimestampSeconds()));
        if (battery.hasLevel()) {
            onBatteryLevelReceived();
        }

        final GBDeviceEventBatteryInfo batteryInfo = new GBDeviceEventBatteryInfo();
        batteryInfo.batteryIndex = 0;
        batteryInfo.level = battery.getLevel();

        // currentBatteryState may already be set if the DeviceState message contained the field,
        // but since some models report their charger state through this message, we will update it
        // from here
        if (battery.hasState()) {
            currentBatteryState = convertBatteryStateFromRawValue(battery.getState());

            if (currentBatteryState == BatteryState.UNKNOWN) {
                LOG.warn("Unknown battery state {}", battery.getState());
            }
        }

        batteryInfo.state = currentBatteryState;
        getSupport().evaluateGBDeviceEvent(batteryInfo);

        // reset battery level request timer
        rearmBatteryStateRequestTimer();
    }

    private void setPassword() {
        final Prefs prefs = getDevicePrefs();

        final boolean passwordEnabled = prefs.getBoolean(PasswordCapabilityImpl.PREF_PASSWORD_ENABLED, false);
        final String password = prefs.getString(PasswordCapabilityImpl.PREF_PASSWORD, null);

        LOG.info("Setting password: {}, {}", passwordEnabled, password);

        if (password == null || password.isEmpty()) {
            LOG.warn("Invalid password: {}", password);
            return;
        }

        final var passwordBuilder = XiaomiSystem.Password.newBuilder()
                .setState(passwordEnabled ? 2 : 1)
                .setPassword(password);

        getSupport().sendCommand(
                "set password",
                XiaomiProto.Command.newBuilder()
                        .setType(COMMAND_TYPE)
                        .setSubtype(CMD_PASSWORD_SET)
                        .setSystem(XiaomiSystem.System.newBuilder().setPassword(passwordBuilder).build())
                        .build()
        );
    }

    private void handlePassword(final XiaomiSystem.Password password) {
        LOG.debug("Got device password");
        final GBDeviceEventUpdatePreferences eventUpdatePreferences = new GBDeviceEventUpdatePreferences(
                PasswordCapabilityImpl.PREF_PASSWORD_ENABLED,
                password.getState() == 2
        );
        if (password.hasPassword()) {
            eventUpdatePreferences.withPreference(
                    PasswordCapabilityImpl.PREF_PASSWORD,
                    password.getPassword()
            );
        }
        eventUpdatePreferences.withPreference(
                XiaomiPreferences.FEAT_PASSWORD,
                true
        );

        getSupport().evaluateGBDeviceEvent(eventUpdatePreferences);
    }

    // --- Unsent-3 record-only evidence details -------------------
    // Numeric skeleton only. The protobuf lite runtime exposes no
    // unknown-field accessor, so each detail carries the
    // sub-message serialized size instead: an extra field the
    // proto does not declare (for example a sensitivity value)
    // shows up as a size the known fields cannot account for.

    /** Unknown fields of the system message as field:wire:length
     * triples (numbers and lengths only, never values). */
    private static java.util.List<String> cmdSystemUnknown(
            final XiaomiProto.Command cmd) {
        final java.util.List<String> triples = new java.util.ArrayList<>();
        if (cmd == null || !cmd.hasSystem()) return triples;
        final com.google.protobuf.UnknownFieldSet unknown =
                cmd.getSystem().getUnknownFields();
        for (final java.util.Map.Entry<Integer,
                com.google.protobuf.UnknownFieldSet.Field> e
                : unknown.asMap().entrySet()) {
            final com.google.protobuf.UnknownFieldSet.Field f = e.getValue();
            for (final Object v : f.getVarintList())
                triples.add(e.getKey() + ":0:1");
            for (final Object v : f.getFixed32List())
                triples.add(e.getKey() + ":5:4");
            for (final Object v : f.getFixed64List())
                triples.add(e.getKey() + ":1:8");
            for (final com.google.protobuf.ByteString v
                    : f.getLengthDelimitedList())
                triples.add(e.getKey() + ":2:" + v.size());
            for (final com.google.protobuf.UnknownFieldSet v
                    : f.getGroupList())
                triples.add(e.getKey() + ":3:" + v.getSerializedSize());
        }
        return triples;
    }

    private static String unknownSkeleton(
            final java.util.List<String> triples) {
        return XiaomiConnectionDiagnostics.unknownFieldSkeleton(triples);
    }

    private static String dndStatusDetail(final XiaomiProto.Command cmd) {
        final XiaomiSystem.System system = cmd.getSystem();
        return "hasDndStatus=" + system.hasDndStatus()
                + " status=" + (system.hasDndStatus()
                        && system.getDndStatus().hasStatus()
                        ? system.getDndStatus().getStatus() : -1)
                + " cmdStatus=" + (cmd.hasStatus() ? cmd.getStatus() : -1)
                + " bytes=" + (system.hasDndStatus()
                        ? system.getDndStatus().getSerializedSize() : -1);
    }

    private static String raiseToWakeDetail(final XiaomiProto.Command cmd,
                                            final XiaomiSystem.RaiseToWake raise) {
        return "mode=" + (raise.hasMode() ? raise.getMode() : -1)
                + " start=" + (raise.hasStart()
                        ? raise.getStart().getHour() + ":" + raise.getStart().getMinute()
                        : "absent")
                + " end=" + (raise.hasEnd()
                        ? raise.getEnd().getHour() + ":" + raise.getEnd().getMinute()
                        : "absent")
                + " sensitivity=" + (raise.hasSensitivity()
                        ? raise.getSensitivity() : -1)
                + " bytes=" + raise.getSerializedSize()
                + " " + unknownSkeleton(cmdSystemUnknown(cmd));
    }

    private static String simpleWidgetsDetail(final XiaomiSystem.SimpleWidgets sw) {
        final StringBuilder sb = new StringBuilder("count=")
                .append(sw.getSimpleWidgetCount())
                .append(" unk2=").append(sw.hasUnk2() ? sw.getUnk2() : -1)
                .append(" unk3=").append(sw.hasUnk3() ? sw.getUnk3() : -1)
                .append(" items=");
        for (int i = 0; i < sw.getSimpleWidgetCount() && i < 30; i++) {
            final XiaomiSystem.SimpleWidget w = sw.getSimpleWidget(i);
            if (i > 0) sb.append('/');
            sb.append(w.hasUnk1() ? w.getUnk1() : -1).append(':')
                    .append(w.hasEnabled() ? (w.getEnabled() ? 1 : 0) : -1).append(':')
                    .append(w.hasUnk3() ? w.getUnk3() : -1)
                    .append(':').append(w.getSerializedSize());
        }
        if (sw.getSimpleWidgetCount() > 30) sb.append("/more");
        return sb.append(" bytes=").append(sw.getSerializedSize()).toString();
    }

    /** Phone-side DND environment, recorded once per connection
     * so a missing DND-sync report can be told apart from the
     * phone side being unable to sync (Android version,
     * notification-policy access, current interruption filter).
     * Numbers and flags only. */
    private void recordPhoneDndEnvironment() {
        try {
            final NotificationManager nm = (NotificationManager) getSupport()
                    .getContext().getSystemService(Context.NOTIFICATION_SERVICE);
            XiaomiConnectionDiagnostics.onUnsent3Evidence(-1,
                    "phoneEnv sdk=" + Build.VERSION.SDK_INT
                            + " policyAccess=" + (nm != null
                                    && nm.isNotificationPolicyAccessGranted() ? 1 : 0)
                            + " interruptionFilter=" + (nm != null
                                    ? nm.getCurrentInterruptionFilter() : -1));
        } catch (final Exception e) {
            LOG.debug("Could not record phone DND environment", e);
        }
    }

    /** Diagnostics notes only: presence and numeric values, no settings change.
     * The source subtype (misc get 14 vs from-band 42) is recorded with
     * the evidence, so the origin of a DND-sync value stays visible. */
    private void recordMiscSettingNotes(final XiaomiSystem.MiscSettingSet miscSettingSet,
                                        final int sourceSubtype) {
        XiaomiConnectionDiagnostics.onUnsent3Evidence(sourceSubtype,
                "misc dndSync=" + (miscSettingSet.hasDndSync()
                        ? String.valueOf(miscSettingSet.getDndSync().hasEnabled()
                                ? miscSettingSet.getDndSync().getEnabled() : -1)
                        : "absent")
                        + " wearingMode=" + miscSettingSet.hasWearingMode()
                        + " miscNotif=" + miscSettingSet.hasMiscNotificationSettings()
                        + " bytes=" + miscSettingSet.getSerializedSize());
        if (miscSettingSet.hasDndSync()) {
            XiaomiConnectionDiagnostics.note("dndSync enabled="
                    + (miscSettingSet.getDndSync().hasEnabled()
                            ? miscSettingSet.getDndSync().getEnabled() : -1));
        }
        if (miscSettingSet.hasWearingMode()) {
            XiaomiConnectionDiagnostics.note("miscSetting wearingMode present=true");
        }
        if (miscSettingSet.hasMiscNotificationSettings()) {
            // Record only: there is no Gadgetbridge preference for these
            // yet, and the matching GET is never sent (proto comment
            // only), so values are noted, never reflected or re-read.
            final XiaomiSystem.MiscNotificationSettings misc = miscSettingSet.getMiscNotificationSettings();
            XiaomiConnectionDiagnostics.note("miscNotificationSettings wakeScreen="
                    + (misc.hasWakeScreen() ? misc.getWakeScreen() : -1)
                    + " onlyWhenPhoneLocked="
                    + (misc.hasOnlyWhenPhoneLocked() ? misc.getOnlyWhenPhoneLocked() : -1)
                    + " onlyWhenWorn="
                    + (misc.hasOnlyWhenWorn() ? misc.getOnlyWhenWorn() : -1));
        }
    }

    /** Re-fetch existing settings GETs on settings-screen entry, throttled. */
    private void refreshSettingsFromWatch() {
        if (!shouldRefreshSettings()) {
            return;
        }
        getSupport().sendCommand("get password", COMMAND_TYPE, CMD_PASSWORD_GET);
        getSupport().sendCommand("get display items", COMMAND_TYPE, CMD_DISPLAY_ITEMS_GET);
        getSupport().sendCommand("get camera remote", COMMAND_TYPE, CMD_CAMERA_REMOTE_GET);
        getSupport().sendCommand("get widgets", COMMAND_TYPE, CMD_WIDGET_SCREENS_GET);
        getSupport().sendCommand("get widget parts", COMMAND_TYPE, CMD_WIDGET_PARTS_GET);
        getSupport().sendCommand("get workout types", COMMAND_TYPE, CMD_WORKOUT_TYPES_GET);
    }

    /**
     * Explicit, user-tapped probe of the four proto-comment GETs.
     * Read-only: DND sync is asked as misc setting 2 (the same
     * misc-setting mechanism the wearing-mode SET already uses),
     * raise to wake and simple widgets as empty GETs like the
     * other config GETs. Responses are recorded by the existing
     * handlers only; nothing is set and no preference changes.
     */
    private void probeUnsent3() {
        XiaomiConnectionDiagnostics.onUnsent3Evidence(-2,
                "probe sent dndSyncGet raiseToWakeGet simpleWidgetsGet appLayoutGet");
        getSupport().sendCommand(
                "probe dnd sync",
                XiaomiProto.Command.newBuilder()
                        .setType(COMMAND_TYPE)
                        .setSubtype(CMD_MISC_SETTING_GET)
                        .setSystem(XiaomiSystem.System.newBuilder()
                                .setMiscSettingGet(
                                        XiaomiSystem.MiscSettingGet.newBuilder()
                                                .setSetting(2)))
                        .build());
        getSupport().sendCommand("probe raise to wake",
                COMMAND_TYPE, CMD_RAISE_TO_WAKE_GET);
        getSupport().sendCommand("probe simple widgets",
                COMMAND_TYPE, CMD_SIMPLE_WIDGETS_GET);
        getSupport().sendCommand("probe app layout",
                COMMAND_TYPE, CMD_APP_LAYOUT_GET);
    }

    private void handleMiscSettingSet(final XiaomiSystem.MiscSettingSet miscSettingSet) {
        LOG.debug("Got misc setting set");

        final GBDeviceEventUpdatePreferences eventUpdatePreferences = new GBDeviceEventUpdatePreferences();

        recordMiscSettingNotes(miscSettingSet, CMD_MISC_SETTING_SET_FROM_BAND);

        if (miscSettingSet.hasWearingMode()) {
            final String wearMode;

            switch (miscSettingSet.getWearingMode().getMode()) {
                case 0:
                    wearMode = "band";
                    break;
                case 1:
                    wearMode = "pebble";
                    break;
                case 2:
                    wearMode = "necklace";
                    break;
                default:
                    wearMode = null;
                    LOG.warn("Unknown wear mode {}", miscSettingSet.getWearingMode().getMode());
                    break;
            }

            eventUpdatePreferences.withPreference(XiaomiPreferences.FEAT_WEAR_MODE, wearMode != null)
                    .withPreference(DeviceSettingsPreferenceConst.PREF_WEARMODE, wearMode);
        }

        getSupport().evaluateGBDeviceEvent(eventUpdatePreferences);
    }

    private void setWearMode() {
        final String wearMode = getDevicePrefs().getString(DeviceSettingsPreferenceConst.PREF_WEARMODE, "band");

        LOG.debug("Set wear mode to {}", wearMode);

        final int wearModeInt;

        if ("band".equals(wearMode)) {
            wearModeInt = 0;
        } else if ("pebble".equals(wearMode)) {
            wearModeInt = 1;
        } else if ("necklace".equals(wearMode)) {
            wearModeInt = 2;
        } else {
            LOG.warn("Unknown wear mode {}", wearMode);
            return;
        }

        getSupport().sendCommand(
                "set wear mode",
                XiaomiProto.Command.newBuilder()
                        .setType(COMMAND_TYPE)
                        .setSubtype(CMD_MISC_SETTING_SET)
                        .setSystem(XiaomiSystem.System.newBuilder().setMiscSettingSet(
                                XiaomiSystem.MiscSettingSet.newBuilder().setWearingMode(
                                        XiaomiSystem.WearingMode.newBuilder().setMode(wearModeInt)
                                )
                        ))
                        .build()
        );
    }

    private void handleCameraRemote(final XiaomiSystem.Camera camera) {
        LOG.debug("Got camera remote enabled={}", camera.getEnabled());

        final GBDeviceEventUpdatePreferences eventUpdatePreferences = new GBDeviceEventUpdatePreferences()
                .withPreference(XiaomiPreferences.FEAT_CAMERA_REMOTE, true)
                .withPreference(DeviceSettingsPreferenceConst.PREF_CAMERA_REMOTE, camera.getEnabled());

        getSupport().evaluateGBDeviceEvent(eventUpdatePreferences);
    }

    private void setCameraRemoteConfig() {
        final boolean enabled = getDevicePrefs().getBoolean(DeviceSettingsPreferenceConst.PREF_CAMERA_REMOTE, false);

        LOG.debug("Set camera remote enabled={}", enabled);

        getSupport().sendCommand(
                "set camera remote",
                XiaomiProto.Command.newBuilder()
                        .setType(COMMAND_TYPE)
                        .setSubtype(CMD_CAMERA_REMOTE_SET)
                        .setSystem(XiaomiSystem.System.newBuilder().setCamera(
                                XiaomiSystem.Camera.newBuilder().setEnabled(enabled)
                        ))
                        .build()
        );
    }

    private void setDisplayItems() {
        final Prefs prefs = getDevicePrefs();
        final List<String> allScreens = new ArrayList<>(prefs.getList(DeviceSettingsUtils.getPrefPossibleValuesKey(HuamiConst.PREF_DISPLAY_ITEMS_SORTABLE), Collections.emptyList()));
        final List<String> allLabels = new ArrayList<>(prefs.getList(DeviceSettingsUtils.getPrefPossibleValueLabelsKey(HuamiConst.PREF_DISPLAY_ITEMS_SORTABLE), Collections.emptyList()));
        final List<String> enabledScreens = new ArrayList<>(prefs.getList(HuamiConst.PREF_DISPLAY_ITEMS_SORTABLE, Collections.emptyList()));
        final String settingsCode = prefs.getString(PREF_SETTINGS_DISPLAY_ITEM_CODE, null);

        if (allScreens.isEmpty()) {
            LOG.warn("No list of all screens");
            return;
        }

        if (allScreens.size() != allLabels.size()) {
            LOG.warn(
                    "Mismatched allScreens ({}) and allLabels ({}) sizes - this should never happen",
                    allScreens.size(),
                    allLabels.size()
            );
            return;
        }

        final Map<String, String> labelsMap = new HashMap<>();
        for (int i = 0; i < allScreens.size(); i++) {
            labelsMap.put(allScreens.get(i), allLabels.get(i));
        }

        LOG.debug("Setting display items: {}", enabledScreens);

        if (settingsCode != null && !enabledScreens.contains(settingsCode)) {
            enabledScreens.add(settingsCode);
        }

        boolean inMoreSection = false;
        final var displayItems = XiaomiSystem.DisplayItems.newBuilder();
        for (final String enabledScreen : enabledScreens) {
            if (enabledScreen.equals("more")) {
                inMoreSection = true;
                continue;
            }
            if (labelsMap.get(enabledScreen) == null) {
                continue;
            }

            final var displayItem = XiaomiSystem.DisplayItem.newBuilder()
                    .setCode(enabledScreen)
                    .setName(labelsMap.get(enabledScreen))
                    .setUnknown5(1);

            if (inMoreSection) {
                displayItem.setInMoreSection(true);
            }

            if (enabledScreen.equals(settingsCode)) {
                displayItem.setIsSettings(1);
            }

            displayItems.addDisplayItem(displayItem);
        }

        for (final String screen : allScreens) {
            if (enabledScreens.contains(screen)) {
                continue;
            }

            final var displayItem = XiaomiSystem.DisplayItem.newBuilder()
                    .setCode(screen)
                    .setName(labelsMap.get(screen))
                    .setDisabled(true)
                    .setUnknown5(1);

            displayItems.addDisplayItem(displayItem);
        }

        getSupport().sendCommand(
                "set display items",
                XiaomiProto.Command.newBuilder()
                        .setType(COMMAND_TYPE)
                        .setSubtype(CMD_DISPLAY_ITEMS_SET)
                        .setSystem(XiaomiSystem.System.newBuilder().setDisplayItems(displayItems))
                        .build()
        );
    }

    private void handleDisplayItems(final XiaomiSystem.DisplayItems displayItems) {
        LOG.debug("Got {} display items", displayItems.getDisplayItemCount());

        final List<String> allScreens = new ArrayList<>();
        final List<String> allScreensLabels = new ArrayList<>();
        final List<String> mainScreens = new ArrayList<>();
        final List<String> moreScreens = new ArrayList<>();
        String settingsCode = null;
        for (final var displayItem : displayItems.getDisplayItemList()) {
            allScreens.add(displayItem.getCode());
            allScreensLabels.add(displayItem.getName().replace(",", ""));
            if (!displayItem.getDisabled()) {
                if (displayItem.getInMoreSection()) {
                    moreScreens.add(displayItem.getCode());
                } else {
                    mainScreens.add(displayItem.getCode());
                }
            }

            if (displayItem.getIsSettings() == 1) {
                settingsCode = displayItem.getCode();
            }
        }

        final List<String> enabledScreens = new ArrayList<>(mainScreens);
        if (!moreScreens.isEmpty()) {
            enabledScreens.add("more");
            enabledScreens.addAll(moreScreens);
        }

        allScreens.add("more");
        allScreensLabels.add(getSupport().getContext().getString(R.string.menuitem_more));

        final String allScreensPrefValue = StringUtils.join(",", allScreens.toArray(new String[0])).toString();
        final String allScreensLabelsPrefValue = StringUtils.join(",", allScreensLabels.toArray(new String[0])).toString();
        final String prefValue = StringUtils.join(",", enabledScreens.toArray(new String[0])).toString();

        recordDisplayItemsSummary(displayItems);
        final GBDeviceEventUpdatePreferences eventUpdatePreferences = new GBDeviceEventUpdatePreferences()
                .withPreference(XiaomiPreferences.FEAT_DISPLAY_ITEMS, displayItems.getDisplayItemCount() > 0)
                .withPreference(DeviceSettingsUtils.getPrefPossibleValuesKey(HuamiConst.PREF_DISPLAY_ITEMS_SORTABLE), allScreensPrefValue)
                .withPreference(DeviceSettingsUtils.getPrefPossibleValueLabelsKey(HuamiConst.PREF_DISPLAY_ITEMS_SORTABLE), allScreensLabelsPrefValue)
                .withPreference(PREF_SETTINGS_DISPLAY_ITEM_CODE, settingsCode)
                .withPreference(HuamiConst.PREF_DISPLAY_ITEMS_SORTABLE, prefValue);

        getSupport().evaluateGBDeviceEvent(eventUpdatePreferences);
    }

    /** App codes recorded per display item are capped at this
     * many characters (plus a "~length" marker when cut), so a
     * watch reporting very long codes cannot grow the persisted
     * diagnostics record without limit. */
    static final int DISPLAY_CODE_MAX_CHARS = 32;

    static String boundedDisplayCode(final String code) {
        if (code == null || code.isEmpty()) return "?";
        // Keep the summary parseable: separators become '_'.
        final String clean = code.replaceAll("[;|/:\\s]", "_");
        return clean.length() <= DISPLAY_CODE_MAX_CHARS ? clean
                : clean.substring(0, DISPLAY_CODE_MAX_CHARS)
                        + "~" + clean.length();
    }

    /** Latest-only layout summary (record only): counts, flags
     * and app codes in order; names are never recorded. */
    private void recordDisplayItemsSummary(final XiaomiSystem.DisplayItems displayItems) {
        XiaomiConnectionDiagnostics.onLayoutSummary(
                displayItemsSummary(displayItems));
    }

    static String displayItemsSummary(final XiaomiSystem.DisplayItems displayItems) {
        int disabled = 0, inMore = 0, settings = 0;
        final StringBuilder codes = new StringBuilder();
        for (int i = 0; i < displayItems.getDisplayItemCount(); i++) {
            final XiaomiSystem.DisplayItem item = displayItems.getDisplayItem(i);
            if (item.hasDisabled() && item.getDisabled()) disabled++;
            if (item.hasInMoreSection() && item.getInMoreSection()) inMore++;
            if (item.hasIsSettings() && item.getIsSettings() == 1) settings++;
            if (i < 40) {
                if (codes.length() > 0) codes.append('/');
                codes.append(item.hasCode() ? boundedDisplayCode(item.getCode()) : "?")
                        .append(':').append(item.hasDisabled() && item.getDisabled() ? 0 : 1)
                        .append(':').append(item.hasInMoreSection() && item.getInMoreSection() ? 1 : 0)
                        .append(':').append(item.hasUnknown5() ? item.getUnknown5() : -1);
            }
        }
        return "displayItems count="
                + displayItems.getDisplayItemCount() + " disabled=" + disabled
                + " inMore=" + inMore + " settings=" + settings
                + " bytes=" + displayItems.getSerializedSize()
                + " codes=" + codes;
    }

    private void handleWorkoutTypes(final XiaomiSystem.WorkoutTypes workoutTypes) {
        LOG.debug("Got {} workout types", workoutTypes.getWorkoutTypeCount());

        final List<String> codes = new ArrayList<>(workoutTypes.getWorkoutTypeCount());
        for (final XiaomiSystem.WorkoutType workoutType : workoutTypes.getWorkoutTypeList()) {
            codes.add(String.valueOf(workoutType.getType()));
        }

        XiaomiConnectionDiagnostics.onWorkoutTypes(TextUtils.join(",", codes));
        XiaomiConnectionDiagnostics.note("workoutTypes count=" + codes.size());
        final GBDeviceEventUpdatePreferences eventUpdatePreferences = new GBDeviceEventUpdatePreferences()
                .withPreference(XiaomiPreferences.PREF_WORKOUT_TYPES, TextUtils.join(",", codes));

        getSupport().evaluateGBDeviceEvent(eventUpdatePreferences);
    }

    private void handleWearingState(int newStateValue) {
        WearingState newState;

        switch (newStateValue) {
            case 1:
                newState = WearingState.WEARING;
                break;
            case 2:
                newState = WearingState.NOT_WEARING;
                break;
            default:
                LOG.warn("Unknown wearing state {}", newStateValue);
                return;
        }

        LOG.debug("Current wearing state = {}, new wearing state = {}", currentWearingState, newState);

        if (currentWearingState != WearingState.UNKNOWN && currentWearingState != newState) {
            GBDeviceEventWearState event = new GBDeviceEventWearState(newState);
            getSupport().evaluateGBDeviceEvent(event);
        }

        currentWearingState = newState;
    }

    private void handleSleepDetectionState(int newStateValue) {
        SleepState newState;

        switch (newStateValue) {
            case 1:
                newState = SleepState.ASLEEP;
                break;
            case 2:
                newState = SleepState.AWAKE;
                break;
            default:
                LOG.warn("Unknown sleep detection state {}", newStateValue);
                return;
        }

        LOG.debug("Current sleep detection state = {}, new sleep detection state = {}", currentSleepDetectionState, newState);

        if (currentSleepDetectionState != SleepState.UNKNOWN && currentSleepDetectionState != newState) {
            GBDeviceEventSleepStateDetection event = new GBDeviceEventSleepStateDetection(newState);
            getSupport().evaluateGBDeviceEvent(event);
        }

        currentSleepDetectionState = newState;
    }

    public void handlePhoneSilentModeGet() {
        LOG.debug("Watch requested phone silent mode");
        sendPhoneSilentMode(SilentMode.isPhoneInSilenceMode(getSupport().getDevice().getAddress()));
    }

    public void handlePhoneSilentModeSet(final XiaomiSystem.PhoneSilentModeSet phoneSilentModeSet) {
        final boolean silent = phoneSilentModeSet.getPhoneSilentMode().getSilent();

        LOG.debug("Set phone silent mode = {}", silent);
        SilentMode.setPhoneSilentMode(getSupport().getDevice().getAddress(), silent);
    }

    private void sendPhoneSilentMode(final boolean enabled) {
        getSupport().sendCommand(
                "send phone silent mode = " + enabled,
                XiaomiProto.Command.newBuilder()
                        .setType(COMMAND_TYPE)
                        .setSubtype(CMD_SILENT_MODE_SET_FROM_PHONE)
                        .setSystem(XiaomiSystem.System.newBuilder().setPhoneSilentModeSet(
                                XiaomiSystem.PhoneSilentModeSet.newBuilder().setPhoneSilentMode(
                                        XiaomiSystem.PhoneSilentMode.newBuilder().setSilent(enabled)
                                )
                        ))
                        .build()
        );
    }

    public void handleBasicDeviceState(XiaomiSystem.BasicDeviceState deviceState) {
        LOG.debug("Got basic device state: {}", deviceState);

        if (null == deviceState) {
            LOG.warn("Got null for BasicDeviceState, requesting battery state and returning");
            getSupport().sendCommand("request battery state", COMMAND_TYPE, CMD_BATTERY);
            return;
        }

        // If we got basic device state, we support device actions
        final GBDeviceEventUpdatePreferences eventUpdatePreferences = new GBDeviceEventUpdatePreferences(
                XiaomiPreferences.FEAT_DEVICE_ACTIONS,
                true
        );
        getSupport().evaluateGBDeviceEvent(eventUpdatePreferences);

        // handle battery info from message
        {
            BatteryState newBatteryState = deviceState.getIsCharging() ? BatteryState.BATTERY_CHARGING : BatteryState.BATTERY_NORMAL;
            LOG.debug("Previous charging state: {}, new charging state: {}", currentBatteryState, newBatteryState);

            currentBatteryState = newBatteryState;

            // if the device state did not have a battery level, request it from the device through other means.
            // the battery state is now cached, so that it can be used when another response with battery level is received.
            if (!deviceState.hasBatteryLevel()) {
                getSupport().sendCommand("request battery state", COMMAND_TYPE, CMD_BATTERY);
            } else {
                onBatteryLevelReceived();
                GBDeviceEventBatteryInfo event = new GBDeviceEventBatteryInfo();
                event.batteryIndex = 0;
                event.state = newBatteryState;
                event.level = deviceState.getBatteryLevel();
                getSupport().evaluateGBDeviceEvent(event);
            }
        }

        // handle sleep state from message
        {
            SleepState newSleepState = deviceState.getIsUserAsleep() ? SleepState.ASLEEP : SleepState.AWAKE;
            LOG.debug("Previous sleep state: {}, new sleep state: {}", currentSleepDetectionState, newSleepState);

            // send event if the previous state is known and the new state is different from cached
            if (currentSleepDetectionState != SleepState.UNKNOWN && currentSleepDetectionState != newSleepState) {
                GBDeviceEventSleepStateDetection event = new GBDeviceEventSleepStateDetection(newSleepState);
                getSupport().evaluateGBDeviceEvent(event);
            }

            currentSleepDetectionState = newSleepState;
        }

        // handle wearing state from message
        {
            WearingState newWearingState = deviceState.getIsWorn() ? WearingState.WEARING : WearingState.NOT_WEARING;
            LOG.debug("Previous wearing state: {}, new wearing state: {}", currentWearingState, newWearingState);

            if (currentWearingState != WearingState.UNKNOWN && currentWearingState != newWearingState) {
                GBDeviceEventWearState event = new GBDeviceEventWearState(newWearingState);
                getSupport().evaluateGBDeviceEvent(event);
            }

            currentWearingState = newWearingState;
        }

        // TODO: handle activity state

        // reset battery level refresh timer
        rearmBatteryStateRequestTimer();
    }

    public void handleDeviceState(XiaomiSystem.DeviceState deviceState) {
        LOG.debug("Got device state: {}", deviceState);

        if (null == deviceState) {
            LOG.warn("Got null for DeviceState, requesting battery state and returning");
            getSupport().sendCommand("request battery state", COMMAND_TYPE, CMD_BATTERY);
            return;
        }

        if (deviceState.hasWearingState()) {
            handleWearingState(deviceState.getWearingState());
        }

        // The charger state of some devices can only be known when listening for device status
        // updates. If available, this state will be cached here and updated in the GBDevice upon
        // the next retrieval of the battery level
        if (deviceState.hasChargingState()) {
            BatteryState newBatteryState = convertBatteryStateFromRawValue(deviceState.getChargingState());

            LOG.debug("Current battery state = {}, new battery state = {}", currentBatteryState, newBatteryState);

            if (currentBatteryState != newBatteryState) {
                currentBatteryState = newBatteryState;
            }
        }

        if (deviceState.hasSleepState()) {
            handleSleepDetectionState(deviceState.getSleepState());
        }

        // Presence only: warning/activity semantics are not evidenced,
        // so neither value is processed or recorded.
        XiaomiConnectionDiagnostics.note("deviceState activityPresent=" + deviceState.hasActivityState()
                + " warningPresent=" + deviceState.hasWarningState());

        // request battery state to request battery level and charger state on supported models
        getSupport().sendCommand("request battery state", COMMAND_TYPE, CMD_BATTERY);
    }

    /** Latest-only layout summary (record only): screen ids,
     * layouts and part counts; titles and app ids are never
     * recorded. */
    private void recordWidgetScreensSummary(final XiaomiSystem.WidgetScreens widgetScreens) {
        final StringBuilder screens = new StringBuilder();
        for (int i = 0; i < widgetScreens.getWidgetScreenCount() && i < 20; i++) {
            final XiaomiSystem.WidgetScreen screen = widgetScreens.getWidgetScreen(i);
            if (i > 0) screens.append('/');
            screens.append(screen.hasId() ? screen.getId() : -1).append(':')
                    .append(screen.hasLayout() ? screen.getLayout() : -1).append(':')
                    .append(screen.getWidgetPartCount());
        }
        final String caps = widgetScreens.hasWidgetsCapabilities()
                ? " min=" + (widgetScreens.getWidgetsCapabilities().hasMinWidgets()
                        ? widgetScreens.getWidgetsCapabilities().getMinWidgets() : -1)
                        + " max=" + (widgetScreens.getWidgetsCapabilities().hasMaxWidgets()
                        ? widgetScreens.getWidgetsCapabilities().getMaxWidgets() : -1)
                        + " layoutStyles=" + (widgetScreens.getWidgetsCapabilities()
                                .hasSupportedLayoutStyles()
                                ? widgetScreens.getWidgetsCapabilities()
                                        .getSupportedLayoutStyles() : -1)
                : " caps=absent";
        XiaomiConnectionDiagnostics.onLayoutSummary("widgetScreens count="
                + widgetScreens.getWidgetScreenCount()
                + " isFullList=" + (widgetScreens.hasIsFullList()
                        ? widgetScreens.getIsFullList() : -1)
                + caps + " bytes=" + widgetScreens.getSerializedSize()
                + " screens=" + screens);
    }

    private void handleWidgetScreens(final XiaomiSystem.WidgetScreens widgetScreens) {
        LOG.debug("Got {} widget screens", widgetScreens.getWidgetScreenCount());
        recordWidgetScreensSummary(widgetScreens);
        final GBDeviceEventUpdatePreferences eventUpdatePreferences = new GBDeviceEventUpdatePreferences()
                // FIXME we're just persisting the protobuf bytes - probably not a good idea
                .withPreference(XiaomiPreferences.PREF_WIDGET_SCREENS, GB.hexdump(widgetScreens.toByteArray()));

        getSupport().evaluateGBDeviceEvent(eventUpdatePreferences);
    }

    private void handleWidgetParts(final XiaomiSystem.WidgetParts widgetParts) {
        LOG.debug("Got {} widget parts", widgetParts.getWidgetPartCount());
        final GBDeviceEventUpdatePreferences eventUpdatePreferences = new GBDeviceEventUpdatePreferences()
                .withPreference(XiaomiPreferences.FEAT_WIDGETS, widgetParts.getWidgetPartCount() > 0)
                // FIXME we're just persisting the protobuf bytes - probably not a good idea
                .withPreference(XiaomiPreferences.PREF_WIDGET_PARTS, GB.hexdump(widgetParts.toByteArray()));

        getSupport().evaluateGBDeviceEvent(eventUpdatePreferences);
    }

    private void setWidgets() {
        // Just take the persisted protobuf and send it (see above and XiaomiWidgetManager)
        final String hex = getDevicePrefs().getString(XiaomiPreferences.PREF_WIDGET_SCREENS, null);
        if (hex == null) {
            LOG.warn("raw widget screens hex is null");
            return;
        }

        final XiaomiSystem.WidgetScreens widgetScreens;
        try {
            widgetScreens = XiaomiSystem.WidgetScreens.parseFrom(GB.hexStringToByteArray(hex));
        } catch (final InvalidProtocolBufferException e) {
            LOG.warn("failed to parse raw widget screns hex");
            return;
        }

        LOG.debug("Setting {} widget screens", widgetScreens.getWidgetScreenCount());

        getSupport().sendCommand(
                "set widgets",
                XiaomiProto.Command.newBuilder()
                        .setType(COMMAND_TYPE)
                        .setSubtype(CMD_WIDGET_SCREENS_SET)
                        .setSystem(XiaomiSystem.System.newBuilder().setWidgetScreens(widgetScreens))
                        .build()
        );
    }

    public void onFindPhone(final boolean start) {
        LOG.debug("Find phone: {}", start);

        if (!start) {
            // Stop on watch
            getSupport().sendCommand(
                    "find phone stop",
                    XiaomiProto.Command.newBuilder()
                            .setType(COMMAND_TYPE)
                            .setSubtype(CMD_FIND_PHONE)
                            .setSystem(XiaomiSystem.System.newBuilder().setFindDevice(1).build())
                            .build()
            );
        }
    }

    /**
     * Put a harmless command on the wire so an idle link is awake for whatever follows. The battery
     * state is already polled on a timer, so asking for it again changes nothing on the watch.
     */
    public void wakeLink() {
        getSupport().sendCommand("wake link", COMMAND_TYPE, CMD_BATTERY);
    }

    public void onFindWatch(final boolean start) {
        LOG.debug("Find watch: {}", start);

        getSupport().sendCommand(
                "find watch " + start,
                XiaomiProto.Command.newBuilder()
                        .setType(COMMAND_TYPE)
                        .setSubtype(CMD_FIND_WATCH)
                        .setSystem(XiaomiSystem.System.newBuilder().setFindDevice(start ? 0 : 1).build())
                        .build()
        );
    }

    public void installFirmware(final XiaomiFWHelper fwHelper) {
        assert fwHelper.isValid();
        assert fwHelper.isFirmware();

        this.fwHelper = fwHelper;

        getSupport().sendCommand(
                "install firmware " + fwHelper.getVersion(),
                XiaomiProto.Command.newBuilder()
                        .setType(COMMAND_TYPE)
                        .setSubtype(CMD_FIRMWARE_INSTALL)
                        .setSystem(XiaomiSystem.System.newBuilder().setFirmwareInstallRequest(
                                XiaomiSystem.FirmwareInstallRequest.newBuilder()
                                        .setUnknown1(0)
                                        .setUnknown2(0)
                                        .setVersion(fwHelper.getVersion())
                                        .setMd5(GB.hexdump(CheckSums.md5(fwHelper.getBytes())).toLowerCase(Locale.ROOT))
                        ))
                        .build()
        );
    }

    private void setDeviceBusy() {
        final GBDevice device = getSupport().getDevice();
        device.setBusyTask(R.string.updating_firmware, getSupport().getContext());
        device.sendDeviceUpdateIntent(getSupport().getContext());
    }

    private void unsetDeviceBusy() {
        final GBDevice device = getSupport().getDevice();
        if (device != null && device.isConnected()) {
            if (device.isBusy()) {
                device.unsetBusyTask();
                device.sendDeviceUpdateIntent(getSupport().getContext());
            }
            device.sendDeviceUpdateIntent(getSupport().getContext());
        }
    }

    @Override
    public void onUploadFinish(final boolean success) {
        LOG.debug("Firmware upload finished: {}", success);

        if (getSupport().getConnectionSpecificSupport() != null) {
            getSupport().getConnectionSpecificSupport().runOnQueue("firmware upload finish", () -> {
                getSupport().getDataUploadService().setCallback(null);

                final int notificationMessage = success ?
                        R.string.updatefirmwareoperation_update_complete :
                        R.string.updatefirmwareoperation_write_failed;

                onUploadProgress(notificationMessage, 100, false);
                unsetDeviceBusy();

                fwHelper = null;
            });
        }
    }

    @Override
    public void onUploadProgress(final int progressPercent) {
        onUploadProgress(R.string.updatefirmwareoperation_update_in_progress, progressPercent, true);
    }

    public void onUploadProgress(final int stringResource, final int progressPercent, final boolean ongoing) {
        getSupport().getConnectionSpecificSupport().onUploadProgress(stringResource, progressPercent, ongoing);
    }

    private void rearmBatteryStateRequestTimer() {
        this.handler.removeCallbacks(this.batteryStateRequestRunnable);
        final DevicePrefs devicePrefs = getDevicePrefs();
        if (devicePrefs.getBatteryPollingEnabled()) {
            this.handler.postDelayed(this.batteryStateRequestRunnable, devicePrefs.getBatteryPollingIntervalMinutes() * 60 * 1000L);
        }
    }

    @Override
    public void onDisconnect() {
        this.handler.removeCallbacks(this.batteryStateRequestRunnable);
        this.handler.removeCallbacks(this.batteryInitialRetryRunnable);
    }
}
