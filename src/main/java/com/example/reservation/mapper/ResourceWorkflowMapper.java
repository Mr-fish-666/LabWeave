package com.example.reservation.mapper;

import com.example.reservation.domain.TimeSlot;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

public interface ResourceWorkflowMapper {
    record PendingRequest(long id, long categoryId, int quantity) {}
    record Allocation(long id, long requestId, long teamId, long facilityId, LocalDateTime releasedAt) {}
    record FacilityOccupancy(long allocationId, long teamId) {}
    record InstrumentUse(long instrumentId, LocalDate date, TimeSlot slot) {}
    record FacilityUse(long teamId, long facilityId, LocalDate date, TimeSlot slot) {}

    @Select("""
        SELECT NOT EXISTS (SELECT 1 FROM instruments WHERE id = #{id} AND status = 'ACTIVE')
            OR EXISTS (SELECT 1 FROM instrument_maintenance
                       WHERE instrument_id = #{id} AND reservation_date = #{date} AND time_slot = #{slot}
                         AND maintenance_status <> 'CANCELLED')
            OR EXISTS (SELECT 1 FROM visit_blocked_instruments b JOIN visit_sessions v ON v.id = b.visit_session_id
                       WHERE b.instrument_id = #{id} AND v.visit_date = #{date} AND v.time_slot = #{slot}
                         AND v.status <> 'CANCELLED')
            OR EXISTS (SELECT 1 FROM lab_closures
                       WHERE reservation_date = #{date} AND time_slot = #{slot} AND closure_status <> 'CANCELLED')
        """)
    boolean instrumentUnavailable(long id, LocalDate date, TimeSlot slot);

    @Select("""
        SELECT EXISTS (SELECT 1 FROM instrument_maintenance
                       WHERE instrument_id = #{id} AND reservation_date = #{date} AND time_slot = #{slot}
                         AND maintenance_status <> 'CANCELLED')
        """)
    boolean instrumentUnderMaintenance(long id, LocalDate date, TimeSlot slot);

    @Select("""
        SELECT EXISTS (
            SELECT 1 FROM facility_categories c JOIN instruments i ON i.id = #{instrument}
            WHERE c.id = #{category} AND c.status = 'ACTIVE'
              AND (c.sharing_scope = 'GLOBAL' OR c.instrument_category_id = i.category_id)
        )
        """)
    boolean facilityCategoryApplicable(long category, long instrument);

    @Select("""
        SELECT f.id
        FROM facilities f JOIN facility_categories c ON c.id = f.facility_category_id
        JOIN instruments i ON i.id = #{instrument}
        WHERE f.facility_category_id = #{category} AND f.status = 'ACTIVE' AND c.status = 'ACTIVE'
          AND (c.sharing_scope = 'GLOBAL' OR c.instrument_category_id = i.category_id)
          AND NOT EXISTS (SELECT 1 FROM facility_maintenance
                          WHERE facility_id = f.id AND reservation_date = #{date} AND time_slot = #{slot}
                            AND maintenance_status <> 'CANCELLED')
          AND NOT EXISTS (SELECT 1 FROM facility_slot_occupancy
                          WHERE facility_id = f.id AND reservation_date = #{date} AND time_slot = #{slot})
          AND NOT EXISTS (SELECT 1 FROM lab_closures
                          WHERE reservation_date = #{date} AND time_slot = #{slot}
                            AND closure_status <> 'CANCELLED')
        ORDER BY f.id
        LIMIT #{quantity}
        """)
    List<Long> availableFacilities(long category, long instrument, LocalDate date, TimeSlot slot, int quantity);

    @Select("""
        SELECT id, facility_category_id, quantity
        FROM team_facility_requests WHERE team_booking_id = #{team} AND request_status = 'PENDING'
        ORDER BY id
        """)
    List<PendingRequest> pendingRequests(long team);

    @Insert("""
        INSERT INTO team_facility_requests (team_booking_id, facility_category_id, quantity, requested_by, request_status)
        VALUES (#{team}, #{category}, #{quantity}, #{user}, 'PENDING')
        """)
    void request(long team, long category, int quantity, long user);

    @Select("""
        SELECT id FROM team_facility_allocations
        WHERE team_booking_id = #{team} AND released_at IS NULL ORDER BY id
        """)
    List<Long> unreleasedIds(long team);

    @Select("""
        SELECT id, team_facility_request_id, team_booking_id, facility_id, released_at
        FROM team_facility_allocations WHERE id = #{id} FOR UPDATE
        """)
    Allocation lockAllocation(long id);

    @Insert("""
        INSERT INTO team_facility_allocations (team_facility_request_id, team_booking_id, facility_id, allocation_status)
        SELECT id, team_booking_id, #{facility}, 'ALLOCATED' FROM team_facility_requests WHERE id = #{request}
        """)
    int insertAllocation(long request, long facility);

