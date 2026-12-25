package com.safety.platform.telemetry;

public record TelemetryMetrics(double pm10, double noise, double temperature, double humidity, double windSpeed) {
    public static TelemetryMetrics from(TelemetryEntity e) {
        return new TelemetryMetrics(e.getPm10(), e.getNoise(), e.getTemperature(), e.getHumidity(), e.getWindSpeed());
    }
}
