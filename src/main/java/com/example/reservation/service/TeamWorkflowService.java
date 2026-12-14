package com.example.reservation.service;

import com.example.reservation.domain.ReservationConflict;
import com.example.reservation.domain.ReservationSlot;
import com.example.reservation.domain.TimeSlot;
import com.example.reservation.mapper.ResourceWorkflowMapper;
import com.example.reservation.mapper.TeamWorkflowMapper;
import com.example.reservation.mapper.TeamWorkflowMapper.AffectedTeam;
import com.example.reservation.mapper.TeamWorkflowMapper.Team;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;

@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
public class TeamWorkflowService {
    public record Result(long teamId, String bookingStatus) {}

    private final TeamWorkflowMapper teams;
    private final ResourceWorkflowMapper resources;
    private final ReservationGuards guards;
    private final FacilityAllocationService facilityAllocation;
    private final String leadTimeSetting;
    private final int bookingWindowDays;

    TeamWorkflowService(TeamWorkflowMapper teams, ResourceWorkflowMapper resources, ReservationGuards guards,
                        FacilityAllocationService facilityAllocation,
                        @Value("${reservation.join-lead-time:}") String leadTimeSetting,
                        @Value("${reservation.booking-window-days:7}") int bookingWindowDays) {
        if (bookingWindowDays < 0) {
            throw new IllegalArgumentException("reservation.booking-window-days must be nonnegative");
        }
        this.teams = teams;
        this.resources = resources;
        this.guards = guards;
        this.facilityAllocation = facilityAllocation;
        this.leadTimeSetting = leadTimeSetting;
        this.bookingWindowDays = bookingWindowDays;
    }

    public Result create(long creator, long instrument, LocalDate date, TimeSlot slot) {
        var permission = guards.lockExperimentForUse(creator);
        LocalTime startsAt = guards.lock(date, slot);
        guards.requireExperiment(permission);
        if (leadTimeSetting.isBlank()) {
            throw new IllegalStateException("Configure reservation.join-lead-time before creating teams");
        }
        Duration leadTime = Duration.parse(leadTimeSetting);
        if (leadTime.isNegative()) {
            throw new IllegalStateException("reservation.join-lead-time must be nonnegative");
        }
        LocalDateTime deadline = date.atTime(startsAt).minus(leadTime);
        LocalDateTime now = guards.currentTime();
        LocalDate today = now.toLocalDate();
        if (date.isBefore(today) || date.isAfter(today.plusDays(bookingWindowDays))) {
            throw new ReservationConflict("Reservation date is outside the experiment booking window");
        }
        if (!now.isBefore(deadline)) {
            throw new ReservationConflict("Join deadline has passed");
        }
        Integer capacity = teams.instrumentCapacity(instrument);
        if (capacity == null) {
            throw new ReservationConflict("Active instrument required");
        }
        requireInstrumentNotUnderMaintenance(instrument, date, slot);
        if (teams.instrumentOwner(instrument, date, slot) != null) {
            throw new ReservationConflict("Instrument already has an active occupancy");
        }
        requireAvailableMembershipSlot(creator, date, slot, null);
        teams.insertTeam(creator, instrument, date, slot, capacity, deadline);
        long id = guards.insertedId();
        teams.insertMember(id, creator);
        teams.log(id, creator, creator, "TEAM_CREATED", instrument);
        return resultAfterCompetition(id, creator);
    }

    public Result join(long teamId, long user) {
        var permission = guards.lockExperimentForUse(user);
        Team team = lockTeam(teamId);
        String status = teams.memberStatus(teamId, user);
        boolean activeMember = "ACTIVE".equals(status);
        if (!activeMember) {
            guards.requireExperiment(permission);
        }
        if ("FORMING".equals(team.bookingStatus()) && instrumentOwnedByAnother(team)) {
            return markLost(team, user);
        }
        if (activeMember || "LOST".equals(team.bookingStatus())) {
            return new Result(teamId, team.bookingStatus());
        }
        requireInstrumentNotUnderMaintenance(team.instrumentId(), team.reservationDate(), team.timeSlot());
        if ("PENDING_REVIEW".equals(status) || !isOpen(team) || team.members() >= team.capacity()) {
            throw new ReservationConflict("Team is unavailable or member requires review");
        }
        requireAvailableMembershipSlot(user, team.reservationDate(), team.timeSlot(), team.id());
        if ("LEFT".equals(status)) {
            teams.rejoin(teamId, user);
        } else {
            teams.insertMember(teamId, user);
        }
        teams.changeCount(teamId, 1);
        teams.log(teamId, user, user, "MEMBER_JOINED", null);
        return resultAfterCompetition(teamId, user);
    }

    public void leave(long teamId, long user) {
        Team team = lockTeam(teamId);
        if (!isLive(team)) {
            return;
        }
        if (teams.changeMember(teamId, user, "ACTIVE", "LEFT") == 1) {
            teams.changeCount(teamId, -1);
            teams.log(teamId, user, user, "MEMBER_LEFT", null);
        }
    }

    public void revokeExperimentPermission(long operator, long user) {
        guards.administrator(operator);
        if (teams.lockExperimentStatus(user) == null) {
            return;
        }
        // With the permission row exclusively locked, no workflow can activate a new membership for this user.
        var affected = teams.teamsForRevocation(user);
        guards.lockAll(affected.stream().map(AffectedTeam::slot).toList());
        teams.revokeExperiment(user, operator);
        for (AffectedTeam entry : affected) {
            Team team = lockTeamAt(entry.id(), entry.slot());
            if (isLive(team) && teams.changeMember(team.id(), user, "ACTIVE", "PENDING_REVIEW") == 1) {
                teams.log(team.id(), operator, user, "MEMBER_REVIEW_REQUIRED", null);
            }
        }
    }