    @Insert("""
        INSERT INTO facility_slot_occupancy (allocation_id, team_booking_id, facility_id, reservation_date, time_slot)
        SELECT a.id, a.team_booking_id, a.facility_id, b.reservation_date, b.time_slot
        FROM team_facility_allocations a JOIN team_bookings b ON b.id = a.team_booking_id WHERE a.id = #{allocation}
        """)
    int occupyFacility(long allocation);

    @Update("""
        UPDATE team_facility_requests SET request_status = #{status}
        WHERE id = #{id} AND request_status = 'PENDING'
        """)
    int finishRequest(long id, String status);

    @Update("""
        UPDATE team_facility_requests SET request_status = 'CANCELLED'
        WHERE team_booking_id = #{team} AND request_status = 'PENDING'
        """)
    void cancelPendingRequests(long team);

    @Select("""
        SELECT team_booking_id, facility_id, reservation_date, time_slot
        FROM facility_slot_occupancy WHERE allocation_id = #{allocation}
        """)
    FacilityUse facilityUse(long allocation);

    @Delete("""
        DELETE FROM facility_slot_occupancy
        WHERE allocation_id = #{allocation} AND team_booking_id = #{team} AND facility_id = #{facility}
          AND reservation_date = #{date} AND time_slot = #{slot}
        """)
    int freeFacility(long allocation, long team, long facility, LocalDate date, TimeSlot slot);

    @Update("""
        UPDATE team_facility_allocations SET allocation_status = 'RELEASED', released_at = CURRENT_TIMESTAMP
        WHERE id = #{id} AND released_at IS NULL
        """)
    void markReleased(long id);

    @Select("""
        SELECT instrument_id, reservation_date, time_slot FROM instrument_slot_occupancy
        WHERE team_booking_id = #{team}
        """)
    InstrumentUse instrumentUse(long team);

    @Delete("""
        DELETE FROM instrument_slot_occupancy
        WHERE team_booking_id = #{team} AND instrument_id = #{instrument}
          AND reservation_date = #{date} AND time_slot = #{slot}
        """)
    int freeInstrument(long team, long instrument, LocalDate date, TimeSlot slot);

    @Select("""
        SELECT allocation_id, team_booking_id FROM facility_slot_occupancy
        WHERE facility_id = #{id} AND reservation_date = #{date} AND time_slot = #{slot}
        """)
    FacilityOccupancy facilityOccupancy(long id, LocalDate date, TimeSlot slot);

    @Update("""
        UPDATE instrument_maintenance SET maintenance_status = 'CANCELLED', reason = #{reason}
        WHERE instrument_id = #{id} AND reservation_date = #{date} AND time_slot = #{slot}
        """)
    void cancelInstrumentMaintenance(long id, LocalDate date, TimeSlot slot, String reason);

    @Update("""
        UPDATE facility_maintenance SET maintenance_status = 'CANCELLED', reason = #{reason}
        WHERE facility_id = #{id} AND reservation_date = #{date} AND time_slot = #{slot}
        """)
    void cancelFacilityMaintenance(long id, LocalDate date, TimeSlot slot, String reason);

    @Update("""
        UPDATE lab_closures SET closure_status = 'CANCELLED', reason = #{reason}
        WHERE reservation_date = #{date} AND time_slot = #{slot}
        """)
    void cancelLabClosure(LocalDate date, TimeSlot slot, String reason);

    @Insert("""
        INSERT INTO instrument_maintenance (instrument_id, reservation_date, time_slot, maintenance_status, reason, created_by)
        VALUES (#{id}, #{date}, #{slot}, #{status}, #{reason}, #{operator})
        ON DUPLICATE KEY UPDATE maintenance_status = #{status}, reason = #{reason}
        """)
    void instrumentMaintenance(long id, LocalDate date, TimeSlot slot, String status, String reason, long operator);

    @Insert("""
        INSERT INTO facility_maintenance (facility_id, reservation_date, time_slot, maintenance_status, reason, created_by)
        VALUES (#{id}, #{date}, #{slot}, #{status}, #{reason}, #{operator})
        ON DUPLICATE KEY UPDATE maintenance_status = #{status}, reason = #{reason}
        """)
    void facilityMaintenance(long id, LocalDate date, TimeSlot slot, String status, String reason, long operator);

    @Insert("""
        INSERT INTO lab_closures (reservation_date, time_slot, closure_status, reason, created_by)
        VALUES (#{date}, #{slot}, #{status}, #{reason}, #{operator})
        ON DUPLICATE KEY UPDATE closure_status = #{status}, reason = #{reason}
        """)
    void labClosure(LocalDate date, TimeSlot slot, String status, String reason, long operator);
}
