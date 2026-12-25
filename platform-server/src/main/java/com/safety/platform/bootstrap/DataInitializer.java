package com.safety.platform.bootstrap;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.safety.platform.auth.UserEntity;
import com.safety.platform.auth.mapper.UserMapper;
import com.safety.platform.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
@Order(1)
public class DataInitializer implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(DataInitializer.class);
    private final UserMapper userMapper;
    private final PasswordEncoder passwordEncoder;
    private final AppProperties properties;

    public DataInitializer(UserMapper userMapper, PasswordEncoder passwordEncoder, AppProperties properties) {
        this.userMapper = userMapper;
        this.passwordEncoder = passwordEncoder;
        this.properties = properties;
    }

    @Override
    public void run(ApplicationArguments args) {
        AppProperties.Seed seed = properties.getSeed();
        ensureUser(seed.getAdminUsername(), seed.getAdminPassword(), "ADMIN");
        ensureUser(seed.getOperatorUsername(), seed.getOperatorPassword(), "SAFETY_OPERATOR");
    }

    private void ensureUser(String username, String password, String role) {
        if (username == null || username.isBlank() || password == null || password.isBlank()) {
            log.warn("Seed account for role {} skipped: username/password env not configured", role);
            return;
        }
        Long count = userMapper.selectCount(new QueryWrapper<UserEntity>().eq("username", username));
        if (count != null && count > 0) return;
        UserEntity user = new UserEntity();
        user.setId(UUID.randomUUID().toString());
        user.setUsername(username);
        user.setPasswordHash(passwordEncoder.encode(password));
        user.setRole(role);
        user.setCreatedAt(System.currentTimeMillis());
        userMapper.insert(user);
        log.info("Seeded {} account username={}", role, username);
    }
}
