package com.safety.platform.auth;

public record UserPrincipal(String id, String username, String role) {
    public boolean isAdmin() {
        return "ADMIN".equals(role);
    }
}
