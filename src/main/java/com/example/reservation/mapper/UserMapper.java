package com.example.reservation.mapper;

import com.example.reservation.entity.User;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

public interface UserMapper {

    User findById(@Param("id") Long id);
    int insert(User user);

    record Account(long userId, String username, String passwordHash, String accountStatus, boolean administrator) {}

    @Select("""
        SELECT u.id AS user_id, u.username, c.password_hash, c.account_status,
               EXISTS (SELECT 1 FROM user_roles r
                       WHERE r.user_id = u.id AND r.role_code = 'ADMIN' AND r.role_status = 'ACTIVE') AS administrator
        FROM users u
        JOIN user_credentials c ON c.user_id = u.id
        WHERE u.username = #{username}
        """)
    Account findAccount(String username);

    @Insert("INSERT INTO user_credentials (user_id, password_hash) VALUES (#{userId}, #{hash})")
    void insertCredential(long userId, String hash);

    @Insert("INSERT INTO user_permissions (user_id, permission_type) VALUES (#{userId}, 'VISIT')")
    void grantVisit(long userId);

}