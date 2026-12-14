package com.example.reservation.service;

import com.example.reservation.domain.ReservationConflict;
import com.example.reservation.domain.TimeSlot;
import com.example.reservation.mapper.ResourceWorkflowMapper;
import com.example.reservation.mapper.ResourceWorkflowMapper.Allocation;
import com.example.reservation.mapper.TeamWorkflowMapper;
import com.example.reservation.mapper.TeamWorkflowMapper.Team;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;

@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
public class ResourceWorkflowService {
    private final ReservationGuards guards;
    private final TeamWorkflowService teamService;
    private final TeamWorkflowMapper teams;
    private final ResourceWorkflowMapper resources;

    ResourceWorkflowService(ReservationGuards guards, TeamWorkflowService teamService, TeamWorkflowMapper teams,
                            ResourceWorkflowMapper resources) {
        this.guards = guards;
        this.teamService = teamService;
        this.teams = teams;
        this.resources = resources;
    }

    public long requestWhileForming(long teamId, long user, long category, int quantity) {
        var permission = guards.lockExperimentForUse(user);
        Team team = teamService.lockTeam(teamId);
        guards.requireExperiment(permission);
        if (!"FORMING".equals(team.bookingStatus()) || quantity <= 0
                || !"ACTIVE".equals(teams.memberStatus(teamId, user))) {
            throw new ReservationConflict("A forming team, active member and positive quantity are required");
        }
        if (!resources.facilityCategoryApplicable(category, team.instrumentId())) {
            throw new ReservationConflict("An active facility category applicable to this instrument is required");
        }
        resources.request(teamId, category, quantity, user);
        long request = guards.insertedId();
        teams.log(teamId, user, user, "FACILITY_REQUESTED", request);
        return request;
    }

    public void releaseFacility(long operator, long teamId, long allocationId) {
        Team team = teamService.lockTeam(teamId);
        guards.administrator(operator);
        Allocation allocation = lockAllocation(team, allocationId);
        if (allocation.releasedAt() == null) {
            releaseFacility(team, allocation, operator);
        }
    }

    public void cancelTeamAsAdministrator(long operator, long teamId) {
        Team team = teamService.lockTeam(teamId);
        guards.administrator(operator);
        if ("CANCELLED".equals(team.bookingStatus())) {
            return;
        }
        if (!"FORMING".equals(team.bookingStatus()) && !"CONFIRMED".equals(team.bookingStatus())) {
            throw new ReservationConflict("Team cannot be cancelled in its current state");
        }
        cancelLockedTeam(team, operator);
    }

    private void cancelLockedTeam(Team team, long operator) {
        long teamId = team.id();
        for (long allocationId : resources.unreleasedIds(teamId)) {
            releaseFacility(team, lockAllocation(team, allocationId), operator);
        }
        var occupied = resources.instrumentUse(teamId);
        if ("CONFIRMED".equals(team.bookingStatus()) || occupied != null) {
            if (occupied == null || occupied.instrumentId() != team.instrumentId()
                    || !Objects.equals(occupied.date(), team.reservationDate()) || occupied.slot() != team.timeSlot()
                    || resources.freeInstrument(teamId, team.instrumentId(), team.reservationDate(), team.timeSlot()) != 1) {
                throw new ReservationConflict("Instrument occupancy does not match the team");
            }
            teams.log(teamId, operator, null, "INSTRUMENT_RELEASED", team.instrumentId());
        }
        resources.cancelPendingRequests(teamId);
        teams.setStatus(teamId, "CANCELLED", "CLOSED");
        teams.log(teamId, operator, null, "TEAM_CANCELLED", null);
    }

    public void setInstrumentMaintenance(long operator, long instrument, LocalDate date, TimeSlot slot,
                                         boolean scheduled, String reason) {
        guards.lock(date, slot);
        guards.administrator(operator);
        if (scheduled) {
            cancelTeams(teams.activeTeamsForInstrument(instrument, date, slot), operator);
            resources.instrumentMaintenance(instrument, date, slot, "SCHEDULED", reason, operator);
        } else {
            resources.cancelInstrumentMaintenance(instrument, date, slot, reason);
        }
    }

    public void setFacilityMaintenance(long operator, long facility, LocalDate date, TimeSlot slot,
                                       boolean scheduled, String reason) {
        guards.lock(date, slot);
        guards.administrator(operator);
        if (scheduled) {
            var occupancy = resources.facilityOccupancy(facility, date, slot);
            if (occupancy != null) {
                Team team = teams.lockTeam(occupancy.teamId());
                Allocation allocation = lockAllocation(team, occupancy.allocationId());
                if (allocation.facilityId() != facility || !date.equals(team.reservationDate()) || slot != team.timeSlot()) {
                    throw new ReservationConflict("Facility occupancy does not match the maintenance slot");
                }
                releaseFacility(team, allocation, operator);
            }
            resources.facilityMaintenance(facility, date, slot, "SCHEDULED", reason, operator);
        } else {
            resources.cancelFacilityMaintenance(facility, date, slot, reason);
        }
    }

    public void setLabClosure(long operator, LocalDate date, TimeSlot slot, boolean closed, String reason) {
        guards.lock(date, slot);
        guards.administrator(operator);
        if (closed) {
            cancelTeams(teams.activeTeamsForSlot(date, slot), operator);
            resources.labClosure(date, slot, "ACTIVE", reason, operator);
        } else {
            resources.cancelLabClosure(date, slot, reason);
        }
    }

    private void cancelTeams(List<Long> teamIds, long operator) {
        // The slot lock serializes discovery. Lock every team in ID order before taking allocation locks.
        List<Team> lockedTeams = teamIds.stream().map(teams::lockTeam).toList();
        for (Team team : lockedTeams) {
            cancelLockedTeam(team, operator);
        }
    }

    private Allocation lockAllocation(Team team, long allocationId) {
        Allocation allocation = resources.lockAllocation(allocationId);
        if (allocation == null || allocation.teamId() != team.id()) {
            throw new ReservationConflict("Allocation does not belong to the team");
        }
        return allocation;
    }

    private boolean hasFacilityUse(Team team, Allocation allocation) {
        var use = resources.facilityUse(allocation.id());
        return use != null && use.teamId() == team.id() && use.facilityId() == allocation.facilityId()
                && team.reservationDate().equals(use.date()) && team.timeSlot() == use.slot();
    }

    private void releaseFacility(Team team, Allocation allocation, long operator) {
        if (allocation.releasedAt() != null || !hasFacilityUse(team, allocation) || resources.freeFacility(allocation.id(), team.id(),
                allocation.facilityId(), team.reservationDate(), team.timeSlot()) != 1) {
            throw new ReservationConflict("Facility occupancy does not match the allocation");
        }
        resources.markReleased(allocation.id());
        teams.log(team.id(), operator, null, "FACILITY_RELEASED", allocation.facilityId());
    }
}
