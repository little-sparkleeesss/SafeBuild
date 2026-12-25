CREATE TABLE users (
    id VARCHAR(36) NOT NULL PRIMARY KEY,
    username VARCHAR(64) NOT NULL,
    password_hash VARCHAR(100) NOT NULL,
    role VARCHAR(32) NOT NULL,
    created_at BIGINT NOT NULL,
    CONSTRAINT uk_users_username UNIQUE (username)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE monitoring_points (
    id VARCHAR(36) NOT NULL PRIMARY KEY,
    name VARCHAR(100) NOT NULL,
    description VARCHAR(255) NULL,
    x DOUBLE NOT NULL,
    y DOUBLE NOT NULL,
    z DOUBLE NOT NULL,
    deleted TINYINT NOT NULL DEFAULT 0,
    created_at BIGINT NOT NULL,
    updated_at BIGINT NOT NULL,
    CONSTRAINT uk_points_name UNIQUE (name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE devices (
    id VARCHAR(36) NOT NULL PRIMARY KEY,
    name VARCHAR(100) NOT NULL,
    type VARCHAR(32) NOT NULL,
    point_id VARCHAR(36) NOT NULL,
    enabled TINYINT NOT NULL DEFAULT 1,
    runtime_status VARCHAR(16) NOT NULL DEFAULT 'OFFLINE',
    secret_hash VARCHAR(100) NULL,
    last_active_at BIGINT NULL,
    actuator_state VARCHAR(16) NULL,
    actuator_state_at BIGINT NULL,
    deleted TINYINT NOT NULL DEFAULT 0,
    created_at BIGINT NOT NULL,
    updated_at BIGINT NOT NULL,
    INDEX idx_devices_point (point_id),
    INDEX idx_devices_type (type)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE telemetry (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    device_id VARCHAR(36) NOT NULL,
    point_id VARCHAR(36) NOT NULL,
    request_id VARCHAR(64) NOT NULL,
    seq_no BIGINT NOT NULL,
    ts BIGINT NOT NULL,
    received_at BIGINT NOT NULL,
    pm10 DOUBLE NOT NULL,
    noise DOUBLE NOT NULL,
    temperature DOUBLE NOT NULL,
    humidity DOUBLE NOT NULL,
    wind_speed DOUBLE NOT NULL,
    CONSTRAINT uk_telemetry_device_request UNIQUE (device_id, request_id),
    INDEX idx_telemetry_device_ts (device_id, ts),
    INDEX idx_telemetry_device_received (device_id, received_at),
    INDEX idx_telemetry_point_received (point_id, received_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE dust_states (
    point_id VARCHAR(36) NOT NULL PRIMARY KEY,
    streak INT NOT NULL DEFAULT 0,
    last_alarm_created_at BIGINT NULL,
    updated_at BIGINT NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE alarms (
    id VARCHAR(36) NOT NULL PRIMARY KEY,
    type VARCHAR(32) NOT NULL,
    source VARCHAR(32) NOT NULL,
    level VARCHAR(16) NOT NULL,
    status VARCHAR(16) NOT NULL,
    point_id VARCHAR(36) NOT NULL,
    device_id VARCHAR(36) NOT NULL,
    triggered_at BIGINT NOT NULL,
    created_at BIGINT NOT NULL,
    acknowledged_at BIGINT NULL,
    acknowledged_by VARCHAR(64) NULL,
    resolved_at BIGINT NULL,
    resolved_by VARCHAR(64) NULL,
    resolve_note VARCHAR(500) NULL,
    evidence LONGTEXT NOT NULL,
    updated_at BIGINT NOT NULL,
    INDEX idx_alarms_status_type_point (status, type, point_id),
    INDEX idx_alarms_status_type_device (status, type, device_id),
    INDEX idx_alarms_triggered (triggered_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE spray_commands (
    id VARCHAR(36) NOT NULL PRIMARY KEY,
    device_id VARCHAR(36) NOT NULL,
    action VARCHAR(16) NOT NULL,
    duration_sec INT NULL,
    source VARCHAR(16) NOT NULL,
    alarm_id VARCHAR(36) NULL,
    status VARCHAR(16) NOT NULL,
    failure_reason VARCHAR(128) NULL,
    created_at BIGINT NOT NULL,
    sent_at BIGINT NULL,
    acked_at BIGINT NULL,
    finished_at BIGINT NULL,
    updated_at BIGINT NOT NULL,
    INDEX idx_commands_device_created (device_id, created_at),
    INDEX idx_commands_status (status),
    INDEX idx_commands_alarm (alarm_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE vision_events (
    event_id VARCHAR(64) NOT NULL PRIMARY KEY,
    camera_id VARCHAR(36) NOT NULL,
    type VARCHAR(32) NOT NULL,
    confidence DOUBLE NOT NULL,
    bbox LONGTEXT NOT NULL,
    snapshot_url VARCHAR(255) NOT NULL,
    event_ts BIGINT NOT NULL,
    received_at BIGINT NOT NULL,
    result VARCHAR(32) NOT NULL,
    alarm_id VARCHAR(36) NULL,
    INDEX idx_vision_camera (camera_id, received_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
