/*  Copyright (C) 2023-2024 Andreas Shimokawa, José Rebelo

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

import android.Manifest;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.LinkedList;
import java.util.Locale;
import java.util.Queue;

import nodomain.freeyourgadget.gadgetbridge.BuildConfig;
import nodomain.freeyourgadget.gadgetbridge.activities.devicesettings.DeviceSettingsPreferenceConst;
import nodomain.freeyourgadget.gadgetbridge.deviceevents.GBDeviceEventCallControl;
import nodomain.freeyourgadget.gadgetbridge.deviceevents.GBDeviceEventNotificationControl;
import nodomain.freeyourgadget.gadgetbridge.deviceevents.GBDeviceEventUpdatePreferences;
import nodomain.freeyourgadget.gadgetbridge.model.CallSpec;
import nodomain.freeyourgadget.gadgetbridge.model.CannedMessagesSpec;
import nodomain.freeyourgadget.gadgetbridge.model.NotificationSpec;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.Notification;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.Notification2;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.Notification3;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.NotificationDismiss;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.NotificationIconPackage;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.NotificationIconRequest;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.NotificationId;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.NotificationReply;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.ReplyMsg;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;
import nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.XiaomiConnectionDiagnostics;
import nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.XiaomiPreferences;
import nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.XiaomiRobustnessPolicy;
import nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.XiaomiSupport;
import nodomain.freeyourgadget.gadgetbridge.util.LimitedQueue;
import nodomain.freeyourgadget.gadgetbridge.util.NotificationUtils;
import nodomain.freeyourgadget.gadgetbridge.util.Prefs;
import nodomain.freeyourgadget.gadgetbridge.util.StringUtils;

import static nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.XiaomiBitmapUtils.convertToPixelFormat;
import static nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.XiaomiBitmapUtils.getPixelFormatString;

public class XiaomiNotificationService extends AbstractXiaomiService implements XiaomiDataUploadService.Callback {
    private static final Logger LOG = LoggerFactory.getLogger(XiaomiNotificationService.class);

    private static final SimpleDateFormat TIMESTAMP_SDF = new SimpleDateFormat("yyyyMMdd'T'HHmmss", Locale.ROOT);

    public static final int COMMAND_TYPE = 7;

    public static final int CMD_NOTIFICATION_SEND = 0;
    public static final int CMD_NOTIFICATION_DISMISS = 1;
    public static final int CMD_CALL_REJECT = 2;
    // Meaning unconfirmed (call answer/end are candidates only):
    // watched and counted in diagnostics if the watch sends them,
    // never acted on and never sent by this code.
    public static final int CMD_UNKNOWN_3 = 3;
    public static final int CMD_UNKNOWN_4 = 4;
    public static final int CMD_CALL_IGNORE = 5;
    public static final int CMD_SCREEN_ON_ON_NOTIFICATIONS_GET = 6;
    public static final int CMD_SCREEN_ON_ON_NOTIFICATIONS_SET = 7;
    public static final int CMD_OPEN_ON_PHONE = 8;
    public static final int CMD_CANNED_MESSAGES_GET = 9;
    public static final int CMD_CANNED_MESSAGES_SET = 12; // also canned message reply
    public static final int CMD_CALL_REPLY_SEND = 13;
    public static final int CMD_CALL_REPLY_ACK = 14;
    public static final int CMD_NOTIFICATION_ICON_REQUEST = 15;
    public static final int CMD_NOTIFICATION_ICON_QUERY = 16;

    // Maintain a queue of the last seen package names, since the band will send
    // requests with the package name truncated, and without an ID
    private final Queue<String> mPackages = new LinkedList<>();

    // Keep track of package names and keys for notification dismissal
    private final LimitedQueue<Integer, String> mNotificationPackageName = new LimitedQueue<>(128);
    private final LimitedQueue<Integer, String> mNotificationKey = new LimitedQueue<>(128);

    private String iconPackageName;
    // Reply safety state: the experiment is blocked in every
    // call phase (incoming, outgoing, answered), and a canned
    // SMS reply may only be sent while an incoming call is
    // ringing and the returned destination matches its number.
    private volatile XiaomiRobustnessPolicy.CallPhase callPhase =
            XiaomiRobustnessPolicy.CallPhase.NONE;
    private volatile String incomingCallNumber;
    // Stage 2 of the replies experiment: the one app
    // notification sent with isCall + repliesAllowed, as a
    // pure state machine (see
    // XiaomiRobustnessPolicy.IsCallTestGuard for the full
    // transition rules). Only the first eligible notification
    // per connection is sent this way; while it is
    // outstanding no canned SMS reply is sent and a watch
    // reject/ignore is recorded only, in every call phase.
    // The guard clears on watch dismiss or phone-side delete
    // of that notification, on the experiment being switched
    // off or the records cleared (synced below), or on
    // disconnect; a returned reply and a reject/ignore do
    // not clear it.
    private final XiaomiRobustnessPolicy.IsCallTestGuard isCallTestGuard =
            new XiaomiRobustnessPolicy.IsCallTestGuard();
    // Last debug-screen stop generation this service has
    // applied to the guard (see
    // XiaomiConnectionDiagnostics.repliesTestStopGeneration).
    private volatile int seenRepliesTestStopGeneration =
            XiaomiConnectionDiagnostics.repliesTestStopGeneration();

    /** Apply a debug-screen stop (switch off / records
     * cleared) to the guard, so the user stopping the
     * experiment also ends the SMS/reject guard. The
     * one-per-connection sent mark stays. */
    private void syncRepliesTestStop() {
        final int generation =
                XiaomiConnectionDiagnostics.repliesTestStopGeneration();
        if (generation != seenRepliesTestStopGeneration) {
            seenRepliesTestStopGeneration = generation;
            if (isCallTestGuard.onExperimentStopped()) {
                XiaomiConnectionDiagnostics.event(
                        "isCall replies test guard ended by switch off"
                                + " or records cleared");
            }
        }
    }

    public XiaomiNotificationService(final XiaomiSupport support) {
        super(support);
    }

    @Override
    public void initialize() {
        // We intentionally do not clear the queues, so that we don't lose track if the device briefly loses connection

        getSupport().sendCommand("get screen on on notifications", COMMAND_TYPE, CMD_SCREEN_ON_ON_NOTIFICATIONS_GET);
        requestCannedMessages();
    }

    @Override
    public XiaomiRobustnessPolicy.HandleResult handleCommand(final XiaomiProto.Command cmd) {
        syncRepliesTestStop();
        final GBDeviceEventCallControl deviceEvtCallControl = new GBDeviceEventCallControl();
        final GBDeviceEventNotificationControl deviceEvtNotificationControl = new GBDeviceEventNotificationControl();

        switch (cmd.getSubtype()) {
            case CMD_NOTIFICATION_DISMISS:
                LOG.info("Watch dismiss {} notifications", cmd.getNotification().getNotificationDismiss().getNotificationIdCount());
                for (final var notificationId : cmd.getNotification().getNotificationDismiss().getNotificationIdList()) {
                    if (isCallTestGuard.onDismissed(notificationId.getId())) {
                        XiaomiConnectionDiagnostics
                                .onIsCallTestDismissedOrDeleted(true);
                    }
                    LOG.debug("Watch dismiss {}", notificationId.getId());
                    deviceEvtNotificationControl.handle = notificationId.getId();
                    deviceEvtNotificationControl.event = GBDeviceEventNotificationControl.Event.DISMISS;
                    getSupport().evaluateGBDeviceEvent(deviceEvtNotificationControl);
                }
                return XiaomiRobustnessPolicy.HandleResult.HANDLED;
            case CMD_CALL_REJECT:
                if (isCallTestGuard.onRejectOrIgnore()) {
                    // Reject while the isCall test notification
                    // is outstanding: evidence the watch showed
                    // call controls, nothing to act on. This
                    // holds in every call phase, a real incoming
                    // call included: the command carries no
                    // notification id, so a tap on the test
                    // notification cannot be told apart from a
                    // tap on the real call, and passing it
                    // through could reject a call the user
                    // meant to keep. The guard stays up; it ends
                    // by dismiss/delete, switch off, clear, or
                    // disconnect (disclosed on the debug screen).
                    XiaomiConnectionDiagnostics
                            .onIsCallTestRejectOrIgnore(true);
                    return XiaomiRobustnessPolicy.HandleResult.HANDLED;
                }
                LOG.debug("Reject call");
                deviceEvtCallControl.event = GBDeviceEventCallControl.Event.REJECT;
                getSupport().evaluateGBDeviceEvent(deviceEvtCallControl);
                return XiaomiRobustnessPolicy.HandleResult.HANDLED;
            case CMD_CALL_IGNORE:
                if (isCallTestGuard.onRejectOrIgnore()) {
                    // As CMD_CALL_REJECT above: recorded only
                    // while the test notification is
                    // outstanding, in every call phase.
                    XiaomiConnectionDiagnostics
                            .onIsCallTestRejectOrIgnore(false);
                    return XiaomiRobustnessPolicy.HandleResult.HANDLED;
                }
                LOG.debug("Ignore call");
                deviceEvtCallControl.event = GBDeviceEventCallControl.Event.IGNORE;
                getSupport().evaluateGBDeviceEvent(deviceEvtCallControl);
                return XiaomiRobustnessPolicy.HandleResult.HANDLED;
            case CMD_SCREEN_ON_ON_NOTIFICATIONS_GET:
                if (!(cmd.hasNotification() && cmd.getNotification().hasScreenOnOnNotifications())) return XiaomiRobustnessPolicy.HandleResult.DROPPED_MISSING_REQUIRED;
                final boolean screenOnOnNotifications = cmd.getNotification().getScreenOnOnNotifications();
                LOG.debug("Got screen on on notifications: {}", screenOnOnNotifications);
                final GBDeviceEventUpdatePreferences eventUpdatePreferences = new GBDeviceEventUpdatePreferences(
                        DeviceSettingsPreferenceConst.PREF_SCREEN_ON_ON_NOTIFICATIONS,
                        screenOnOnNotifications
                ).withPreference(
                        XiaomiPreferences.FEAT_SCREEN_ON_ON_NOTIFICATIONS,
                        true
                );
                getSupport().evaluateGBDeviceEvent(eventUpdatePreferences);
                return XiaomiRobustnessPolicy.HandleResult.HANDLED;
            case CMD_OPEN_ON_PHONE:
                LOG.debug("Open on phone {}", cmd.getNotification().getOpenOnPhone().getId());
                deviceEvtNotificationControl.handle = cmd.getNotification().getOpenOnPhone().getId();
                deviceEvtNotificationControl.event = GBDeviceEventNotificationControl.Event.OPEN;
                getSupport().evaluateGBDeviceEvent(deviceEvtNotificationControl);
                return XiaomiRobustnessPolicy.HandleResult.HANDLED;
            case CMD_CANNED_MESSAGES_GET:
                if (!(cmd.hasNotification() && cmd.getNotification().hasCannedMessages())) return XiaomiRobustnessPolicy.HandleResult.DROPPED_MISSING_REQUIRED;
                handleCannedMessages(cmd.getNotification().getCannedMessages());
                return XiaomiRobustnessPolicy.HandleResult.HANDLED;
            case CMD_CALL_REPLY_SEND:
                handleCannedSmsReply(cmd.getNotification().getNotificationReply());
                return XiaomiRobustnessPolicy.HandleResult.HANDLED;
            case CMD_NOTIFICATION_ICON_REQUEST:
                handleNotificationIconRequest(cmd.getNotification().getNotificationIconRequest());
                return XiaomiRobustnessPolicy.HandleResult.HANDLED;
            case CMD_NOTIFICATION_ICON_QUERY:
                handleNotificationIconQuery(cmd.getNotification().getNotificationIconQuery());
                return XiaomiRobustnessPolicy.HandleResult.HANDLED;
        }

        LOG.warn("Unhandled notification command {}", cmd.getSubtype());
        return XiaomiRobustnessPolicy.HandleResult.UNKNOWN_SUBTYPE;
    }

    @Override
    public boolean onSendConfiguration(final String config, final Prefs prefs) {
        switch (config) {
            case DeviceSettingsPreferenceConst.PREF_SCREEN_ON_ON_NOTIFICATIONS:
                setScreenOnOnNotifications();
                return true;
        }

        return super.onSendConfiguration(config, prefs);
    }

    public void onNotification(final NotificationSpec notificationSpec) {
        if (!getDevicePrefs().getBoolean(DeviceSettingsPreferenceConst.PREF_SEND_APP_NOTIFICATIONS, true)) {
            LOG.debug("App notifications disabled - ignoring");
            return;
        }

        final var notification3 = Notification3.newBuilder()
                .setId(notificationSpec.getId())
                .setUnknown4("") // ?
                .setTimestamp(TIMESTAMP_SDF.format(new Date(notificationSpec.getWhen())));

        if (notificationSpec.getSourceAppId() != null) {
            notification3.setPackage(notificationSpec.getSourceAppId());
        } else {
            notification3.setPackage(BuildConfig.APPLICATION_ID);
        }

        mNotificationPackageName.add(notificationSpec.getId(), notificationSpec.getSourceAppId());
        mNotificationKey.add(notificationSpec.getId(), notificationSpec.getKey());

        mPackages.add(notification3.getPackage());
        if (mPackages.size() > 32) {
            mPackages.poll();
        }

        // The watch does not show a notification without a body, so title and body are always sent, empty or not
        notification3.setTitle(StringUtils.getFirstOf(notificationSpec.getSender(), notificationSpec.getTitle()));
        notification3.setBody(StringUtils.ensureNotNull(notificationSpec.getBody()));
        // Replies experiment, stage 2 (debug screen, off by
        // default, one connection only). Stage 1 (repliesAllowed
        // alone on an app notification) was measured on device:
        // no reply option appeared, consistent with the proto
        // note that repliesAllowed is only for calls. Stage 2
        // changes that one variable: the first eligible app
        // notification of the connection is also sent with
        // isCall, like a real incoming call but keeping its own
        // package, app name, title, body, key and openOnPhone.
        // Only app notifications without a phone number in any
        // sent field (title, body, sender, app name, package
        // name), never during any call (incoming, outgoing or
        // answered), and only one per connection. While it is
        // outstanding no canned SMS reply is sent at all and a
        // watch reject/ignore is recorded only, in every call
        // phase (see handleCannedSmsReply and
        // CMD_CALL_REJECT/IGNORE), so this measures whether
        // the watch offers and returns a canned reply without
        // sending anything.
        syncRepliesTestStop();
        if (XiaomiRobustnessPolicy.repliesAllowedForAppNotification(
                XiaomiConnectionDiagnostics.repliesAllowedTestForCurrentConnection(),
                callPhase.blocksRepliesExperiment(),
                notification3.getTitle(), notification3.getBody(),
                notificationSpec.getSender(),
                notificationSpec.getSourceName(),
                notificationSpec.getSourceAppId())
                && isCallTestGuard.tryMarkSent(notificationSpec.getId())) {
            notification3.setIsCall(true);
            notification3.setRepliesAllowed(true);
            XiaomiConnectionDiagnostics.onIsCallTestSent();
        }

        if (notificationSpec.getSourceName() != null) {
            notification3.setAppName(notificationSpec.getSourceName());
        } else {
            // Should never happen, but notification is not shown otherwise
            notification3.setAppName("UNKNOWN");
        }

        if (notificationSpec.getKey() != null) {
            notification3.setKey(notificationSpec.getKey());
            notification3.setOpenOnPhone(true);
        }

        final var notification2 = Notification2.newBuilder()
                .setNotification3(notification3)
                .build();

        final var notification = Notification.newBuilder()
                .setNotification2(notification2)
                .build();

        getSupport().sendCommand(
                "send notification " + notificationSpec.getId(),
                XiaomiProto.Command.newBuilder()
                        .setType(COMMAND_TYPE)
                        .setSubtype(CMD_NOTIFICATION_SEND)
                        .setNotification(notification)
                        .build()
        );
    }

    public void onDeleteNotification(final int id) {
        syncRepliesTestStop();
        if (isCallTestGuard.onDeleted(id)) {
            XiaomiConnectionDiagnostics.onIsCallTestDismissedOrDeleted(false);
        }
        if (!getDevicePrefs().getBoolean(DeviceSettingsPreferenceConst.PREF_SEND_APP_NOTIFICATIONS, true)) {
            LOG.debug("App notifications disabled - ignoring delete");
            return;
        }

        if (mNotificationPackageName.lookup(id) == null) {
            LOG.warn("Unable to lookup notification {} to delete", id);
            return;
        }

        final var notificationId = NotificationId.newBuilder()
                .setId(id)
                .setPackage(mNotificationPackageName.lookup(id));

        // Only notifications posted through NotificationListener carry a key, and the field is
        // optional on the wire
        final String key = mNotificationKey.lookup(id);
        if (key != null) {
            notificationId.setKey(key);
        }

        final var notificationDismiss = NotificationDismiss.newBuilder()
                .addNotificationId(notificationId)
                .build();

        final var notification = Notification.newBuilder()
                .setNotificationDismiss(notificationDismiss)
                .build();

        getSupport().sendCommand(
                "delete notification " + id,
                XiaomiProto.Command.newBuilder()
                        .setType(COMMAND_TYPE)
                        .setSubtype(CMD_NOTIFICATION_DISMISS)
                        .setNotification(notification)
                        .build()
        );
    }

    @Override
    public void onDisconnect() {
        callPhase = XiaomiRobustnessPolicy.CallPhase.NONE;
        incomingCallNumber = null;
        isCallTestGuard.onDisconnect();
        seenRepliesTestStopGeneration =
                XiaomiConnectionDiagnostics.repliesTestStopGeneration();
    }

    public void onSetCallState(final CallSpec callSpec) {
        if (callSpec.getCommand() == CallSpec.CALL_OUTGOING) {
            // An outgoing call also blocks the repliesAllowed
            // experiment; it is not an incoming call, so no
            // canned SMS reply may be sent for it either.
            callPhase = XiaomiRobustnessPolicy.CallPhase.OUTGOING;
            incomingCallNumber = null;
            return;
        }
        if (callSpec.getCommand() == CallSpec.CALL_START
                || callSpec.getCommand() == CallSpec.CALL_ACCEPT) {
            // Answered: no longer ringing, so a canned SMS reply
            // must not send or reject; the experiment stays
            // blocked while the call is in progress.
            callPhase = XiaomiRobustnessPolicy.CallPhase.ANSWERED;
            incomingCallNumber = null;
        } else if (callSpec.getCommand() == CallSpec.CALL_INCOMING) {
            callPhase = XiaomiRobustnessPolicy.CallPhase.INCOMING_RINGING;
            incomingCallNumber = callSpec.getNumber();
        } else {
            callPhase = XiaomiRobustnessPolicy.CallPhase.NONE;
            incomingCallNumber = null;
        }
        if (callSpec.getCommand() != CallSpec.CALL_INCOMING) {
            final var notification4 = NotificationDismiss.newBuilder()
                    .addNotificationId(NotificationId.newBuilder().setId(0).setPackage("phone"));

            final var notification = Notification.newBuilder()
                    .setNotificationDismiss(notification4)
                    .build();

            getSupport().sendCommand(
                    "send call end",
                    XiaomiProto.Command.newBuilder()
                            .setType(COMMAND_TYPE)
                            .setSubtype(CMD_NOTIFICATION_DISMISS)
                            .setNotification(notification)
                            .build()
            );
            return;
        }

        final var notification3 = Notification3.newBuilder()
                .setId(0) // ?
                .setUnknown4("") // ?
                .setIsCall(true)
                .setRepliesAllowed(canSendSms())
                .setTimestamp(TIMESTAMP_SDF.format(new Date()));

        notification3.setPackage("phone");
        notification3.setAppName("phone");

        if (callSpec.getName() != null) {
            notification3.setTitle(callSpec.getName());
        } else {
            notification3.setTitle("?");
        }
        if (callSpec.getNumber() != null) {
            notification3.setBody(callSpec.getNumber());
        } else {
            notification3.setBody("?");
        }

        final var notification2 = Notification2.newBuilder()
                .setNotification3(notification3)
                .build();

        final var notification = Notification.newBuilder()
                .setNotification2(notification2)
                .build();

        getSupport().sendCommand(
                "send call",
                XiaomiProto.Command.newBuilder()
                        .setType(COMMAND_TYPE)
                        .setSubtype(CMD_NOTIFICATION_SEND)
                        .setNotification(notification)
                        .build()
        );
    }

    private void setScreenOnOnNotifications() {
        final Prefs prefs = getDevicePrefs();

        final boolean screenOnOnNotificationsEnabled = prefs.getBoolean(DeviceSettingsPreferenceConst.PREF_SCREEN_ON_ON_NOTIFICATIONS, true);

        LOG.info("Setting screen on on notification: {}", screenOnOnNotificationsEnabled);

        getSupport().sendCommand(
                "set screen on on notification",
                XiaomiProto.Command.newBuilder()
                        .setType(COMMAND_TYPE)
                        .setSubtype(CMD_SCREEN_ON_ON_NOTIFICATIONS_SET)
                        .setNotification(Notification.newBuilder().setScreenOnOnNotifications(screenOnOnNotificationsEnabled).build())
                        .build()
        );
    }

    public void onSetCannedMessages(final CannedMessagesSpec cannedMessagesSpec) {
        if (cannedMessagesSpec.getType() != CannedMessagesSpec.TYPE_REJECTEDCALLS) {
            LOG.warn("Got unsupported canned messages type: {}", cannedMessagesSpec.getType());
            return;
        }

        final int minReplies = getDevicePrefs().getInt(XiaomiPreferences.PREF_CANNED_MESSAGES_MIN, 0);
        final int maxReplies = getDevicePrefs().getInt(XiaomiPreferences.PREF_CANNED_MESSAGES_MAX, 0);

        if (maxReplies == 0) {
            LOG.warn("Attempting to set canned messages, but max replies is 0");
            return;
        }

        final var cannedMessagesBuilder = ReplyMsg.newBuilder()
                .setMinReplies(minReplies)
                .setMaxReplies(maxReplies);
        int i = 0;
        for (final String cannedMessage : cannedMessagesSpec.getCannedMessages()) {
            if (i >= maxReplies) {
                LOG.warn("Got too many canned messages ({}), limit is {}", cannedMessagesSpec.getCannedMessages().length, maxReplies);
                break;
            }

            cannedMessagesBuilder.addReply(cannedMessage);

            i++;
        }

        for (; i < minReplies; i++) {
            cannedMessagesBuilder.addReply("-");
        }

        final var notificationBuilder = Notification.newBuilder()
                .setCannedMessages(cannedMessagesBuilder);

        getSupport().sendCommand(
                "set canned messages",
                XiaomiProto.Command.newBuilder()
                        .setType(COMMAND_TYPE)
                        .setSubtype(CMD_CANNED_MESSAGES_SET)
                        .setNotification(notificationBuilder)
                        .build()
        );
    }

    public void requestCannedMessages() {
        getSupport().sendCommand(
                "get canned messages",
                XiaomiProto.Command.newBuilder()
                        .setType(COMMAND_TYPE)
                        .setSubtype(CMD_CANNED_MESSAGES_GET)
                        .setNotification(Notification.newBuilder().setUnknown8(1))
                        .build()
        );
    }

    public void handleCannedMessages(final ReplyMsg cannedMessages) {
        LOG.info("Got {} canned messages", cannedMessages.getReplyCount());
        // Counts only; the message texts are not recorded. The canned
        // replies settings screen appears only when maxReplies > 0.
        XiaomiConnectionDiagnostics.note("cannedMessages count=" + cannedMessages.getReplyCount()
                + " min=" + cannedMessages.getMinReplies()
                + " max=" + cannedMessages.getMaxReplies());

        final int minReplies = cannedMessages.getMinReplies();
        final int maxReplies = cannedMessages.getMaxReplies();
        final GBDeviceEventUpdatePreferences gbDeviceEventUpdatePreferences = new GBDeviceEventUpdatePreferences()
                .withPreference(XiaomiPreferences.PREF_CANNED_MESSAGES_MIN, minReplies)
                .withPreference(XiaomiPreferences.PREF_CANNED_MESSAGES_MAX, maxReplies);

        int i = 1;
        for (final String reply : cannedMessages.getReplyList()) {
            gbDeviceEventUpdatePreferences.withPreference("canned_message_dismisscall_" + i, reply);
            i++;

            if (i > maxReplies || i > 16) {
                LOG.warn("Got too many canned messages ({})", i);
                break;
            }
        }

        for (int j = i; j <= maxReplies; j++) {
            gbDeviceEventUpdatePreferences.withPreference("canned_message_dismisscall_" + j, null);
        }

        getSupport().evaluateGBDeviceEvent(gbDeviceEventUpdatePreferences);
    }

    public boolean canSendSms() {
        return getSupport().getContext().checkSelfPermission(Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED;
    }

    private void handleNotificationIconQuery(final NotificationIconPackage notificationIconPackage) {
        LOG.debug("Watch querying notification icon for {}", notificationIconPackage.getPackage());

        iconPackageName = notificationIconPackage.getPackage();

        if (NotificationUtils.getAppIcon(getSupport().getContext(), iconPackageName) == null) {
            // Attempt to find truncated package name
            for (final String fullPackage : mPackages) {
                if (fullPackage.startsWith(iconPackageName)) {
                    iconPackageName = fullPackage;
                    break;
                }
            }

            if (iconPackageName.equals(notificationIconPackage.getPackage())) {
                LOG.warn("Failed to match a full package for {}", iconPackageName);
                return;
            }

            if (NotificationUtils.getAppIcon(getSupport().getContext(), iconPackageName) == null) {
                LOG.warn("Failed to find icon for {} and {}", notificationIconPackage.getPackage(), iconPackageName);
                return;
            }
        }

        getSupport().sendCommand(
                "send notification reply for " + iconPackageName,
                XiaomiProto.Command.newBuilder()
                        .setType(COMMAND_TYPE)
                        .setSubtype(CMD_NOTIFICATION_ICON_REQUEST)
                        .setNotification(Notification.newBuilder()
                                .setNotificationIconReply(notificationIconPackage)
                        ).build()
        );
    }

    private void handleCannedSmsReply(final NotificationReply notificationReply) {
        final String phoneNumber = notificationReply.getNumber();
        final String message = notificationReply.getMessage();
        syncRepliesTestStop();
        final boolean isCallTestOutstanding = isCallTestGuard.isOutstanding();
        if (!XiaomiRobustnessPolicy.canSendCannedSmsReply(
                callPhase, phoneNumber, incomingCallNumber,
                isCallTestOutstanding)) {
            // Not a canned SMS reply to the ringing incoming
            // call: for example a reply to an app notification
            // under the repliesAllowed experiment (whatever shape
            // its destination has, phone-shaped included), a
            // reply during an outgoing or answered call, or a
            // destination that does not match the ringing call.
            // Record that a reply came back, by length only, and
            // never send an SMS, reject a call or act on it.
            // The guard stays up: the test notification may
            // still be on the watch, and a further operation
            // on it must not reach a real call. It ends by
            // dismiss/delete, switch off, clear, or disconnect.
            if (isCallTestGuard.onReplyReturned()) {
                XiaomiConnectionDiagnostics.onIsCallTestReplyReturned(
                        message == null ? 0 : message.length());
            } else {
                XiaomiConnectionDiagnostics.event("notification reply received"
                        + " messageLength=" + (message == null ? 0 : message.length())
                        + " not sent");
            }
            LOG.warn("Watch reply outside a matching incoming call; recorded, not sent");
            ackSmsReply(false);
            return;
        }
        XiaomiConnectionDiagnostics.event("call reply received phone destination");

        if (message == null) {
            LOG.warn("Missing message for sms reply");
            ackSmsReply(false);
            return;
        }

        // Message text and number are not logged.
        LOG.debug("Sending canned SMS reply and rejecting the incoming call");

        final GBDeviceEventNotificationControl devEvtNotificationControl = new GBDeviceEventNotificationControl();
        devEvtNotificationControl.handle = -1;
        devEvtNotificationControl.phoneNumber = phoneNumber;
        devEvtNotificationControl.reply = message;
        devEvtNotificationControl.event = GBDeviceEventNotificationControl.Event.REPLY;
        getSupport().evaluateGBDeviceEvent(devEvtNotificationControl);

        final GBDeviceEventCallControl rejectCallCmd = new GBDeviceEventCallControl(GBDeviceEventCallControl.Event.REJECT);
        getSupport().evaluateGBDeviceEvent(rejectCallCmd);

        // FIXME probably premature
        ackSmsReply(true);
    }

    private void ackSmsReply(final boolean success) {
        getSupport().sendCommand(
                "ack sms reply success=" + success,
                XiaomiProto.Command.newBuilder()
                        .setType(COMMAND_TYPE)
                        .setSubtype(CMD_CALL_REPLY_ACK)
                        .setNotification(Notification.newBuilder()
                                .setNotificationReplyStatus(success ? 0 : 1)
                        ).build()
        );
    }

    private void handleNotificationIconRequest(final NotificationIconRequest notificationIconRequest) {
        if (iconPackageName == null) {
            LOG.warn("No icon package name");
            return;
        }

        final int status = notificationIconRequest.getStatus();
        final int pixelFormat = notificationIconRequest.getPixelFormat();

        final int size = notificationIconRequest.getSize();
        LOG.debug("Got notification icon request for size {} for {}, status={}, pixelFormat={} ({})",
                size,
                iconPackageName,
                status,
                getPixelFormatString(pixelFormat),
                pixelFormat);

        if (status != 0) {
            return;
        }

        final Drawable icon = NotificationUtils.getAppIcon(getSupport().getContext(), iconPackageName);
        if (icon == null) {
            // FIXME the packageName is sometimes truncated
            LOG.warn("Failed to get icon for {}", iconPackageName);
            return;
        }

        final byte[] bitmap = convertToPixelFormat(pixelFormat, icon, size, size);
        if (bitmap == null || bitmap.length == 0) {
            LOG.error("Failed to convert app icon");
            return;
        }

        getSupport().getDataUploadService().setCallback(this);
        getSupport().getDataUploadService().requestUpload(XiaomiDataUploadService.TYPE_NOTIFICATION_ICON, bitmap);
    }

    @Override
    public void onUploadFinish(final boolean success) {
        LOG.debug("Notification icon upload finished: {}", success);
        getSupport().getConnectionSpecificSupport().runOnQueue(
                "notification icon upload finish",
                () -> getSupport().getDataUploadService().setCallback(null)
        );
    }

    @Override
    public void onUploadProgress(final int progressPercent) {
        LOG.debug("Notification icon upload progress: {}", progressPercent);
    }
}
