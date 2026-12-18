package com.stride.anticheat.core.storage;

import com.stride.anticheat.core.settings.SettingsAuditEntry;
import com.stride.anticheat.core.settings.StrideSettingsSnapshot;
import com.stride.anticheat.core.violations.BanWaveEntry;
import com.stride.anticheat.core.violations.ViolationRecord;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Asynchronous SQL storage (SQLite for standalone/local, MySQL/MariaDB for Velocity networks).
 */
public final class SqlStorageService implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(SqlStorageService.class);

    private final HikariDataSource dataSource;
    private final StrideSettingsSnapshot.StorageBackend backend;
    private final ExecutorService ioExecutor;

    public SqlStorageService(Path dataFolder, StrideSettingsSnapshot.DatabaseConfig config) {
        this.backend = config.backend();
        this.ioExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "Stride-SQL-IO");
            t.setDaemon(true);
            return t;
        });

        HikariConfig hc = new HikariConfig();
        hc.setPoolName("Stride-Hikari");
        hc.setMaximumPoolSize(Math.max(2, config.maxPoolSize()));
        hc.setConnectionTimeout(5000L);

        switch (config.backend()) {
            case SQLITE -> {
                try {
                    Files.createDirectories(dataFolder);
                } catch (Exception e) {
                    throw new IllegalStateException("Cannot create Stride data directory", e);
                }
                Path dbPath = dataFolder.resolve(config.sqliteFile());
                hc.setDriverClassName("org.sqlite.JDBC");
                hc.setJdbcUrl("jdbc:sqlite:" + dbPath.toAbsolutePath());
                hc.setMaximumPoolSize(1);
                hc.addDataSourceProperty("journal_mode", "WAL");
                hc.addDataSourceProperty("synchronous", "NORMAL");
            }
            case MYSQL, MARIADB -> {
                hc.setDriverClassName("org.mariadb.jdbc.Driver");
                hc.setJdbcUrl("jdbc:mariadb://" + config.host() + ":" + config.port() + "/" + config.database()
                        + "?useUnicode=true&characterEncoding=utf8");
                hc.setUsername(config.username());
                hc.setPassword(config.password());
            }
        }

        this.dataSource = new HikariDataSource(hc);
        migrateSchema();
    }

    private void migrateSchema() {
        String autoIncrement = backend == StrideSettingsSnapshot.StorageBackend.SQLITE
                ? "INTEGER PRIMARY KEY AUTOINCREMENT"
                : "BIGINT PRIMARY KEY AUTO_INCREMENT";

        String createViolations = """
                CREATE TABLE IF NOT EXISTS stride_violations (
                    id %s,
                    timestamp_ms BIGINT NOT NULL,
                    server_id VARCHAR(64) NOT NULL,
                    player_uuid VARCHAR(36) NOT NULL,
                    player_name VARCHAR(32) NOT NULL,
                    world_name VARCHAR(64) NOT NULL,
                    module_key VARCHAR(32) NOT NULL,
                    check_id VARCHAR(64) NOT NULL,
                    vl DOUBLE NOT NULL,
                    ping_ms BIGINT NOT NULL,
                    details VARCHAR(512) NOT NULL
                )
                """.formatted(autoIncrement);

        String createViolationsIdx = "CREATE INDEX IF NOT EXISTS idx_stride_viol_uuid_ts ON stride_violations (player_uuid, timestamp_ms)";

        String createAudit = """
                CREATE TABLE IF NOT EXISTS stride_settings_audit (
                    id %s,
                    revision BIGINT NOT NULL,
                    timestamp_ms BIGINT NOT NULL,
                    server_id VARCHAR(64) NOT NULL,
                    actor_name VARCHAR(64) NOT NULL,
                    actor_source VARCHAR(32) NOT NULL,
                    target_key VARCHAR(128) NOT NULL,
                    world_name VARCHAR(64),
                    old_value VARCHAR(255) NOT NULL,
                    new_value VARCHAR(255) NOT NULL
                )
                """.formatted(autoIncrement);

        String createBanWaves = """
                CREATE TABLE IF NOT EXISTS stride_ban_waves (
                    id %s,
                    created_ms BIGINT NOT NULL,
                    server_id VARCHAR(64) NOT NULL,
                    player_uuid VARCHAR(36) NOT NULL,
                    player_name VARCHAR(32) NOT NULL,
                    reason VARCHAR(255) NOT NULL,
                    command VARCHAR(255) NOT NULL,
                    status VARCHAR(24) NOT NULL
                )
                """.formatted(autoIncrement);

        try (Connection conn = dataSource.getConnection(); Statement st = conn.createStatement()) {
            st.execute(createViolations);
            if (backend == StrideSettingsSnapshot.StorageBackend.SQLITE) {
                st.execute(createViolationsIdx);
            } else {
                try {
                    st.execute("CREATE INDEX idx_stride_viol_uuid_ts ON stride_violations (player_uuid, timestamp_ms)");
                } catch (SQLException ignored) {
                    // Index already exists on MySQL/MariaDB
                }
            }
            st.execute(createAudit);
            st.execute(createBanWaves);
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to migrate Stride database schema", e);
        }
    }

    public CompletableFuture<Void> saveViolationAsync(ViolationRecord record) {
        return CompletableFuture.runAsync(() -> saveViolationSync(record), ioExecutor);
    }

    public void saveViolationSync(ViolationRecord r) {
        String sql = """
                INSERT INTO stride_violations
                (timestamp_ms, server_id, player_uuid, player_name, world_name, module_key, check_id, vl, ping_ms, details)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        try (Connection conn = dataSource.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, r.timestampMillis());
            ps.setString(2, r.serverId());
            ps.setString(3, r.playerUuid().toString());
            ps.setString(4, r.playerName());
            ps.setString(5, r.worldName());
            ps.setString(6, r.moduleKey());
            ps.setString(7, r.checkId());
            ps.setDouble(8, r.vl());
            ps.setLong(9, r.pingMs());
            ps.setString(10, truncate(r.details(), 510));
            ps.executeUpdate();
        } catch (SQLException e) {
            log.warn("Failed to persist violation for {}: {}", r.playerName(), e.getMessage());
        }
    }

    public CompletableFuture<List<ViolationRecord>> queryViolationsAsync(UUID playerUuid, int limit, int offset) {
        return CompletableFuture.supplyAsync(() -> queryViolationsSync(playerUuid, limit, offset), ioExecutor);
    }

    public List<ViolationRecord> queryViolationsSync(UUID playerUuid, int limit, int offset) {
        String sql = """
                SELECT id, timestamp_ms, server_id, player_uuid, player_name, world_name, module_key, check_id, vl, ping_ms, details
                FROM stride_violations
                WHERE player_uuid = ?
                ORDER BY timestamp_ms DESC
                LIMIT ? OFFSET ?
                """;
        List<ViolationRecord> list = new ArrayList<>();
        try (Connection conn = dataSource.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, playerUuid.toString());
            ps.setInt(2, Math.max(1, limit));
            ps.setInt(3, Math.max(0, offset));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(new ViolationRecord(
                            rs.getLong("id"),
                            rs.getLong("timestamp_ms"),
                            rs.getString("server_id"),
                            UUID.fromString(rs.getString("player_uuid")),
                            rs.getString("player_name"),
                            rs.getString("world_name"),
                            rs.getString("module_key"),
                            rs.getString("check_id"),
                            rs.getDouble("vl"),
                            rs.getLong("ping_ms"),
                            rs.getString("details")
                    ));
                }
            }
        } catch (SQLException e) {
            log.warn("Failed to query violations for {}: {}", playerUuid, e.getMessage());
        }
        return list;
    }

    public CompletableFuture<Void> saveAuditEntryAsync(String serverId, SettingsAuditEntry entry) {
        return CompletableFuture.runAsync(() -> saveAuditEntrySync(serverId, entry), ioExecutor);
    }

    public void saveAuditEntrySync(String serverId, SettingsAuditEntry entry) {
        String sql = """
                INSERT INTO stride_settings_audit
                (revision, timestamp_ms, server_id, actor_name, actor_source, target_key, world_name, old_value, new_value)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        try (Connection conn = dataSource.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, entry.revision());
            ps.setLong(2, entry.timestampMillis());
            ps.setString(3, serverId);
            ps.setString(4, entry.actorName());
            ps.setString(5, entry.actorSource());
            ps.setString(6, entry.targetKey());
            ps.setString(7, entry.worldName());
            ps.setString(8, truncate(entry.oldValue(), 254));
            ps.setString(9, truncate(entry.newValue(), 254));
            ps.executeUpdate();
        } catch (SQLException e) {
            log.warn("Failed to persist settings audit entry: {}", e.getMessage());
        }
    }

    public long insertBanWaveSync(BanWaveEntry entry) {
        String sql = """
                INSERT INTO stride_ban_waves
                (created_ms, server_id, player_uuid, player_name, reason, command, status)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """;
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setLong(1, entry.createdMillis());
            ps.setString(2, entry.serverId());
            ps.setString(3, entry.playerUuid().toString());
            ps.setString(4, truncate(entry.playerName(), 32));
            ps.setString(5, truncate(entry.reason(), 254));
            ps.setString(6, truncate(entry.command(), 254));
            ps.setString(7, truncate(entry.status(), 24));
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                if (keys.next()) {
                    return keys.getLong(1);
                }
            }
        } catch (SQLException e) {
            log.warn("Failed to insert ban wave entry for {}: {}", entry.playerName(), e.getMessage());
        }
        return -1L;
    }

    public List<BanWaveEntry> listPendingBanWavesSync() {
        String sql = """
                SELECT id, created_ms, server_id, player_uuid, player_name, reason, command, status
                FROM stride_ban_waves
                WHERE status = 'PENDING'
                ORDER BY created_ms ASC
                """;
        List<BanWaveEntry> list = new ArrayList<>();
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                list.add(new BanWaveEntry(
                        rs.getLong("id"),
                        rs.getLong("created_ms"),
                        rs.getString("server_id"),
                        UUID.fromString(rs.getString("player_uuid")),
                        rs.getString("player_name"),
                        "banwave",
                        rs.getString("reason"),
                        rs.getString("command"),
                        rs.getString("status")
                ));
            }
        } catch (SQLException e) {
            log.warn("Failed to list pending ban waves: {}", e.getMessage());
        }
        return list;
    }

    public void updateBanWaveStatusSync(long id, String status) {
        String sql = "UPDATE stride_ban_waves SET status = ? WHERE id = ?";
        try (Connection conn = dataSource.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, truncate(status, 24));
            ps.setLong(2, id);
            ps.executeUpdate();
        } catch (SQLException e) {
            log.warn("Failed to update ban wave {} to {}: {}", id, status, e.getMessage());
        }
    }

    private static String truncate(String s, int maxLen) {
        if (s == null) {
            return "";
        }
        return s.length() <= maxLen ? s : s.substring(0, maxLen);
    }

    @Override
    public void close() {
        ioExecutor.shutdown();
        dataSource.close();
    }
}
