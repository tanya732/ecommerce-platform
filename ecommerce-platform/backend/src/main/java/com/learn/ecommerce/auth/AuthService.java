package com.learn.ecommerce.auth;

import com.learn.ecommerce.auth.dto.AuthDtos.*;
import com.learn.ecommerce.common.exception.ApiExceptions;
import com.learn.ecommerce.security.JwtService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class AuthService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final AuthenticationManager authenticationManager;
    private final JwtService jwtService;

    /** Self-service signup. New users always get the USER role. */
    @Transactional
    public TokenResponse register(RegisterRequest req) {
        if (userRepository.existsByUsername(req.username())) {
            throw new ApiExceptions.ConflictException("Username already taken: " + req.username());
        }
        User user = User.builder()
                .username(req.username())
                // Hash at the boundary; the plaintext never persists.
                .passwordHash(passwordEncoder.encode(req.password()))
                .role(Role.USER)
                .build();
        userRepository.save(user);
        return issueFor(user);
    }

    /**
     * Verify credentials via the AuthenticationManager (which uses BCrypt to
     * compare), then mint a JWT. We deliberately return the SAME error for
     * unknown-user and wrong-password to avoid leaking which usernames exist.
     */
    @Transactional(readOnly = true)
    public TokenResponse login(LoginRequest req) {
        try {
            authenticationManager.authenticate(
                    new UsernamePasswordAuthenticationToken(req.username(), req.password()));
        } catch (BadCredentialsException | org.springframework.security.core.userdetails.UsernameNotFoundException ex) {
            throw new ApiExceptions.UnauthorizedException("Invalid username or password");
        }
        User user = userRepository.findByUsername(req.username())
                .orElseThrow(() -> new ApiExceptions.UnauthorizedException("Invalid username or password"));
        return issueFor(user);
    }

    private TokenResponse issueFor(User user) {
        String token = jwtService.issueToken(user.getUsername(), user.getRole());
        return new TokenResponse(token, "Bearer", jwtService.getTtlMinutes() * 60,
                user.getUsername(), user.getRole().name());
    }
}
