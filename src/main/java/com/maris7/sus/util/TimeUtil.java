package com.maris7.sus.util;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

public final class TimeUtil {
    private static final ZoneId VIETNAM_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final DateTimeFormatter FORMATTER = DateTimeFormatter.ofPattern("dd/MM/yyyy - HH:mm");

    private TimeUtil() {
    }

    public static String formatVietnamTime(long millis) {
        return Instant.ofEpochMilli(millis)
                .atZone(VIETNAM_ZONE)
                .format(FORMATTER);
    }
}
