package com.safety.platform.auth;

import com.safety.platform.common.ApiException;
import com.safety.platform.config.AppProperties;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JwtServiceTest {
    private AppProperties props(String secret, int ttl) {
        AppProperties p = new AppProperties();
        p.getJwt().setSecret(secret);
        p.getJwt().setTtlHours(ttl);
        return p;
    }

    @Test
    void issuesAndParsesToken() {
        JwtService service = new JwtService(props("0123456789abcdef0123456789abcdef", 8));
        UserEntity user = new UserEntity();
        user.setId("u1");
        user.setUsername("admin");
        user.setRole("ADMIN");
        JwtService.IssuedToken issued = service.issue(user);
        assertTrue(issued.expiresAt() > System.currentTimeMillis());
        UserPrincipal principal = service.parse(issued.token());
        assertEquals("u1", principal.id());
        assertEquals("admin", principal.username());
        assertEquals("ADMIN", principal.role());
        assertTrue(principal.isAdmin());
    }

    @Test
    void rejectsTamperedToken() {
        JwtService service = new JwtService(props("0123456789abcdef0123456789abcdef", 8));
        UserEntity user = new UserEntity();
        user.setId("u1");
        user.setUsername("admin");
        user.setRole("ADMIN");
        String token = service.issue(user).token();
        String tampered = token.substring(0, token.length() - 2) + "xx";
        assertThrows(ApiException.class, () -> service.parse(tampered));
    }

    @Test
    void rejectsExpiredToken() {
        JwtService service = new JwtService(props("0123456789abcdef0123456789abcdef", 0));
        UserEntity user = new UserEntity();
        user.setId("u1");
        user.setUsername("admin");
        user.setRole("SAFETY_OPERATOR");
        String token = service.issue(user).token();
        assertThrows(ApiException.class, () -> service.parse(token));
    }

    @Test
    void requiresLongSecret() {
        assertThrows(IllegalStateException.class, () -> new JwtService(props("short", 8)));
    }
}
