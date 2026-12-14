package com.example.reservation.service;

import com.example.reservation.entity.User;
import com.example.reservation.mapper.UserMapper;
import com.example.reservation.dto.CreateUserRequest;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;

@Service
public class UserService {

    private final UserMapper userMapper;
    private final PasswordEncoder passwords;
    private final ReservationGuards guards;

    UserService(UserMapper userMapper, PasswordEncoder passwords, ReservationGuards guards) {
        this.userMapper = userMapper;
        this.passwords = passwords;
        this.guards = guards;
    }

    @Transactional
    public User findById(long id, long requester) {
        if (id != requester) {
            guards.administrator(requester);
        }
        return userMapper.findById(id);
    }


    @Transactional
    public User createUser(CreateUserRequest request) {
        if (request.getPassword().getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Password exceeds BCrypt's 72-byte limit");
        }
        String hash = passwords.encode(request.getPassword());

        User user = new User();
        user.setUsername(request.getUsername());
        user.setEmail(request.getEmail());

        try {
            userMapper.insert(user);
        } catch (DuplicateKeyException failure) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "User already exists");
        }
        userMapper.insertCredential(user.getId(), hash);
        userMapper.grantVisit(user.getId());

        return userMapper.findById(user.getId());
    }

}