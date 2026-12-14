package com.example.reservation.security;

import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.userdetails.User;

import java.io.Serial;

public final class UserPrincipal extends User {
    @Serial
    private static final long serialVersionUID = 1L;

    private final long userId;

    public UserPrincipal(long userId, String username, String passwordHash, boolean enabled, boolean administrator) {
        super(username, passwordHash, enabled, true, true, true,
                administrator ? AuthorityUtils.createAuthorityList("ROLE_ADMIN") : AuthorityUtils.NO_AUTHORITIES);
        this.userId = userId;
    }

    public long userId() {
        return userId;
    }
}
