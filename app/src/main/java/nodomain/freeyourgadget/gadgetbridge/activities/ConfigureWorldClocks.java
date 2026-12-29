/*  Copyright (C) 2022-2024 Arjan Schrijver, Daniel Dakhno, José Rebelo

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
package nodomain.freeyourgadget.gadgetbridge.activities;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Bundle;
import android.view.MenuItem;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.localbroadcastmanager.content.LocalBroadcastManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.floatingactionbutton.FloatingActionButton;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.UUID;

import nodomain.freeyourgadget.gadgetbridge.GBApplication;
import nodomain.freeyourgadget.gadgetbridge.R;
import nodomain.freeyourgadget.gadgetbridge.activities.devicesettings.DeviceSettingsPreferenceConst;
import nodomain.freeyourgadget.gadgetbridge.adapter.GBWorldClockListAdapter;
import nodomain.freeyourgadget.gadgetbridge.database.DBHandler;
import nodomain.freeyourgadget.gadgetbridge.database.DBHelper;
import nodomain.freeyourgadget.gadgetbridge.devices.DeviceCoordinator;
import nodomain.freeyourgadget.gadgetbridge.entities.DaoSession;
import nodomain.freeyourgadget.gadgetbridge.entities.Device;
import nodomain.freeyourgadget.gadgetbridge.entities.User;
import nodomain.freeyourgadget.gadgetbridge.entities.WorldClock;
import nodomain.freeyourgadget.gadgetbridge.impl.GBDevice;
import nodomain.freeyourgadget.gadgetbridge.model.DeviceService;
import nodomain.freeyourgadget.gadgetbridge.util.StringUtils;


public class ConfigureWorldClocks extends AbstractGBActivity {
    private static final Logger LOG = LoggerFactory.getLogger(ConfigureWorldClocks.class);

    private static final int REQ_CONFIGURE_WORLD_CLOCK = 1;

    private GBWorldClockListAdapter mGBWorldClockListAdapter;
    private GBDevice gbDevice;

    private BroadcastReceiver timeTickBroadcastReceiver;
    private BroadcastReceiver worldClocksBroadcastReceiver;
    private long lastSentToDeviceMs = 0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        setContentView(R.layout.activity_configure_world_clocks);

        gbDevice = getIntent().getParcelableExtra(GBDevice.EXTRA_DEVICE);

        mGBWorldClockListAdapter = new GBWorldClockListAdapter(this, gbDevice.getDeviceCoordinator().supportsDisabledWorldClocks(gbDevice));

        final RecyclerView worldClocksRecyclerView = findViewById(R.id.world_clock_list);
        worldClocksRecyclerView.setHasFixedSize(true);
        worldClocksRecyclerView.setLayoutManager(new LinearLayoutManager(this));
        worldClocksRecyclerView.setAdapter(mGBWorldClockListAdapter);
        updateWorldClocksFromDB();

        final FloatingActionButton fab = findViewById(R.id.fab);
        fab.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final DeviceCoordinator coordinator = gbDevice.getDeviceCoordinator();

                int deviceSlots = coordinator.getWorldClocksSlotCount();

                if (mGBWorldClockListAdapter.getItemCount() >= deviceSlots) {
                    // No more free slots
                    new MaterialAlertDialogBuilder(v.getContext())
                            .setTitle(R.string.world_clock_no_free_slots_title)
                            .setMessage(getBaseContext().getString(R.string.world_clock_no_free_slots_description, String.format(Locale.getDefault(), "%d", deviceSlots)))
                            .setIcon(R.drawable.ic_warning)
                            .setPositiveButton(android.R.string.ok, new DialogInterface.OnClickListener() {
                                @Override
                                public void onClick(final DialogInterface dialog, final int whichButton) {
                                }
                            })
                            .show();
                    return;
                }

                final WorldClock worldClock;
                try (DBHandler db = GBApplication.acquireDB()) {
                    final DaoSession daoSession = db.getDaoSession();
                    final Device device = DBHelper.getDevice(gbDevice, daoSession);
                    final User user = DBHelper.getUser(daoSession);
                    worldClock = createDefaultWorldClock(device, user);
                } catch (final Exception e) {
                    LOG.error("Error accessing database", e);
                    return;
                }

                configureWorldClock(worldClock, true);
            }
        });
    }

    @Override
    protected void onStart() {
        super.onStart();

        timeTickBroadcastReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(final Context context, Intent intent) {
                if (Intent.ACTION_TIME_TICK.equals(intent.getAction())) {
                    // Refresh the UI, to update the current time in each timezone
                    mGBWorldClockListAdapter.notifyDataSetChanged();
                }
            }
        };

        ContextCompat.registerReceiver(this, timeTickBroadcastReceiver, new IntentFilter(Intent.ACTION_TIME_TICK), ContextCompat.RECEIVER_EXPORTED);

        worldClocksBroadcastReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(final Context context, Intent intent) {
                if (DeviceService.ACTION_SAVE_WORLD_CLOCKS.equals(intent.getAction())) {
                    updateWorldClocksFromDB();
                }
            }
        };
        LocalBroadcastManager.getInstance(this).registerReceiver(
                worldClocksBroadcastReceiver,
                new IntentFilter(DeviceService.ACTION_SAVE_WORLD_CLOCKS));
    }

    @Override
    protected void onStop() {
        super.onStop();

        if (timeTickBroadcastReceiver != null) {
            unregisterReceiver(timeTickBroadcastReceiver);
        }
        if (worldClocksBroadcastReceiver != null) {
            LocalBroadcastManager.getInstance(this)
                    .unregisterReceiver(worldClocksBroadcastReceiver);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        // Reload from the DB (it may have been synced while this
        // screen was in the background) and re-read from the watch
        // on entry, throttled in the device support. Right after
        // our own send (returning from the editor) the re-read is
        // skipped once, so a not-yet-applied list cannot resurrect
        // a just-deleted city.
        updateWorldClocksFromDB();
        if (gbDevice != null && gbDevice.isInitialized()
                && System.currentTimeMillis() - lastSentToDeviceMs > 5_000L) {
            GBApplication.deviceService(gbDevice)
                    .onReadConfiguration(DeviceSettingsPreferenceConst.PREF_WORLD_CLOCKS);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);

        if (requestCode == REQ_CONFIGURE_WORLD_CLOCK && resultCode == Activity.RESULT_OK) {
            updateWorldClocksFromDB();
            sendWorldClocksToDevice();
        }
    }

    private WorldClock createDefaultWorldClock(@NonNull Device device, @NonNull User user) {
        final WorldClock worldClock = new WorldClock();
        final String timezone = TimeZone.getDefault().getID();
        worldClock.setEnabled(true);
        worldClock.setTimeZoneId(timezone);
        final String[] timezoneParts = timezone.split("/");
        worldClock.setLabel(timezoneParts[timezoneParts.length - 1]);
        worldClock.setCode(StringUtils.truncate(timezoneParts[timezoneParts.length - 1], 3).toUpperCase(Locale.getDefault()));

        worldClock.setDeviceId(device.getId());
        worldClock.setUserId(user.getId());
        worldClock.setWorldClockId(UUID.randomUUID().toString());

        return worldClock;
    }

    /**
     * Reads the available worldClocks from the database and updates the view afterwards.
     */
    private void updateWorldClocksFromDB() {
        final List<WorldClock> worldClocks = DBHelper.getWorldClocks(gbDevice);

        mGBWorldClockListAdapter.setWorldClockList(worldClocks);
        mGBWorldClockListAdapter.notifyDataSetChanged();
    }

    @Override
    public boolean onOptionsItemSelected(final MenuItem item) {
        final int itemId = item.getItemId();
        if (itemId == android.R.id.home) {
            // back button
            finish();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    public void configureWorldClock(final WorldClock worldClock, final boolean isNew) {
        final Intent startIntent = new Intent(getApplicationContext(), WorldClockDetails.class);
        startIntent.putExtra(GBDevice.EXTRA_DEVICE, gbDevice);
        startIntent.putExtra(WorldClock.EXTRA_WORLD_CLOCK, worldClock);
        startIntent.putExtra(WorldClockDetails.EXTRA_NEW, isNew);
        startActivityForResult(startIntent, REQ_CONFIGURE_WORLD_CLOCK);
    }

    public void deleteWorldClock(final WorldClock worldClock) {
        DBHelper.delete(worldClock);
        updateWorldClocksFromDB();
        sendWorldClocksToDevice();
    }

    public void sendWorldClocksToDevice() {
        lastSentToDeviceMs = System.currentTimeMillis();
        if (gbDevice.isInitialized()) {
            GBApplication.deviceService(gbDevice).onSetWorldClocks(mGBWorldClockListAdapter.getWorldClockList());
        }
    }
}
