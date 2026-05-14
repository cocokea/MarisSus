package com.maris7.sus.grim;

import com.maris7.sus.MarisSusPlugin;

import java.io.File;
import java.nio.ByteBuffer;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;

final class GrimSqliteSyncService {
    private static final String SQLITE_URL_PREFIX = "jdbc:sqlite:";

    private final MarisSusPlugin plugin;
    private final File sqliteFile;

    private volatile long lastKnownMaxId = -1L;
    private volatile long lastKnownCount = -1L;
    private volatile long lastModified = -1L;

    GrimSqliteSyncService(MarisSusPlugin plugin, File sqliteFile) {
        this.plugin = plugin;
        this.sqliteFile = sqliteFile;
    }

    boolean exists() {
        return sqliteFile.isFile();
    }

    boolean hasDatabaseChanged() {
        if (!exists()) {
            return false;
        }

        long modified = sqliteFile.lastModified();
        if (modified != lastModified) {
            return true;
        }

        try (Connection connection = openConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT COALESCE(MAX(id), 0) AS max_id, COUNT(*) AS total FROM grim_history_violations");
             ResultSet resultSet = statement.executeQuery()) {
            if (!resultSet.next()) {
                return false;
            }

            long maxId = resultSet.getLong("max_id");
            long total = resultSet.getLong("total");
            return maxId != lastKnownMaxId || total != lastKnownCount;
        } catch (SQLException exception) {
            plugin.getLogger().log(Level.WARNING, "Không đọc được checkpoint từ SQLite của Grim.", exception);
            return true;
        }
    }

    List<GrimSnapshotRecord> loadSuspects() throws SQLException {
        List<GrimSnapshotRecord> records = new ArrayList<>();
        if (!exists()) {
            return records;
        }

        String sql = """
                WITH latest AS (
                    SELECT uuid,
                           COUNT(*) AS total_flags,
                           MAX(id) AS last_id,
                           MAX(created_at) AS last_flag_at
                    FROM grim_history_violations
                    GROUP BY uuid
                ), checks AS (
                    SELECT v.uuid,
                           GROUP_CONCAT(DISTINCT cn.check_name_string) AS checks_csv
                    FROM grim_history_violations v
                    JOIN grim_history_check_names cn ON cn.id = v.check_name_id
                    GROUP BY v.uuid
                )
                SELECT v.uuid,
                       cn.check_name_string AS last_check,
                       latest.total_flags,
                       latest.last_flag_at,
                       checks.checks_csv
                FROM latest
                JOIN grim_history_violations v ON v.id = latest.last_id
                JOIN grim_history_check_names cn ON cn.id = v.check_name_id
                LEFT JOIN checks ON checks.uuid = latest.uuid
                ORDER BY latest.last_flag_at DESC
                """;

        try (Connection connection = openConnection();
             PreparedStatement statement = connection.prepareStatement(sql);
             ResultSet resultSet = statement.executeQuery()) {
            while (resultSet.next()) {
                UUID uniqueId = readUuid(resultSet);
                if (uniqueId == null) {
                    continue;
                }
                String lastCheck = resultSet.getString("last_check");
                Set<String> checks = parseChecks(resultSet.getString("checks_csv"), lastCheck);
                records.add(new GrimSnapshotRecord(
                        uniqueId,
                        lastCheck,
                        checks,
                        Math.max(1, resultSet.getInt("total_flags")),
                        resultSet.getLong("last_flag_at")
                ));
            }
        }

        refreshCheckpoint();
        return records;
    }

    int deleteViolations(UUID uniqueId, String checkName) throws SQLException {
        if (uniqueId == null || !exists()) {
            return 0;
        }

        String uuidNoDash = uniqueId.toString().replace("-", "").toLowerCase();
        byte[] uuidBytes = uuidToBytes(uniqueId);

        String baseCondition = "(lower(hex(uuid)) = ? OR lower(replace(CAST(uuid AS TEXT), '-', '')) = ? OR uuid = ?)";
        String sql;
        if (checkName == null || checkName.isBlank()) {
            sql = "DELETE FROM grim_history_violations WHERE " + baseCondition;
        } else {
            sql = "DELETE FROM grim_history_violations WHERE " + baseCondition
                    + " AND check_name_id IN (SELECT id FROM grim_history_check_names WHERE lower(check_name_string) = lower(?))";
        }

        try (Connection connection = openConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, uuidNoDash);
            statement.setString(2, uuidNoDash);
            statement.setBytes(3, uuidBytes);
            if (checkName != null && !checkName.isBlank()) {
                statement.setString(4, checkName);
            }
            int removed = statement.executeUpdate();
            refreshCheckpoint();
            return removed;
        }
    }

    private Set<String> parseChecks(String checksCsv, String fallbackCheck) {
        Set<String> checks = new LinkedHashSet<>();
        if (checksCsv != null && !checksCsv.isBlank()) {
            for (String check : checksCsv.split(",")) {
                String trimmed = check.trim();
                if (!trimmed.isEmpty()) {
                    checks.add(trimmed);
                }
            }
        }
        if ((checks.isEmpty()) && fallbackCheck != null && !fallbackCheck.isBlank()) {
            checks.add(fallbackCheck);
        }
        return Set.copyOf(checks);
    }

    private void refreshCheckpoint() {
        this.lastModified = sqliteFile.lastModified();
        try (Connection connection = openConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT COALESCE(MAX(id), 0) AS max_id, COUNT(*) AS total FROM grim_history_violations");
             ResultSet resultSet = statement.executeQuery()) {
            if (resultSet.next()) {
                this.lastKnownMaxId = resultSet.getLong("max_id");
                this.lastKnownCount = resultSet.getLong("total");
            }
        } catch (SQLException exception) {
            plugin.getLogger().log(Level.WARNING, "Không cập nhật được checkpoint SQLite của Grim.", exception);
        }
    }

    private Connection openConnection() throws SQLException {
        return DriverManager.getConnection(SQLITE_URL_PREFIX + sqliteFile.getAbsolutePath());
    }

    private UUID readUuid(ResultSet resultSet) throws SQLException {
        UUID fromObject = readUuid(resultSet.getObject("uuid"));
        if (fromObject != null) {
            return fromObject;
        }
        return readUuid(resultSet.getString("uuid"));
    }

    private UUID readUuid(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof byte[] bytes) {
            if (bytes.length != 16) {
                return null;
            }
            ByteBuffer buffer = ByteBuffer.wrap(bytes);
            return new UUID(buffer.getLong(), buffer.getLong());
        }
        if (value instanceof String text) {
            String normalized = text.trim();
            try {
                return UUID.fromString(normalized);
            } catch (IllegalArgumentException ignored) {
                if (normalized.length() == 32) {
                    normalized = normalized.replaceFirst(
                            "([0-9a-fA-F]{8})([0-9a-fA-F]{4})([0-9a-fA-F]{4})([0-9a-fA-F]{4})([0-9a-fA-F]{12})",
                            "$1-$2-$3-$4-$5"
                    );
                    try {
                        return UUID.fromString(normalized);
                    } catch (IllegalArgumentException ignoredAgain) {
                        return null;
                    }
                }
                return null;
            }
        }
        return null;
    }

    private byte[] uuidToBytes(UUID uniqueId) {
        ByteBuffer buffer = ByteBuffer.allocate(16);
        buffer.putLong(uniqueId.getMostSignificantBits());
        buffer.putLong(uniqueId.getLeastSignificantBits());
        return buffer.array();
    }
}