    public Result resolveReview(long teamId, long administrator, long user, boolean restore) {
        var permission = restore ? guards.lockExperimentForUse(user) : null;
        Team team = lockTeam(teamId);
        guards.administrator(administrator);
        if (!isLive(team) || !"PENDING_REVIEW".equals(teams.memberStatus(teamId, user))) {
            return new Result(teamId, team.bookingStatus());
        }
        if (restore) {
            guards.requireExperiment(permission);
            requireAvailableMembershipSlot(user, team.reservationDate(), team.timeSlot(), team.id());
            teams.changeMember(teamId, user, "PENDING_REVIEW", "ACTIVE");
            teams.log(teamId, administrator, user, "MEMBER_RESTORED", null);
            return resultAfterCompetition(teamId, administrator);
        }
        teams.changeMember(teamId, user, "PENDING_REVIEW", "LEFT");
        teams.changeCount(teamId, -1);
        teams.log(teamId, administrator, user, "MEMBER_REVIEW_REMOVED", null);
        return new Result(teamId, team.bookingStatus());
    }

    public Result retryCompetitionAsAdministrator(long teamId, long operator) {
        lockTeam(teamId);
        guards.administrator(operator);
        return resultAfterCompetition(teamId, operator);
    }

    Team lockTeam(long teamId) {
        ReservationSlot slot = teams.findSlot(teamId);
        if (slot == null) {
            throw new ReservationConflict("Team does not exist");
        }
        guards.lock(slot);
        return lockTeamAt(teamId, slot);
    }

    private Team lockTeamAt(long teamId, ReservationSlot slot) {
        Team locked = teams.lockTeam(teamId);
        if (locked == null || !slot.date().equals(locked.reservationDate()) || locked.timeSlot() != slot.timeSlot()) {
            throw new ReservationConflict("Team changed while waiting for the booking lock");
        }
        return locked;
    }

    private Result resultAfterCompetition(long id, long operator) {
        Team team = teams.lockTeam(id);
        if (!"FORMING".equals(team.bookingStatus()) || !isOpen(team) || team.members() != team.capacity()
                || teams.activeCount(id) != team.capacity()) {
            return new Result(id, team.bookingStatus());
        }
        if (resources.instrumentUnavailable(team.instrumentId(), team.reservationDate(), team.timeSlot())) {
            return new Result(id, team.bookingStatus());
        }
        Long owner = teams.instrumentOwner(team.instrumentId(), team.reservationDate(), team.timeSlot());
        if (owner != null && owner != id) {
            return markLost(team, operator);
        }
        if (owner == null) {
            teams.occupyInstrument(id);
        }
        teams.setStatus(id, "CONFIRMED", team.joinStatus());
        teams.log(id, operator, null, "INSTRUMENT_CONFIRMED", team.instrumentId());
        for (long competitor : teams.formingCompetitors(team.instrumentId(), team.reservationDate(), team.timeSlot(), id)) {
            markLost(teams.lockTeam(competitor), operator);
        }
        facilityAllocation.allocateForConfirmedTeam(id, operator);
        return new Result(id, "CONFIRMED");
    }

    private boolean instrumentOwnedByAnother(Team team) {
        Long owner = teams.instrumentOwner(team.instrumentId(), team.reservationDate(), team.timeSlot());
        return owner != null && owner != team.id();
    }

    private Result markLost(Team team, long operator) {
        teams.setStatus(team.id(), "LOST", "CLOSED");
        resources.cancelPendingRequests(team.id());
        teams.log(team.id(), operator, null, "INSTRUMENT_LOST", team.instrumentId());
        return new Result(team.id(), "LOST");
    }

    private void requireInstrumentNotUnderMaintenance(long instrument, LocalDate date, TimeSlot slot) {
        if (resources.instrumentUnderMaintenance(instrument, date, slot)) {
            throw new ReservationConflict("Instrument is under maintenance");
        }
    }

    private void requireAvailableMembershipSlot(long user, LocalDate date, TimeSlot slot, Long excludedTeam) {
        // The date/slot lock is already held. READ COMMITTED sees earlier holders' committed membership writes.
        if (teams.hasEffectiveMembership(user, date, slot, excludedTeam)) {
            throw new ReservationConflict("User already belongs to another active team in this date and time slot");
        }
    }

    private boolean isLive(Team team) {
        return "FORMING".equals(team.bookingStatus()) || "CONFIRMED".equals(team.bookingStatus());
    }

    private boolean isOpen(Team team) {
        return isLive(team) && "OPEN".equals(team.joinStatus()) && guards.currentTime().isBefore(team.deadline());
    }

    public void grantExperimentPermission(long operator, long user) {
        guards.administrator(operator);
        teams.grantExperimentIfAbsent(user, operator);
        String status = teams.lockExperimentStatus(user);
        if (status == null) {
            throw new ReservationConflict("User does not exist");
        }
        restoreExperiment(user, status);
    }

    public void restoreExperimentPermission(long operator, long user) {
        guards.administrator(operator);
        String status = teams.lockExperimentStatus(user);

        if (status == null) {
            throw new ReservationConflict("Experiment permission does not exist");
        }
        restoreExperiment(user, status);
    }

    private void restoreExperiment(long user, String status) {
        if ("ACTIVE".equals(status)) {
            return;
        }

        if (!"REVOKED".equals(status)) {
            throw new ReservationConflict("Invalid permission status");
        }

        teams.restoreExperiment(user);
    }
}
