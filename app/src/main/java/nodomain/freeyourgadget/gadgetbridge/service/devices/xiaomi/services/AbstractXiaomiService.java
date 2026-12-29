/*  Copyright (C) 2023-2024 José Rebelo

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

import android.content.Context;
import android.os.SystemClock;

import java.util.HashMap;
import java.util.Map;

import nodomain.freeyourgadget.gadgetbridge.GBApplication;
import nodomain.freeyourgadget.gadgetbridge.devices.xiaomi.XiaomiCoordinator;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;
import nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.XiaomiRobustnessPolicy;
import nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.XiaomiSupport;
import nodomain.freeyourgadget.gadgetbridge.util.Prefs;
import nodomain.freeyourgadget.gadgetbridge.util.preferences.DevicePrefs;

public abstract class AbstractXiaomiService {
    // Live-change sweep: settings are fetched once at initialize(), so a
    // change made on the watch while connected would otherwise stay
    // invisible until reconnect. Re-fetching uses only GET commands this
    // code already sends, throttled so opening the settings screen (or a
    // burst of set acknowledgements) cannot flood the link.
    static final long SETTINGS_REFRESH_THROTTLE_MS = 30_000L;
    static final long SET_ACK_GET_THROTTLE_MS = 3_000L;

    private final XiaomiSupport mSupport;
    private long lastSettingsRefreshMs = -SETTINGS_REFRESH_THROTTLE_MS;
    private final Map<Integer, Long> lastSetAckGetMs = new HashMap<>();

    public AbstractXiaomiService(final XiaomiSupport support) {
        this.mSupport = support;
    }

    public void setContext(final Context context) {

    }

    public abstract XiaomiRobustnessPolicy.HandleResult handleCommand(final XiaomiProto.Command cmd);

    public void initialize() {

    }

    /** Stamp the settings fetch initialize() just performed. */
    protected final void markSettingsFetched() {
        lastSettingsRefreshMs = SystemClock.elapsedRealtime();
    }

    /** True at most once per throttle window; stamps when it returns true. */
    protected final boolean shouldRefreshSettings() {
        final long now = SystemClock.elapsedRealtime();
        if (now - lastSettingsRefreshMs < SETTINGS_REFRESH_THROTTLE_MS) {
            return false;
        }
        lastSettingsRefreshMs = now;
        return true;
    }

    /**
     * After a set-type command arrives (our own acknowledgement or a
     * change pushed by the watch), re-read the value with the existing
     * GET so stored preferences match the watch. Throttled per subtype.
     */
    protected final void requestGetAfterSet(final String label, final int commandType, final int getSubtype) {
        final long now = SystemClock.elapsedRealtime();
        final Long last = lastSetAckGetMs.get(getSubtype);
        if (last != null && now - last < SET_ACK_GET_THROTTLE_MS) {
            return;
        }
        lastSetAckGetMs.put(getSubtype, now);
        getSupport().sendCommand(label, commandType, getSubtype);
    }

    public void dispose() {

    }

    /**
     * Handle a preference change.
     * @param config the preference key
     * @param prefs the device preferences
     * @return true if the preference was handled, false otherwise
     */
    public boolean onSendConfiguration(final String config, final Prefs prefs) {
        return false;
    }

    public XiaomiSupport getSupport() {
        return mSupport;
    }

    protected XiaomiCoordinator getCoordinator() {
        return (XiaomiCoordinator) getSupport().getDevice().getDeviceCoordinator();
    }

    protected DevicePrefs getDevicePrefs() {
        return GBApplication.getDevicePrefs(getSupport().getDevice());
    }

    public void onDisconnect() {}
}
