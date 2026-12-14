package com.example.reservation.mapper;

import com.example.reservation.domain.ReservationSlot;
import com.example.reservation.domain.TimeSlot;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.time.LocalTime;

public interface ReservationGuardMapper {
    record ExperimentPermission(String status, LocalDateTime validFrom, LocalDateTime validUntil) {}

    @Select("SELECT start_time FROM time_slot_definitions WHERE slot_code = #{slot}")
    LocalTime slotStart(TimeSlot slot);

    @Insert("""
        INSERT INTO reservation_slot_locks (reservation_date, time_slot)
        VALUES (#{date}, #{timeSlot})
        ON DUPLICATE KEY UPDATE reservation_date = reservation_slot_locks.reservation_date
        """)
    void acquireSlot(ReservationSlot slot);

    @Select("""
        SELECT permission_status, valid_from, valid_until FROM user_permissions
        WHERE user_id = #{userId} AND permission_type = 'EXPERIMENT'
        FOR SHARE
        """)
    ExperimentPermission lockExperimentForUse(long userId);

    @Select("SELECT CURRENT_TIMESTAMP")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    LocalDateTime currentTime();

    @Select("""
        SELECT id FROM user_permissions
        WHERE user_id = #{userId} AND permission_type = 'VISIT'
        FOR SHARE
        """)
    Long lockVisitForRegistration(long userId);

    @Select("""
        SELECT id FROM user_permissions
        WHERE user_id = #{userId} AND permission_type = 'VISIT'
          AND permission_status = 'ACTIVE' AND valid_from <= CURRENT_TIMESTAMP
          AND (valid_until IS NULL OR valid_until > CURRENT_TIMESTAMP)
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    Long activeVisitPermission(long userId);

    @Select("""
        SELECT id FROM user_roles
        WHERE user_id = #{userId} AND role_code = 'ADMIN' AND role_status = 'ACTIVE'
        FOR SHARE
        """)
    Long activeAdministrator(long userId);

    @Select("SELECT LAST_INSERT_ID()")
    long insertedId();
}
