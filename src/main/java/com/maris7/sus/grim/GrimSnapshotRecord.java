package com.maris7.sus.grim;

import java.util.Set;
import java.util.UUID;

public record GrimSnapshotRecord(
        UUID uniqueId,
        String lastCheck,
        Set<String> checks,
        int totalFlags,
        long lastFlagAt
) {
}
