package com.safety.platform.auth;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.safety.platform.auth.mapper.UserMapper;
import com.safety.platform.common.ApiException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

@Service
public class AuthService {
    private final UserMapper userMapper;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;

    public AuthService(UserMapper userMapper, PasswordEncoder passwordEncoder, JwtService jwtService) {
        this.userMapper = userMapper;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
    }

    public LoginResponse login(String username, String password) {
        UserEntity user = userMapper.selectOne(new QueryWrapper<UserEntity>().eq("username", username));
        if (user == null || !passwordEncoder.matches(password, user.getPasswordHash())) {
            throw ApiException.unauthorized("用户名或密码错误");
        }
        JwtService.IssuedToken issued = jwtService.issue(user);
        return new LoginResponse(issued.token(), issued.expiresAt(),
                new UserView(user.getId(), user.getUsername(), user.getRole()));
    }

    public record LoginRequest(String username, String password) {}
    public record LoginResponse(String token, long expiresAt, UserView user) {}
    public record UserView(String id, String username, String role) {}
}
