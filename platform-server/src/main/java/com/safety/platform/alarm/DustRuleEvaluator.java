package com.safety.platform.alarm;

public final class DustRuleEvaluator {
    private DustRuleEvaluator() {}

    public record Decision(int streak, boolean createAlarm) {}

    public static Decision evaluate(int currentStreak, Long lastAlarmCreatedAt, boolean activeAlarm,
                                    double pm10, double threshold, int consecutiveCount,
                                    long now, long cooldownMs) {
        if (pm10 < threshold) {
            return new Decision(0, false);
        }
        if (activeAlarm) {
            return new Decision(0, false);
        }
        if (lastAlarmCreatedAt != null && now - lastAlarmCreatedAt < cooldownMs) {
            return new Decision(0, false);
        }
        int streak = Math.max(currentStreak, 0) + 1;
        if (streak >= consecutiveCount) {
            return new Decision(0, true);
        }
        return new Decision(streak, false);
    }
}
