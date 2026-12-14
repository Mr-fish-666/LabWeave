package com.example.reservation.mapper;

import com.example.reservation.domain.ReservationSlot;
import com.example.reservation.domain.TimeSlot;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

public interface TeamWorkflowMapper {
    record Team(long id, long creatorId, long instrumentId, LocalDate reservationDate,
                TimeSlot timeSlot, int capacity, int members, LocalDateTime deadline,
                String bookingStatus, String joinStatus) {}

    record AffectedTeam(long id, LocalDate date, TimeSlot timeSlot) {
        public ReservationSlot slot() {
            return new ReservationSlot(date, timeSlot);
        }
    }

    @Select("SELECT reservation_date AS date, time_slot FROM team_bookings WHERE id = #{id}")
    ReservationSlot findSlot(long id);

    @Select("""
        SELECT id, creator_id, instrument_id, reservation_date, time_slot, max_members_snapshot,
               current_member_count, join_deadline, booking_status, join_status
        FROM team_bookings WHERE id = #{id} FOR UPDATE
        """)
    Team lockTeam(long id);

    @Select("""
        SELECT id FROM team_bookings
        WHERE instrument_id = #{instrument} AND reservation_date = #{date} AND time_slot = #{slot}
          AND booking_status = 'FORMING' AND id <> #{winner}
        ORDER BY id
        """)
    List<Long> formingCompetitors(long instrument, LocalDate date, TimeSlot slot, long winner);

    @Select("""
        SELECT id FROM team_bookings
        WHERE instrument_id = #{instrument} AND reservation_date = #{date} AND time_slot = #{slot}
          AND booking_status IN ('FORMING', 'CONFIRMED')
        ORDER BY id
        """)
    List<Long> activeTeamsForInstrument(long instrument, LocalDate date, TimeSlot slot);

    @Select("""
        SELECT id FROM team_bookings
        WHERE reservation_date = #{date} AND time_slot = #{slot}
          AND booking_status IN ('FORMING', 'CONFIRMED')
        ORDER BY id
        """)
    List<Long> activeTeamsForSlot(LocalDate date, TimeSlot slot);

    @Select("SELECT max_capacity FROM instruments WHERE id = #{id} AND status = 'ACTIVE' FOR SHARE")
    Integer instrumentCapacity(long id);

    @Insert("""
        INSERT INTO team_bookings (creator_id, instrument_id, reservation_date, time_slot,
                                   max_members_snapshot, current_member_count, join_deadline, booking_status, join_status)
        VALUES (#{creator}, #{instrument}, #{date}, #{slot}, #{capacity}, 1, #{deadline}, 'FORMING', 'OPEN')
        """)
    void insertTeam(long creator, long instrument, LocalDate date, TimeSlot slot, int capacity, LocalDateTime deadline);

    @Select("""
        SELECT EXISTS (
            SELECT 1
            FROM team_members m JOIN team_bookings b ON b.id = m.team_booking_id
            WHERE m.user_id = #{user}
              AND m.member_status IN ('ACTIVE', 'PENDING_REVIEW')
              AND b.booking_status IN ('FORMING', 'CONFIRMED')
              AND b.reservation_date = #{date} AND b.time_slot = #{slot}
              AND (#{excludedTeam,jdbcType=BIGINT} IS NULL OR b.id <> #{excludedTeam,jdbcType=BIGINT})
        )
        """)
    boolean hasEffectiveMembership(long user, LocalDate date, TimeSlot slot, Long excludedTeam);

    @Select("SELECT member_status FROM team_members WHERE team_booking_id = #{team} AND user_id = #{user}")
    String memberStatus(long team, long user);

    @Insert("""
        INSERT INTO team_members (team_booking_id, user_id, member_status, joined_at)
        VALUES (#{team}, #{user}, 'ACTIVE', CURRENT_TIMESTAMP)
        """)
    void insertMember(long team, long user);

    @Update("""
        UPDATE team_members SET member_status = 'ACTIVE', joined_at = CURRENT_TIMESTAMP, left_at = NULL
        WHERE team_booking_id = #{team} AND user_id = #{user} AND member_status = 'LEFT'
        """)
    int rejoin(long team, long user);

    @Update("""
        UPDATE team_members
        SET member_status = #{to}, left_at = CASE WHEN #{to} = 'LEFT' THEN CURRENT_TIMESTAMP ELSE NULL END
        WHERE team_booking_id = #{team} AND user_id = #{user} AND member_status = #{from}
        """)
    int changeMember(long team, long user, String from, String to);

    @Update("""
        UPDATE team_bookings SET current_member_count = current_member_count + #{delta}
        WHERE id = #{team}
        """)
    void changeCount(long team, int delta);

    @Select("""
        SELECT COUNT(*) FROM team_members
        WHERE team_booking_id = #{team} AND member_status = 'ACTIVE'
        """)
    int activeCount(long team);

    @Select("""
        SELECT b.id, b.reservation_date AS date, b.time_slot
        FROM team_bookings b JOIN team_members m ON m.team_booking_id = b.id
        WHERE m.user_id = #{user} AND m.member_status = 'ACTIVE'
          AND b.booking_status IN ('FORMING', 'CONFIRMED')
        ORDER BY b.id
        """)
    List<AffectedTeam> teamsForRevocation(long user);

    @Update("""
        UPDATE user_permissions SET permission_status = 'REVOKED', revoked_at = CURRENT_TIMESTAMP, revoked_by = #{operator}
        WHERE user_id = #{user} AND permission_type = 'EXPERIMENT' AND permission_status <> 'REVOKED'
        """)
    void revokeExperiment(long user, long operator);

    @Select("""
        SELECT team_booking_id FROM instrument_slot_occupancy
        WHERE instrument_id = #{instrument} AND reservation_date = #{date} AND time_slot = #{slot}
        """)
    Long instrumentOwner(long instrument, LocalDate date, TimeSlot slot);

    @Insert("""
        INSERT INTO instrument_slot_occupancy (team_booking_id, instrument_id, reservation_date, time_slot)
        SELECT id, instrument_id, reservation_date, time_slot FROM team_bookings WHERE id = #{team}
        """)
    void occupyInstrument(long team);

    @Update("""
        UPDATE team_bookings SET booking_status = #{status}, join_status = #{join}
        WHERE id = #{team}
        """)
    void setStatus(long team, String status, String join);

    @Insert("""
        INSERT INTO booking_operation_logs (team_booking_id, operator_user_id, subject_user_id, operation_type, details)
        VALUES (#{team}, #{operator}, #{subject}, #{operation}, JSON_OBJECT('resourceId', #{resource,jdbcType=BIGINT}))
        """)
    void log(long team, Long operator, Long subject, String operation, Long resource);

    @Select("""
    SELECT permission_status
    FROM user_permissions
    WHERE user_id = #{user}
      AND permission_type = 'EXPERIMENT'
    FOR UPDATE
    """)
    String lockExperimentStatus(long user);

    @Insert("""
        INSERT INTO user_permissions (user_id, permission_type, granted_by)
        SELECT id, 'EXPERIMENT', #{operator} FROM users WHERE id = #{user}
        ON DUPLICATE KEY UPDATE id = user_permissions.id
        """)
    void grantExperimentIfAbsent(long user, long operator);


    @Update("""
    UPDATE user_permissions
    SET permission_status = 'ACTIVE',
        revoked_at = NULL,
        revoked_by = NULL
    WHERE user_id = #{user}
      AND permission_type = 'EXPERIMENT'
      AND permission_status = 'REVOKED'
    """)
    int restoreExperiment(long user);
}
