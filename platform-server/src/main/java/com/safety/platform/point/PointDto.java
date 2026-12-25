package com.safety.platform.point;

public record PointDto(String id, String name, String description, double x, double y, double z,
                       long deviceCount, long createdAt, long updatedAt) {
}
