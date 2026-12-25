package com.safety.platform.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app")
public class AppProperties {
    private Jwt jwt = new Jwt();
    private Internal internal = new Internal();
    private Netty netty = new Netty();
    private Alarm alarm = new Alarm();
    private Command command = new Command();
    private Camera camera = new Camera();
    private Snapshot snapshot = new Snapshot();
    private Seed seed = new Seed();

    public Jwt getJwt() { return jwt; }
    public void setJwt(Jwt jwt) { this.jwt = jwt; }
    public Internal getInternal() { return internal; }
    public void setInternal(Internal internal) { this.internal = internal; }
    public Netty getNetty() { return netty; }
    public void setNetty(Netty netty) { this.netty = netty; }
    public Alarm getAlarm() { return alarm; }
    public void setAlarm(Alarm alarm) { this.alarm = alarm; }
    public Command getCommand() { return command; }
    public void setCommand(Command command) { this.command = command; }
    public Camera getCamera() { return camera; }
    public void setCamera(Camera camera) { this.camera = camera; }
    public Snapshot getSnapshot() { return snapshot; }
    public void setSnapshot(Snapshot snapshot) { this.snapshot = snapshot; }
    public Seed getSeed() { return seed; }
    public void setSeed(Seed seed) { this.seed = seed; }

    public static class Jwt {
        private String secret;
        private int ttlHours = 8;
        public String getSecret() { return secret; }
        public void setSecret(String secret) { this.secret = secret; }
        public int getTtlHours() { return ttlHours; }
        public void setTtlHours(int ttlHours) { this.ttlHours = ttlHours; }
    }

    public static class Internal {
        private String token;
        public String getToken() { return token; }
        public void setToken(String token) { this.token = token; }
    }

    public static class Netty {
        private boolean enabled = true;
        private int port = 9099;
        private int authTimeoutSeconds = 5;
        private int idleTimeoutSeconds = 45;
        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public int getPort() { return port; }
        public void setPort(int port) { this.port = port; }
        public int getAuthTimeoutSeconds() { return authTimeoutSeconds; }
        public void setAuthTimeoutSeconds(int authTimeoutSeconds) { this.authTimeoutSeconds = authTimeoutSeconds; }
        public int getIdleTimeoutSeconds() { return idleTimeoutSeconds; }
        public void setIdleTimeoutSeconds(int idleTimeoutSeconds) { this.idleTimeoutSeconds = idleTimeoutSeconds; }
    }

    public static class Alarm {
        private double pm10Threshold = 150.0;
        private int consecutiveCount = 2;
        private int cooldownSeconds = 120;
        private double aiMinConfidence = 0.60;
        private long tsSkewMs = 300000;
        private long aiTsSkewMs = 300000;
        public double getPm10Threshold() { return pm10Threshold; }
        public void setPm10Threshold(double pm10Threshold) { this.pm10Threshold = pm10Threshold; }
        public int getConsecutiveCount() { return consecutiveCount; }
        public void setConsecutiveCount(int consecutiveCount) { this.consecutiveCount = consecutiveCount; }
        public int getCooldownSeconds() { return cooldownSeconds; }
        public void setCooldownSeconds(int cooldownSeconds) { this.cooldownSeconds = cooldownSeconds; }
        public double getAiMinConfidence() { return aiMinConfidence; }
        public void setAiMinConfidence(double aiMinConfidence) { this.aiMinConfidence = aiMinConfidence; }
        public long getTsSkewMs() { return tsSkewMs; }
        public void setTsSkewMs(long tsSkewMs) { this.tsSkewMs = tsSkewMs; }
        public long getAiTsSkewMs() { return aiTsSkewMs; }
        public void setAiTsSkewMs(long aiTsSkewMs) { this.aiTsSkewMs = aiTsSkewMs; }
    }

    public static class Command {
        private long ackTimeoutMs = 5000;
        private int defaultSpraySeconds = 60;
        private int maxSpraySeconds = 300;
        public long getAckTimeoutMs() { return ackTimeoutMs; }
        public void setAckTimeoutMs(long ackTimeoutMs) { this.ackTimeoutMs = ackTimeoutMs; }
        public int getDefaultSpraySeconds() { return defaultSpraySeconds; }
        public void setDefaultSpraySeconds(int defaultSpraySeconds) { this.defaultSpraySeconds = defaultSpraySeconds; }
        public int getMaxSpraySeconds() { return maxSpraySeconds; }
        public void setMaxSpraySeconds(int maxSpraySeconds) { this.maxSpraySeconds = maxSpraySeconds; }
    }

    public static class Camera {
        private long reconcileIntervalMs = 5000;
        private String nginxStatUrl = "http://rtmp:8080/stat";
        private String nginxControlUrl = "http://rtmp:8080/control";
        private String internalRtmpBaseUrl = "rtmp://rtmp:1935/live";
        public long getReconcileIntervalMs() { return reconcileIntervalMs; }
        public void setReconcileIntervalMs(long reconcileIntervalMs) { this.reconcileIntervalMs = reconcileIntervalMs; }
        public String getNginxStatUrl() { return nginxStatUrl; }
        public void setNginxStatUrl(String nginxStatUrl) { this.nginxStatUrl = nginxStatUrl; }
        public String getNginxControlUrl() { return nginxControlUrl; }
        public void setNginxControlUrl(String nginxControlUrl) { this.nginxControlUrl = nginxControlUrl; }
        public String getInternalRtmpBaseUrl() { return internalRtmpBaseUrl; }
        public void setInternalRtmpBaseUrl(String internalRtmpBaseUrl) { this.internalRtmpBaseUrl = internalRtmpBaseUrl; }
    }

    public static class Snapshot {
        private String dir = "/snapshots";
        private String publicPrefix = "/snapshots/";
        public String getDir() { return dir; }
        public void setDir(String dir) { this.dir = dir; }
        public String getPublicPrefix() { return publicPrefix; }
        public void setPublicPrefix(String publicPrefix) { this.publicPrefix = publicPrefix; }
    }

    public static class Seed {
        private String adminUsername = "admin";
        private String adminPassword = "";
        private String operatorUsername = "safety";
        private String operatorPassword = "";
        public String getAdminUsername() { return adminUsername; }
        public void setAdminUsername(String adminUsername) { this.adminUsername = adminUsername; }
        public String getAdminPassword() { return adminPassword; }
        public void setAdminPassword(String adminPassword) { this.adminPassword = adminPassword; }
        public String getOperatorUsername() { return operatorUsername; }
        public void setOperatorUsername(String operatorUsername) { this.operatorUsername = operatorUsername; }
        public String getOperatorPassword() { return operatorPassword; }
        public void setOperatorPassword(String operatorPassword) { this.operatorPassword = operatorPassword; }
    }
}
