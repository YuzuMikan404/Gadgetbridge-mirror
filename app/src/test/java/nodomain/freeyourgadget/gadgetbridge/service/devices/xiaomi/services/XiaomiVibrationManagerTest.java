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
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import org.junit.Test;

import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiSystem;

/**
 * A patterns response without a type mapping (the echo after
 * add/remove, or a model whose GET returns patterns only) must not
 * erase the cached mapping, and an empty response must not erase
 * the cache at all.
 */
public class XiaomiVibrationManagerTest {

    private static XiaomiSystem.VibrationPatterns patterns(
            final int typeMappings, final int customPatterns) {
        final XiaomiSystem.VibrationPatterns.Builder builder =
                XiaomiSystem.VibrationPatterns.newBuilder();
        for (int i = 0; i < typeMappings; i++) {
            builder.addNotificationType(XiaomiSystem.VibrationNotificationType
                    .newBuilder().setNotificationType(i + 1).setPreset(0));
        }
        for (int i = 0; i < customPatterns; i++) {
            builder.addCustomVibrationPattern(XiaomiSystem.CustomVibrationPattern
                    .newBuilder().setId(i + 1));
        }
        return builder.build();
    }

    @Test
    public void fullResponseReplacesCache() {
        final XiaomiSystem.VibrationPatterns incoming = patterns(2, 1);
        assertSame(incoming, XiaomiVibrationManager.mergePatterns(
                patterns(1, 3), incoming));
    }

    @Test
    public void patternsOnlyResponseKeepsCachedMapping() {
        final XiaomiSystem.VibrationPatterns merged =
                XiaomiVibrationManager.mergePatterns(patterns(2, 3), patterns(0, 1));
        assertEquals(2, merged.getNotificationTypeCount());
        assertEquals(1, merged.getCustomVibrationPatternCount());
        assertEquals(1, merged.getCustomVibrationPattern(0).getId());
    }

    @Test
    public void patternsOnlyResponseWithEmptyCacheIsKept() {
        final XiaomiSystem.VibrationPatterns merged = XiaomiVibrationManager
                .mergePatterns(XiaomiSystem.VibrationPatterns.getDefaultInstance(),
                        patterns(0, 2));
        assertEquals(0, merged.getNotificationTypeCount());
        assertEquals(2, merged.getCustomVibrationPatternCount());
    }

    @Test
    public void emptyResponseChangesNothing() {
        assertNull(XiaomiVibrationManager.mergePatterns(patterns(2, 1), patterns(0, 0)));
    }
}
