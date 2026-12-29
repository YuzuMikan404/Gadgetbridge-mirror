/*  Copyright (C) 2023-2026 Andreas Shimokawa, José Rebelo, Yoran Vulker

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


import android.bluetooth.BluetoothAdapter;
import android.content.Context;
import android.location.Location;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import nodomain.freeyourgadget.gadgetbridge.GBApplication;
import nodomain.freeyourgadget.gadgetbridge.activities.devicesettings.DeviceSettingsPreferenceConst;
import nodomain.freeyourgadget.gadgetbridge.deviceevents.GBDeviceEvent;
import nodomain.freeyourgadget.gadgetbridge.deviceevents.GBDeviceEventUpdatePreferences;
import nodomain.freeyourgadget.gadgetbridge.devices.DeviceCoordinator;
import nodomain.freeyourgadget.gadgetbridge.devices.SleepAsAndroidFeature;
import nodomain.freeyourgadget.gadgetbridge.devices.xiaomi.XiaomiCoordinator;
import nodomain.freeyourgadget.gadgetbridge.devices.xiaomi.XiaomiFWHelper;
import nodomain.freeyourgadget.gadgetbridge.impl.GBDevice;
import nodomain.freeyourgadget.gadgetbridge.model.Alarm;
import nodomain.freeyourgadget.gadgetbridge.model.CalendarEventSpec;
import nodomain.freeyourgadget.gadgetbridge.model.CallSpec;
import nodomain.freeyourgadget.gadgetbridge.model.CannedMessagesSpec;
import nodomain.freeyourgadget.gadgetbridge.model.Contact;
import nodomain.freeyourgadget.gadgetbridge.model.MusicSpec;
import nodomain.freeyourgadget.gadgetbridge.model.MusicStateSpec;
import nodomain.freeyourgadget.gadgetbridge.model.NotificationSpec;
import nodomain.freeyourgadget.gadgetbridge.model.Reminder;
import nodomain.freeyourgadget.gadgetbridge.model.WorldClock;
import nodomain.freeyourgadget.gadgetbridge.externalevents.sleepasandroid.SleepAsAndroidAction;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;
import nodomain.freeyourgadget.gadgetbridge.service.AbstractBluetoothDeviceSupport;
import nodomain.freeyourgadget.gadgetbridge.service.SleepAsAndroidAlarmController;
import nodomain.freeyourgadget.gadgetbridge.service.SleepAsAndroidSender;
import nodomain.freeyourgadget.gadgetbridge.service.SleepAsAndroidVibration;
import nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.services.AbstractXiaomiService;
import nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.services.XiaomiCalendarService;
import nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.services.XiaomiDataUploadService;
import nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.services.XiaomiHealthService;
import nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.services.XiaomiMusicService;
import nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.services.XiaomiNotificationService;
import nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.services.XiaomiPhonebookService;
import nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.services.XiaomiRpkService;
import nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.services.XiaomiScheduleService;
import nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.services.XiaomiSystemService;
import nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.services.XiaomiWatchfaceService;
import nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.services.XiaomiWeatherService;
import nodomain.freeyourgadget.gadgetbridge.util.GB;
import nodomain.freeyourgadget.gadgetbridge.util.Prefs;

public class XiaomiSupport extends AbstractBluetoothDeviceSupport {
    private static final Logger LOG = LoggerFactory.getLogger(XiaomiSupport.class);

    private final XiaomiAuthService authService = new XiaomiAuthService(this);
    private final XiaomiMusicService musicService = new XiaomiMusicService(this);
    private final XiaomiHealthService healthService = new XiaomiHealthService(this);
    private final XiaomiNotificationService notificationService = new XiaomiNotificationService(this);
    private final XiaomiScheduleService scheduleService = new XiaomiScheduleService(this);
    private final XiaomiWeatherService weatherService = new XiaomiWeatherService(this);
    private final XiaomiSystemService systemService = new XiaomiSystemService(this);
    private final XiaomiCalendarService calendarService = new XiaomiCalendarService(this);
    private final XiaomiWatchfaceService watchfaceService = new XiaomiWatchfaceService(this);
    private final XiaomiDataUploadService dataUploadService = new XiaomiDataUploadService(this);
    private final XiaomiPhonebookService phonebookService = new XiaomiPhonebookService(this);
    private final XiaomiRpkService rpkService = new XiaomiRpkService(this);


    private final Handler diagnosticsHandler = new Handler(Looper.getMainLooper());
    /** Commands held until authentication completes (bounded). */
    private final java.util.ArrayDeque<Object[]> heldPreAuthSends = new java.util.ArrayDeque<>();
    private volatile int linkGeneration = 0;
    private volatile long authSuccessMs = 0;
    private volatile boolean singleProbePending = false;
    private volatile long singleProbeSentMs = 0;
    /** Condition of the current connection. A selected A/B
     * condition applies to one connection only: it is consumed on
     * the first authentication and the stored selection returns to
     * BASELINE, so an experiment cannot silently carry over to
     * later connections. Re-authentication within the same
     * connection keeps the connection's condition. */
    private volatile XiaomiRobustnessPolicy.Condition activeCondition = null;

    private String cachedFirmwareVersion = null;
    private XiaomiConnectionSupport connectionSupport = null;
    private SleepAsAndroidSender sleepAsAndroidSender;

    @Nullable
    private GBDevice getDeviceOrNull() {
        try {
            return getDevice();
        } catch (NullPointerException e) {
            return null;
        }
    }

    private final SleepAsAndroidVibration.Toggle findDeviceToggle = new SleepAsAndroidVibration.Toggle() {
        @Override
        public void set(final boolean on) {
            setFindWatchIfInitialized(on);
        }

        @Override
        public void wake() {
            final GBDevice device = getDeviceOrNull();
            if (device != null && device.getState().equalsOrHigherThan(GBDevice.State.INITIALIZED)) {
                systemService.wakeLink();
            }
        }
    };
    private final SleepAsAndroidAlarmController saaAlarms = new SleepAsAndroidAlarmController(
            Looper.getMainLooper(), findDeviceToggle);

    private final Map<Integer, AbstractXiaomiService> mServiceMap = new LinkedHashMap<>() {{
        put(XiaomiAuthService.COMMAND_TYPE, authService);
        put(XiaomiMusicService.COMMAND_TYPE, musicService);
        put(XiaomiHealthService.COMMAND_TYPE, healthService);
        put(XiaomiNotificationService.COMMAND_TYPE, notificationService);
        put(XiaomiScheduleService.COMMAND_TYPE, scheduleService);
        put(XiaomiWeatherService.COMMAND_TYPE, weatherService);
        put(XiaomiSystemService.COMMAND_TYPE, systemService);
        put(XiaomiCalendarService.COMMAND_TYPE, calendarService);
        put(XiaomiWatchfaceService.COMMAND_TYPE, watchfaceService);
        put(XiaomiDataUploadService.COMMAND_TYPE, dataUploadService);
        put(XiaomiPhonebookService.COMMAND_TYPE, phonebookService);
        put(XiaomiRpkService.COMMAND_TYPE, rpkService);
    }};

    @Override
    public boolean useAutoConnect() {
        return true;
    }

    @Override
    public void setAutoReconnect(boolean enabled) {
        super.setAutoReconnect(enabled);
        if (this.connectionSupport != null) {
            this.connectionSupport.setAutoReconnect(enabled);
        }
    }

    private XiaomiConnectionSupport createConnectionSpecificSupport() {
        DeviceCoordinator.ConnectionType connType = getCoordinator().getConnectionType();

        if (connType == DeviceCoordinator.ConnectionType.BOTH) {
            connType = getDevicePrefs().getForcedConnectionTypeFromPrefs();
        }

        return switch (connType) {
            case BLE, BOTH -> new XiaomiBleSupport(this);
            case BT_CLASSIC -> new XiaomiSppSupport(this);
            default -> throw new IllegalArgumentException("Unknown connection type " + connType);
        };

    }

    public XiaomiConnectionSupport getConnectionSpecificSupport() {
        if (connectionSupport == null) {
            connectionSupport = createConnectionSpecificSupport();
        }

        return connectionSupport;
    }

    @Override
    public boolean connect() {
        if (getConnectionSpecificSupport() != null)
            return getConnectionSpecificSupport().connect();

        LOG.error("getConnectionSpecificSupport returned null, could not connect");
        return false;
    }

    @Override
    public void dispose() {
        linkGeneration++;
        synchronized (heldPreAuthSends) { heldPreAuthSends.clear(); }
        authService.clearKeys("dispose");
        diagnosticsHandler.removeCallbacksAndMessages(null);
        saaAlarms.cancel();

        for (final AbstractXiaomiService service : mServiceMap.values()) {
            service.dispose();
        }

        if (this.connectionSupport != null) {
            XiaomiConnectionSupport connectionSupport = this.connectionSupport;
            this.connectionSupport = null;
            connectionSupport.dispose();
        }
    }

    @Override
    public void setContext(@NonNull final GBDevice device,
                           @NonNull final BluetoothAdapter adapter,
                           @NonNull final Context context) {
        // FIXME unsetDynamicState unsets the fw version, which causes problems..
        if (device.getFirmwareVersion() != null) {
            setCachedFirmwareVersion(device.getFirmwareVersion());
        }

        super.setContext(device, adapter, context);

        for (AbstractXiaomiService service : mServiceMap.values()) {
            service.setContext(context);
        }

        if (getConnectionSpecificSupport() != null) {
            getConnectionSpecificSupport().setContext(device, adapter, context);
        }

        if (device.getDeviceCoordinator().supportsSleepAsAndroid(device)) {
            sleepAsAndroidSender = new SleepAsAndroidSender(device);
            healthService.getSleepAsAndroidManager().setSender(sleepAsAndroidSender);
        }
    }

    public SleepAsAndroidSender getSleepAsAndroidSender() {
        return sleepAsAndroidSender;
    }

    public String getCachedFirmwareVersion() {
        return this.cachedFirmwareVersion;
    }

    public void setCachedFirmwareVersion(String version) {
        this.cachedFirmwareVersion = version;
    }

    /**
     * Called on every connection attempt, before the band is authenticated. A connection is also
     * how a reconnect starts, and a reconnect keeps this instance and everything it has scheduled.
     */
    public void onInitializeDevice() {
        saaAlarms.cancel();
        // Start the pre-auth diagnostics record at the connection
        // attempt, not at authentication success.
        XiaomiConnectionDiagnostics.onConnectionAttempt();
    }

    public void onDisconnect() {
        linkGeneration++;
        synchronized (heldPreAuthSends) { heldPreAuthSends.clear(); }
        singleProbePending = false;
        activeCondition = null;
        XiaomiConnectionDiagnostics.event("link lost generation=" + linkGeneration);
        diagnosticsHandler.removeCallbacksAndMessages(null);
        XiaomiConnectionDiagnostics.onDisconnected();
        // propagate disconnection to services
        for (AbstractXiaomiService service : mServiceMap.values()) {
            service.onDisconnect();
        }
    }

    /** Whether a capability response carries its required payload.
     * An empty response must not overwrite settings, database rows or
     * feature flags with default values. */
    private static boolean hasRequiredPayload(final XiaomiProto.Command cmd) {
        if (!XiaomiConnectionDiagnostics.isTracked(cmd.getType(), cmd.getSubtype())) {
            return true;
        }
        switch (cmd.getType()) {
            case 2: return cmd.hasSystem();
            case 7: return cmd.hasNotification();
            case 8: return cmd.hasHealth();
            case 10: return cmd.hasWeather();
            case 17: return cmd.hasSchedule();
            default: return true;
        }
    }

    public void handleCommandBytes(final byte[] plainValue) {
        XiaomiConnectionDiagnostics.onReceived();
        final XiaomiProto.Command cmd;
        try {
            cmd = XiaomiProto.Command.parseFrom(plainValue);
        } catch (final Exception e) {
            XiaomiConnectionDiagnostics.onParseFailure();
            XiaomiConnectionDiagnostics.onProcessed(
                    XiaomiRobustnessPolicy.HandleResult.FAILED, -1, -1);
            LOG.error("Failed to parse bytes as protobuf command payload", e);
            return;
        }
        if (!cmd.hasSubtype()) {
            XiaomiConnectionDiagnostics.onProcessed(
                    XiaomiRobustnessPolicy.HandleResult.DROPPED_NO_SUBTYPE, cmd.getType(), -1);
            LOG.warn("Dropping command type {} without subtype", cmd.getType());
            return;
        }
        // Watched unhandled subtypes are recorded (counts only) on
        // every path below, including pre-auth drops; they are never
        // processed beyond the existing service dispatch.
        XiaomiConnectionDiagnostics.onWatchedUnknown(cmd.getType(), cmd.getSubtype());
        // Authentication gate: before authentication completes, only
        // auth commands are processed; anything else is recorded and
        // dropped so plaintext/pre-auth traffic has no side effects.
        if (!authService.isAuthenticated()
                && !XiaomiRobustnessPolicy.allowedPreAuth(cmd.getType())) {
            XiaomiConnectionDiagnostics.onProcessed(
                    XiaomiRobustnessPolicy.HandleResult.DROPPED_PRE_AUTH,
                    cmd.getType(), cmd.getSubtype());
            XiaomiConnectionDiagnostics.event("pre-auth dropped "
                    + cmd.getType() + ":" + cmd.getSubtype());
            return;
        }
        if (!hasRequiredPayload(cmd)) {
            XiaomiConnectionDiagnostics.onProcessed(
                    XiaomiRobustnessPolicy.HandleResult.DROPPED_EMPTY_RESPONSE,
                    cmd.getType(), cmd.getSubtype());
            LOG.warn("Dropping empty capability response {}:{}",
                    cmd.getType(), cmd.getSubtype());
            return;
        }
        if (XiaomiConnectionDiagnostics.isTracked(cmd.getType(), cmd.getSubtype())
                && XiaomiRobustnessPolicy.capabilityStatusIsFailure(
                        cmd.hasStatus(), cmd.getStatus())) {
            XiaomiConnectionDiagnostics.onProcessed(
                    XiaomiRobustnessPolicy.HandleResult.DROPPED_BAD_STATUS,
                    cmd.getType(), cmd.getSubtype());
            LOG.warn("Dropping capability response {}:{} with status {}",
                    cmd.getType(), cmd.getSubtype(), cmd.getStatus());
            return;
        }
        final AbstractXiaomiService service = mServiceMap.get(cmd.getType());
        if (service == null) {
            XiaomiConnectionDiagnostics.onProcessed(
                    XiaomiRobustnessPolicy.HandleResult.UNKNOWN_TYPE,
                    cmd.getType(), cmd.getSubtype());
            LOG.warn("Unexpected watch command type {}", cmd.getType());
            return;
        }
        XiaomiConnectionDiagnostics.onValid();
        final XiaomiRobustnessPolicy.HandleResult result;
        try {
            result = service.handleCommand(cmd);
        } catch (final Exception e) {
            XiaomiConnectionDiagnostics.onProcessed(
                    XiaomiRobustnessPolicy.HandleResult.FAILED,
                    cmd.getType(), cmd.getSubtype());
            LOG.error("Exception handling command {}:{}", cmd.getType(), cmd.getSubtype(), e);
            return;
        }
        XiaomiConnectionDiagnostics.onProcessed(result, cmd.getType(), cmd.getSubtype());
        if (result == XiaomiRobustnessPolicy.HandleResult.HANDLED
                && XiaomiConnectionDiagnostics.isTracked(cmd.getType(), cmd.getSubtype())) {
            final XiaomiRobustnessPolicy.Condition condition = activeCondition != null
                    ? activeCondition : XiaomiRobustnessPolicy.Condition.BASELINE;
            final boolean firstBurst = authSuccessMs > 0
                    && XiaomiRobustnessPolicy.isFirstBurst(condition,
                            System.currentTimeMillis() - authSuccessMs);
            XiaomiConnectionDiagnostics.onResponse(cmd.getType(), cmd.getSubtype());
            XiaomiConnectionDiagnostics.onCapabilityTiming(
                    cmd.getType(), cmd.getSubtype(), firstBurst);
            if (singleProbePending
                    && cmd.getType() == XiaomiSystemService.COMMAND_TYPE
                    && cmd.getSubtype() == XiaomiSystemService.CMD_DEVICE_INFO) {
                singleProbePending = false;
                // Elapsed from probe send, not from session start.
                XiaomiConnectionDiagnostics.onSingleProbeResponse(
                        System.currentTimeMillis() - singleProbeSentMs);
                XiaomiConnectionDiagnostics.event("single probe answered");
            }
            if (cmd.getType() == XiaomiSystemService.COMMAND_TYPE
                    && cmd.getSubtype() == XiaomiSystemService.CMD_BATTERY && cmd.hasSystem()
                    && cmd.getSystem().hasPower() && cmd.getSystem().getPower().hasBattery()
                    && cmd.getSystem().getPower().getBattery().hasLevel()) {
                XiaomiConnectionDiagnostics.onBatteryLevel();
            }
        }
    }

    /**
     * Screen-entry re-read for schedule items whose watch-side
     * changes are not reliably announced while connected. Only
     * the existing GET commands are re-sent, throttled per item
     * in the schedule service; other keys keep the default
     * no-op behaviour.
     */
    @Override
    public void onReadConfiguration(final String config) {
        if (config == null) {
            return;
        }
        switch (config) {
            case DeviceSettingsPreferenceConst.PREF_ALARMS:
                scheduleService.refreshAlarms();
                break;
            case DeviceSettingsPreferenceConst.PREF_REMINDERS:
                scheduleService.refreshReminders();
                break;
            case DeviceSettingsPreferenceConst.PREF_WORLD_CLOCKS:
                scheduleService.refreshWorldClocks();
                break;
            case DeviceSettingsPreferenceConst.PREF_SLEEP_MODE_SCHEDULE_ENABLED:
                scheduleService.refreshSleepMode();
                break;
            default:
                break;
        }
    }

    @Override
    public void onSendConfiguration(final String config) {
        final Prefs prefs = getDevicePrefs();

        // Check if any of the services handles this config
        for (final AbstractXiaomiService service : mServiceMap.values()) {
            if (service.onSendConfiguration(config, prefs)) {
                return;
            }
        }

        LOG.warn("Unhandled config changed: {}", config);
    }

    @Override
    public void onSetTime() {
        systemService.setCurrentTime();

        if (getCoordinator().supportsCalendarEvents(getDevice())) {
            // TODO this should not be done here
            calendarService.syncCalendar();
        }
    }

    @Override
    public void onTestNewFunction(@Nullable Bundle options) {
        //sendCommand("test new function", 2, 29);
    }

    @Override
    public void onFindPhone(final boolean start) {
        systemService.onFindPhone(start);
    }

    @Override
    public void onFindDevice(final boolean start) {
        // A Sleep as Android alarm drives find-device itself, and its next burst would override
        // this within seconds.
        saaAlarms.onFindDevice();
        systemService.onFindWatch(start);
    }

    @Override
    public void onSetPhoneVolume(final float volume) {
        musicService.onSetPhoneVolume(volume);
    }

    @Override
    public void onSetGpsLocation(final Location location) {
        healthService.onSetGpsLocation(location);
    }

    @Override
    public void onSetReminders(final ArrayList<? extends Reminder> reminders) {
        scheduleService.onSetReminders(reminders);
    }

    @Override
    public void onSetWorldClocks(final ArrayList<? extends WorldClock> clocks) {
        scheduleService.onSetWorldClocks(clocks);
    }

    @Override
    public void evaluateGBDeviceEvent(final GBDeviceEvent event) {
        if (event instanceof GBDeviceEventUpdatePreferences) {
            for (final java.util.Map.Entry<String, Object> e
                    : ((GBDeviceEventUpdatePreferences) event).preferences.entrySet()) {
                if (e.getKey().startsWith("feat_") && Boolean.TRUE.equals(e.getValue())) {
                    // Settings-UI appearance: key name and time only.
                    XiaomiConnectionDiagnostics.onFeatAppeared(e.getKey());
                }
            }
        }
        super.evaluateGBDeviceEvent(event);
    }

    @Override
    public void onNotification(final NotificationSpec notificationSpec) {
        // Count and time only; notification content is never recorded.
        XiaomiConnectionDiagnostics.onNotificationSent();
        XiaomiConnectionDiagnostics.event("notification sent");
        notificationService.onNotification(notificationSpec);
    }

    @Override
    public void onDeleteNotification(final int id) {
        notificationService.onDeleteNotification(id);
    }

    @Override
    public void onSetAlarms(final ArrayList<? extends Alarm> alarms) {
        scheduleService.onSetAlarms(alarms);
    }

    @Override
    public void onSetCallState(final CallSpec callSpec) {
        notificationService.onSetCallState(callSpec);
    }

    @Override
    public void onSetCannedMessages(final CannedMessagesSpec cannedMessagesSpec) {
        notificationService.onSetCannedMessages(cannedMessagesSpec);
    }

    @Override
    public void onSetMusicState(final MusicStateSpec stateSpec) {
        musicService.onSetMusicState(stateSpec);
    }

    @Override
    public void onSetMusicInfo(final MusicSpec musicSpec) {
        musicService.onSetMusicInfo(musicSpec);
    }

    @Override
    public void onInstallApp(final Uri uri, @NonNull final Bundle options) {
        final XiaomiFWHelper fwHelper = new XiaomiFWHelper(uri, getContext());

        if (!fwHelper.isValid()) {
            LOG.warn("Uri {} is not valid", uri);
            return;
        }

        if (fwHelper.isFirmware()) {
            systemService.installFirmware(fwHelper);
        } else if (fwHelper.isWatchface()) {
            watchfaceService.installWatchface(fwHelper);
        }else if (fwHelper.isRpk()) {
            rpkService.installRpk(fwHelper);
        } else {
            LOG.warn("Unknown fwhelper for {}", uri);
        }
    }

    @Override
    public void onAppInfoReq() {
        watchfaceService.requestWatchfaceList();
        rpkService.requestRpkList();
    }

    @Override
    public void onAppStart(final UUID uuid, boolean start) {
        if (start) {
            watchfaceService.setWatchface(uuid);
        }
    }

    @Override
    public void onAppDelete(final UUID uuid) {
        watchfaceService.deleteWatchface(uuid);
        rpkService.deleteRpk(uuid);
    }

    @Override
    public void onSendWatchAppMessage(@NonNull final String appId, @NonNull final byte[] payload) {
        rpkService.sendWearAppMessage(appId, payload);
    }

    @Override
    public void onFetchRecordedData(final int dataTypes) {
        healthService.onFetchRecordedData(dataTypes);
    }

    @Override
    public void onHeartRateTest() {
        healthService.onHeartRateTest();
    }

    @Override
    public void onEnableRealtimeHeartRateMeasurement(final boolean enable) {
        healthService.enableRealtimeStats(enable);
    }

    @Override
    public void onEnableRealtimeSteps(final boolean enable) {
        healthService.enableRealtimeStats(enable);
    }

    @Override
    public void onEnableHeartRateSleepSupport(final boolean enable) {
        healthService.setHeartRateConfig();
    }

    @Override
    public void onSetHeartRateMeasurementInterval(final int seconds) {
        healthService.setHeartRateConfig();
    }

    @Override
    public void onAddCalendarEvent(final CalendarEventSpec calendarEventSpec) {
        calendarService.onAddCalendarEvent(calendarEventSpec);
    }

    @Override
    public void onDeleteCalendarEvent(final byte type, long id) {
        calendarService.onDeleteCalendarEvent(type, id);
    }

    @Override
    public void onSendWeather() {
        weatherService.onSendWeather();
    }

    @Override
    public void onSetContacts(ArrayList<? extends Contact> contacts) {
        //noinspection unchecked
        phonebookService.setContacts((List<Contact>) contacts);
    }

    public XiaomiCoordinator getCoordinator() {
        return (XiaomiCoordinator) getDevice().getDeviceCoordinator();
    }

    protected void onAuthSuccess() {
        LOG.info("onAuthSuccess");
        authSuccessMs = System.currentTimeMillis();
        final GBDevice device = getDeviceOrNull();
        final boolean newConnection = XiaomiConnectionDiagnostics.onConnected(
                device != null ? device.getAddress() : null);
        activeCondition = XiaomiConnectionDiagnostics.effectiveCondition();
        if (newConnection) {
            if (activeCondition != XiaomiRobustnessPolicy.Condition.BASELINE) {
                // One-shot: the next connection is BASELINE again
                // unless a condition is selected again.
                XiaomiConnectionDiagnostics.setCondition(
                        XiaomiRobustnessPolicy.Condition.BASELINE);
                XiaomiConnectionDiagnostics.event(
                        "condition consumed one-shot, stored selection reset to BASELINE");
            }
        }
        final XiaomiRobustnessPolicy.Condition condition = activeCondition;
        XiaomiConnectionDiagnostics.event("auth success condition=" + condition.name());
        getConnectionSpecificSupport().onAuthSuccess();

        // Battery and device info first: system service initializes
        // before the rest, so the most visible state is requested at
        // the head of the burst instead of near its tail.
        final java.util.List<AbstractXiaomiService> ordered = new java.util.ArrayList<>();
        ordered.add(systemService);
        for (final AbstractXiaomiService service : mServiceMap.values()) {
            if (service != systemService && service != authService) {
                ordered.add(service);
            }
        }
        final int generation = linkGeneration;
        if (condition.singleProbeMs >= 0) {
            diagnosticsHandler.postDelayed(() -> {
                if (generation != linkGeneration) return;
                singleProbePending = true;
                singleProbeSentMs = System.currentTimeMillis();
                XiaomiConnectionDiagnostics.event("single probe sent");
                sendCommand("single probe device info",
                        XiaomiSystemService.COMMAND_TYPE,
                        XiaomiSystemService.CMD_DEVICE_INFO);
            }, condition.singleProbeMs);
            // Close the probe answer window before full
            // initialization starts, so a device-info answer to the
            // initialization burst cannot be counted as a probe
            // answer.
            diagnosticsHandler.postDelayed(() -> {
                if (generation != linkGeneration) return;
                if (singleProbePending) {
                    singleProbePending = false;
                    XiaomiConnectionDiagnostics.event(
                            "single probe window closed unanswered");
                }
            }, condition.initDelayMs);
        }
        long delay = condition.initDelayMs;
        for (final AbstractXiaomiService service : ordered) {
            final long at = delay;
            final Runnable init = () -> {
                if (generation != linkGeneration) {
                    XiaomiConnectionDiagnostics.event("init dropped stale generation");
                    return;
                }
                try {
                    if (service == systemService
                            && GBApplication.getPrefs().syncTime()) {
                        systemService.setCurrentTime();
                    }
                    service.initialize();
                } catch (final Exception e) {
                    // One service must not stop the rest of initialization.
                    XiaomiConnectionDiagnostics.event("init failed "
                            + service.getClass().getSimpleName());
                    LOG.error("Initialization failed for {}",
                            service.getClass().getSimpleName(), e);
                }
            };
            if (at <= 0) {
                init.run();
            } else {
                diagnosticsHandler.postDelayed(init, at);
            }
            delay += condition.paceMs;
        }
        if (condition.retries) {
            scheduleCapabilityRerequests();
        } else {
            XiaomiConnectionDiagnostics.event("retries off by condition");
        }
        // Held pre-auth sends go out after initialization has been
        // queued (and, for delayed conditions, after the init
        // delay, so they cannot contaminate a probe or a delayed
        // burst), never before it. Expired ones are dropped.
        final long heldDelayMs = condition.initDelayMs + condition.paceMs * 12L;
        if (heldDelayMs > 0) {
            diagnosticsHandler.postDelayed(() -> {
                if (generation == linkGeneration) {
                    flushHeldPreAuthSends();
                }
            }, heldDelayMs);
        } else {
            flushHeldPreAuthSends();
        }
    }

    private void flushHeldPreAuthSends() {
        final java.util.List<Object[]> held = new java.util.ArrayList<>();
        synchronized (heldPreAuthSends) {
            held.addAll(heldPreAuthSends);
            heldPreAuthSends.clear();
        }
        final long now = System.currentTimeMillis();
        int expired = 0;
        for (final Object[] h : held) {
            if (XiaomiRobustnessPolicy.heldSendExpired((Long) h[2], now)) {
                expired++;
            }
        }
        if (expired > 0) {
            XiaomiConnectionDiagnostics.onHeldExpired(expired);
        }
        if (!held.isEmpty()) {
            XiaomiConnectionDiagnostics.event("flushing held sends count="
                    + (held.size() - expired) + " expired=" + expired);
        }
        for (final Object[] h : held) {
            if (!XiaomiRobustnessPolicy.heldSendExpired((Long) h[2], now)) {
                sendCommand((String) h[0], (XiaomiProto.Command) h[1]);
            }
        }
    }

    /**
     * On some watches the initialization burst goes unanswered at the
     * application layer while a later single request succeeds (the battery
     * retry is the observed example). Re-send the read-only capability
     * requests that have not answered yet, one at a time and well after the
     * burst, so feature flags and their settings can appear without any
     * manual reconnect or log extraction. Only requests that already exist
     * on the Java side are re-sent; nothing is configured on the watch.
     */
    private void scheduleCapabilityRerequests() {
        // Do not clear the handler: paced/delayed initialization and
        // single-probe runnables share it. Stale work is dropped by
        // the link-generation check instead.
        final int generation = linkGeneration;
        long delayMs = 35_000L;
        for (final XiaomiConnectionDiagnostics.Capability cap : XiaomiConnectionDiagnostics.CAPABILITIES) {
            if (cap.mode != XiaomiConnectionDiagnostics.Mode.EXISTING) {
                // Receive-only entries are never sent: their command or
                // setting numbers rest on proto comments only.
                continue;
            }
            // Battery has its own retry; canned messages need a payload.
            if ((cap.type == XiaomiSystemService.COMMAND_TYPE
                    && cap.subtype == XiaomiSystemService.CMD_BATTERY)
                    || (cap.type == XiaomiNotificationService.COMMAND_TYPE
                    && cap.subtype == XiaomiNotificationService.CMD_CANNED_MESSAGES_GET)) {
                continue;
            }
            final int type = cap.type;
            final int subtype = cap.subtype;
            final String label = cap.label;
            diagnosticsHandler.postDelayed(() -> {
                if (generation != linkGeneration) {
                    return;
                }
                if (XiaomiConnectionDiagnostics.hasResponded(type, subtype)) {
                    return;
                }
                XiaomiConnectionDiagnostics.onRerequest();
                sendCommand("re-request " + label, type, subtype);
            }, delayMs);
            delayMs += 2_000L;
        }
    }

    public void sendCommand(final String taskName, final XiaomiProto.Command command) {
        // Pre-authentication send gate: never encrypt with stale or
        // underived keys. Non-auth commands are held (bounded) until
        // authentication completes, then flushed in order.
        if (!authService.isAuthenticated()
                && !XiaomiRobustnessPolicy.allowedPreAuth(command.getType())) {
            synchronized (heldPreAuthSends) {
                if (heldPreAuthSends.size() >= 64) {
                    heldPreAuthSends.pollFirst();
                    XiaomiConnectionDiagnostics.event("held send dropped oldest");
                }
                heldPreAuthSends.addLast(new Object[]{taskName, command,
                        System.currentTimeMillis()});
            }
            XiaomiConnectionDiagnostics.onHeldPreAuthSend();
            return;
        }
        XiaomiConnectionDiagnostics.onRequest(command.getType(), command.getSubtype());
        if (XiaomiConnectionDiagnostics.isTracked(command.getType(), command.getSubtype())) {
            XiaomiConnectionDiagnostics.event("send "
                    + command.getType() + ":" + command.getSubtype());
        }
        getConnectionSpecificSupport().sendCommand(taskName, command);
    }

    public void sendCommand(final String taskName, final int type, final int subtype) {
        sendCommand(
                taskName,
                XiaomiProto.Command.newBuilder()
                        .setType(type)
                        .setSubtype(subtype)
                        .build()
        );
    }

    /** Data chunks are also blocked before authentication. */
    public boolean isAuthenticated() {
        return authService.isAuthenticated();
    }

    public XiaomiAuthService getAuthService() {
        return this.authService;
    }

    public XiaomiDataUploadService getDataUploadService() {
        return this.dataUploadService;
    }

    public XiaomiHealthService getHealthService() {
        return this.healthService;
    }

    public XiaomiRpkService getRpkService() {
        return this.rpkService;
    }

    public XiaomiWatchfaceService getWatchfaceService() {
        return this.watchfaceService;
    }

    @Override
    public void onSleepAsAndroidAction(final String action, final Bundle extras) {
        if (sleepAsAndroidSender == null) {
            LOG.warn("SaA sender not initialized, dropping {}", action);
            return;
        }
        // Not isInitialized(), which also accepts SCANNED: a device sits in that state for seconds
        // at a time while it is being scanned for, with no link to send anything over.
        final GBDevice device = getDeviceOrNull();
        if (device == null || !device.getState().equalsOrHigherThan(GBDevice.State.INITIALIZED)) {
            LOG.warn("Device not initialized, dropping SaA action {}", action);
            return;
        }
        // Ahead of validateAction, which gates STOP_TRACKING on the sensor features while gating
        // START_ALARM on the alarm one, so a session with both sensors off could start an alarm
        // that its own end was then not allowed to stop.
        saaAlarms.onAction(action, extras,
                SleepAsAndroidAlarmController.alarmMaxDurationMs(GBApplication.getPrefs()),
                alarmsEnabled());

        try {
            sleepAsAndroidSender.validateAction(action);
        } catch (UnsupportedOperationException e) {
            return;
        }
        switch (action) {
            case SleepAsAndroidAction.CHECK_CONNECTED:
                sleepAsAndroidSender.confirmConnected();
                break;
            case SleepAsAndroidAction.START_TRACKING:
                sleepAsAndroidSender.startTracking(extras);
                healthService.getSleepAsAndroidManager().start(sleepAsAndroidSender.isHeartRateRequested());
                break;
            case SleepAsAndroidAction.STOP_TRACKING:
                healthService.getSleepAsAndroidManager().stop();
                sleepAsAndroidSender.stopTracking();
                break;
            case SleepAsAndroidAction.SET_PAUSE: {
                long pauseTimestamp = extras.getLong("TIMESTAMP");
                long delay = pauseTimestamp > 0 ? pauseTimestamp - System.currentTimeMillis() : 0;
                sleepAsAndroidSender.pauseTracking(delay);
                break;
            }
            case SleepAsAndroidAction.SET_SUSPENDED: {
                boolean suspended = extras.getBoolean("SUSPENDED", false);
                sleepAsAndroidSender.pauseTracking(suspended);
                break;
            }
            case SleepAsAndroidAction.SET_BATCH_SIZE:
                sleepAsAndroidSender.setBatchSize(extras.getLong("SIZE", 12L));
                break;
            case SleepAsAndroidAction.SHOW_NOTIFICATION: {
                NotificationSpec spec = new NotificationSpec();
                spec.setTitle(extras.getString("TITLE"));
                spec.setBody(extras.getString("TEXT"));
                notificationService.onNotification(spec);
                break;
            }
            case SleepAsAndroidAction.UPDATE_ALARM:
                // The band rings through find-device on START_ALARM, which Sleep as Android also
                // stops when the user dismisses or snoozes. An alarm written into a slot would ring
                // outside that control, and stay there when the wake never happens.
                LOG.debug("Ignoring Sleep as Android alarm update for {}", new Date(extras.getLong("TIMESTAMP")));
                break;
            case SleepAsAndroidAction.HINT:
                saaAlarms.hint(extras.getInt("REPEAT", 1));
                break;
            case SleepAsAndroidAction.START_ALARM:
            case SleepAsAndroidAction.STOP_ALARM:
                // Handled by saaAlarms above.
                break;
            default:
                LOG.warn("Received unsupported SaA action: {}", action);
                break;
        }
    }

    private boolean alarmsEnabled() {
        return sleepAsAndroidSender.hasFeature(SleepAsAndroidFeature.ALARMS)
                && sleepAsAndroidSender.isFeatureEnabled(SleepAsAndroidFeature.ALARMS);
    }

    /**
     * A vibration runs on its own schedule for as long as Sleep as Android keeps its alarm up, and
     * the band is reachable for only part of that, so the link is re-checked at every pulse rather
     * than once when the alarm starts. Commands sent outside that window are lost and, before
     * authentication, can disturb the handshake.
     */
    private void setFindWatchIfInitialized(final boolean on) {
        final GBDevice device = getDeviceOrNull();
        if (device == null || !device.getState().equalsOrHigherThan(GBDevice.State.INITIALIZED)) {
            LOG.debug("Skipping find watch {}, device is not initialized", on);
            return;
        }
        systemService.onFindWatch(on);
    }

    @Override
    public String customStringFilter(final String inputString) {
        return StringUtils.replaceEach(inputString, EMOJI_SOURCE, EMOJI_TARGET);
    }

    public void setFeatureSupported(final String featureKey, final boolean supported) {
        LOG.debug("Setting feature {} -> {}", featureKey, supported ? "supported" : "not supported");
        evaluateGBDeviceEvent(new GBDeviceEventUpdatePreferences(featureKey, supported));
    }

    private static final String[] EMOJI_SOURCE = new String[]{
            "\uD83D\uDE0D", // 😍
            "\uD83D\uDE18", // 😘
            "\uD83D\uDE02", // 😂
            "\uD83D\uDE0A", // 😊
            "\uD83D\uDE0E", // 😎
            "\uD83D\uDE09", // 😉
            "\uD83D\uDC8B", // 💋
            "\uD83D\uDC4D", // 👍
            "\uD83E\uDD23", // 🤣
            "\uD83D\uDC95", // 💕
            "\uD83D\uDE00", // 😀
            "\uD83D\uDE04", // 😄
            "\uD83D\uDE2D", // 😭
            "\uD83E\uDD7A", // 🥺
            "\uD83D\uDE4F", // 🙏
            "\uD83E\uDD70", // 🥰
            "\uD83E\uDD14", // 🤔
            "\uD83D\uDD25", // 🔥
            "\uD83D\uDE29", // 😩
            "\uD83D\uDE14", // 😔
            "\uD83D\uDE01", // 😁
            "\uD83D\uDC4C", // 👌
            "\uD83D\uDE0F", // 😏
            "\uD83D\uDE05", // 😅
            "\uD83E\uDD0D", // 🤍
            "\uD83D\uDC94", // 💔
            "\uD83D\uDE0C", // 😌
            "\uD83D\uDE22", // 😢
            "\uD83D\uDC99", // 💙
            "\uD83D\uDC9C", // 💜
            "\uD83C\uDFB6", // 🎶
            "\uD83D\uDE33", // 😳
            "\uD83D\uDC96", // 💖
            "\uD83D\uDE4C", // 🙌
            "\uD83D\uDCAF", // 💯
            "\uD83D\uDE48", // 🙈
            "\uD83D\uDE0B", // 😋
            "\uD83D\uDE11", // 😑
            "\uD83D\uDE34", // 😴
            "\uD83D\uDE2A", // 😪
            "\uD83D\uDE1C", // 😜
            "\uD83D\uDE1B", // 😛
            "\uD83D\uDE1D", // 😝
            "\uD83D\uDE1E", // 😞
            "\uD83D\uDE15", // 😕
            "\uD83D\uDC97", // 💗
            "\uD83D\uDC4F", // 👏
            "\uD83D\uDE10", // 😐
            "\uD83D\uDC49", // 👉
            "\uD83D\uDC9B", // 💛
            "\uD83D\uDC9E", // 💞
            "\uD83D\uDCAA", // 💪
            "\uD83C\uDF39", // 🌹
            "\uD83D\uDC80", // 💀
            "\uD83D\uDE31", // 😱
            "\uD83D\uDC98", // 💘
            "\uD83E\uDD1F", // 🤟
            "\uD83D\uDE21", // 😡
            "\uD83D\uDCF7", // 📷
            "\uD83C\uDF38", // 🌸
            "\uD83D\uDE08", // 😈
            "\uD83D\uDC48", // 👈
            "\uD83C\uDF89", // 🎉
            "\uD83D\uDC81", // 💁
            "\uD83D\uDE4A", // 🙊
            "\uD83D\uDC9A", // 💚
            "\uD83D\uDE2B", // 😫
            "\uD83D\uDE24", // 😤
            "\uD83D\uDC93", // 💓
            "\uD83C\uDF1A", // 🌚
            "\uD83D\uDC47", // 👇
            "\uD83D\uDE07", // 😇
            "\uD83D\uDC4A", // 👊
            "\uD83D\uDC51", // 👑
            "\uD83D\uDE13", // 😓
            "\uD83D\uDE3B", // 😻
            "\uD83D\uDD34", // 🔴
            "\uD83D\uDE25", // 😥
            "\uD83E\uDD29", // 🤩
            "\uD83D\uDE1A", // 😚
            "\uD83D\uDE37", // 😷
            "\uD83D\uDC4B", // 👋
            "\uD83D\uDCA5", // 💥
            "\uD83E\uDD2D", // 🤭
            "\uD83C\uDF1F", // 🌟
            "\uD83E\uDD71", // 🥱
            "\uD83D\uDCA9", // 💩
            "\uD83D\uDE80", // 🚀
    };

    private static final String[] EMOJI_TARGET = new String[]{
            "ꀂ", // 😍
            "ꀃ", // 😘
            "ꀄ", // 😂
            "ꀅ", // 😊
            "ꀆ", // 😎
            "ꀇ", // 😉
            "ꀈ", // 💋
            "ꀉ", // 👍
            "ꀊ", // 🤣
            "ꀋ", // 💕
            "ꀌ", // 😀
            "ꀍ", // 😄
            "ꀎ", // 😭
            "ꀏ", // 🥺
            "ꀑ", // 🙏
            "ꀒ", // 🥰
            "ꀓ", // 🤔
            "ꀔ", // 🔥
            "ꀗ", // 😩
            "ꀘ", // 😔
            "ꀙ", // 😁
            "ꀚ", // 👌
            "ꀛ", // 😏
            "ꀜ", // 😅
            "ꀝ", // 🤍
            "ꀞ", // 💔
            "ꀟ", // 😌
            "ꀠ", // 😢
            "ꀡ", // 💙
            "ꀢ", // 💜
            "ꀤ", // 🎶
            "ꀥ", // 😳
            "ꀦ", // 💖
            "ꀧ", // 🙌
            "ꀨ", // 💯
            "ꀩ", // 🙈
            "ꀫ", // 😋
            "ꀬ", // 😑
            "ꀭ", // 😴
            "ꀮ", // 😪
            "ꀯ", // 😜
            "ꀰ", // 😛
            "ꀱ", // 😝
            "ꀲ", // 😞
            "ꀳ", // 😕
            "ꀴ", // 💗
            "ꀵ", // 👏
            "ꀶ", // 😐
            "ꀷ", // 👉
            "ꀸ", // 💛
            "ꀹ", // 💞
            "ꀺ", // 💪
            "ꀻ", // 🌹
            "ꀼ", // 💀
            "ꀽ", // 😱
            "ꀾ", // 💘
            "ꀿ", // 🤟
            "ꁀ", // 😡
            "ꁁ", // 📷
            "ꁂ", // 🌸
            "ꁃ", // 😈
            "ꁄ", // 👈
            "ꁅ", // 🎉
            "ꁆ", // 💁
            "ꁇ", // 🙊
            "ꁈ", // 💚
            "ꁉ", // 😫
            "ꁊ", // 😤
            "ꁍ", // 💓
            "ꁎ", // 🌚
            "ꁏ", // 👇
            "ꁒ", // 😇
            "ꁓ", // 👊
            "ꁔ", // 👑
            "ꁕ", // 😓
            "ꁖ", // 😻
            "ꁗ", // 🔴
            "ꁘ", // 😥
            "ꁙ", // 🤩
            "ꁚ", // 😚
            "ꁜ", // 😷
            "ꁝ", // 👋
            "ꁞ", // 💥
            "ꁠ", // 🤭
            "ꁡ", // 🌟
            "ꁢ", // 🥱
            "ꁣ", // 💩
            "ꁤ", // 🚀
    };
}
