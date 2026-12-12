/*
 * Port of qBittorrent's src/base/bittorrent/bandwidthscheduler.cpp.
 * Copyright (C) 2017 Vladimir Golovnev
 * Copyright (C) 2010 Christophe Dumez
 * SPDX-License-Identifier: GPL-2.0-or-later
 */
package com.ghostchu.biglybtplug.qbtwebui;

import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/** Follow local wall time, including clock corrections and timezone changes. */
final class Schedule implements AutoCloseable {
    private final Context c;
    private final ScheduledFuture<?> task;
    private volatile boolean closed;
    private Boolean lastAlternative;

    Schedule(Context c) {
        this.c = c;
        task = c.executor.scheduleWithFixedDelay(this::refresh, 30, 30, TimeUnit.SECONDS);
        refresh();
    }

    static boolean alternative(LocalDateTime now, LocalTime from, LocalTime to, int days) {
        int weekday = now.getDayOfWeek().getValue();
        boolean matches = switch (days) {
            case 0 -> true;
            case 1 -> weekday <= 5;
            case 2 -> weekday >= 6;
            case 3, 4, 5, 6, 7, 8, 9 -> weekday == days - 2;
            default -> throw new IllegalArgumentException("Invalid scheduler day");
        };
        // qBittorrent inverts the day-filtered interval for overnight schedules.
        boolean inverted = from.isAfter(to);
        LocalTime start = inverted ? to : from;
        LocalTime end = inverted ? from : to;
        LocalTime time = now.toLocalTime().truncatedTo(ChronoUnit.MILLIS);
        return inverted != (matches && !time.isBefore(start) && !time.isAfter(end));
    }

    void refresh() {
        // Read one coherent set of preferences, including during a GUI/API update.
        synchronized (c.settings) {
            if (closed) return;
            try {
                if (!c.settings.flag("scheduler_enabled")) {
                    lastAlternative = null;
                    return;
                }
                LocalTime from = LocalTime.of(c.settings.integer("schedule_from_hour"), c.settings.integer("schedule_from_min"));
                LocalTime to = LocalTime.of(c.settings.integer("schedule_to_hour"), c.settings.integer("schedule_to_min"));
                boolean next = alternative(LocalDateTime.now(), from, to, c.settings.integer("scheduler_days"));
                // A manual override remains in effect until the next schedule transition.
                if (lastAlternative != null && lastAlternative == next) return;
                c.views.handle("transfer/setSpeedLimitsMode",
                    new Request("scheduler", Map.of("mode", next ? "1" : "0"), Map.of()));
                lastAlternative = next;
            } catch (Exception e) {
                c.log("Bandwidth scheduler: " + e.getMessage());
            }
        }
    }

    @Override public void close() {
        closed = true;
        task.cancel(false);
    }
}
