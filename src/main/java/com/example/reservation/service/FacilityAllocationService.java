package com.example.reservation.service;

import com.example.reservation.domain.ReservationConflict;
import com.example.reservation.mapper.ResourceWorkflowMapper;
import com.example.reservation.mapper.TeamWorkflowMapper;
import com.example.reservation.mapper.TeamWorkflowMapper.Team;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.ArrayList;
import java.util.List;

@Service
public class FacilityAllocationService {
    private static final Logger LOG = LoggerFactory.getLogger(FacilityAllocationService.class);

    public record AllocationResult(long requestId, long facilityCategoryId, int requestedQuantity,
                                   List<Long> facilityIds, String status) {
        public int allocatedQuantity() {
            return facilityIds.size();
        }

        public int unmetQuantity() {
            return requestedQuantity - allocatedQuantity();
        }
    }

    private final ResourceWorkflowMapper resources;
    private final TeamWorkflowMapper teams;
    private final ReservationGuards guards;

    FacilityAllocationService(ResourceWorkflowMapper resources, TeamWorkflowMapper teams, ReservationGuards guards) {
        this.resources = resources;
        this.teams = teams;
        this.guards = guards;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public List<AllocationResult> allocateForConfirmedTeam(long teamId, long operator) {
        var slot = teams.findSlot(teamId);
        if (slot == null) {
            throw new ReservationConflict("Team does not exist");
        }
        // The competition transaction already holds this lock. Keep the same order on a repeated call.
        guards.lock(slot);
        Team team = teams.lockTeam(teamId);
        if (team == null || !"CONFIRMED".equals(team.bookingStatus())
                || !slot.date().equals(team.reservationDate()) || slot.timeSlot() != team.timeSlot()) {
            throw new ReservationConflict("A confirmed team at the locked date and time slot is required");
        }

        List<AllocationResult> results = new ArrayList<>();
        for (var request : resources.pendingRequests(teamId)) {
            List<Long> facilityIds = List.copyOf(resources.availableFacilities(request.categoryId(),
                    team.instrumentId(), team.reservationDate(), team.timeSlot(), request.quantity()));
            for (long facilityId : facilityIds) {
                if (resources.insertAllocation(request.id(), facilityId) != 1) {
                    throw new IllegalStateException("Facility allocation was not inserted");
                }
                long allocationId = guards.insertedId();
                if (resources.occupyFacility(allocationId) != 1) {
                    throw new IllegalStateException("Facility occupancy was not inserted");
                }
                teams.log(teamId, operator, null, "FACILITY_ALLOCATED", facilityId);
            }
            String status = resultStatus(request.quantity(), facilityIds.size());
            if (resources.finishRequest(request.id(), status) != 1) {
                throw new IllegalStateException("Pending facility request was not updated");
            }
            results.add(new AllocationResult(request.id(), request.categoryId(), request.quantity(), facilityIds, status));
        }

        List<AllocationResult> committedResults = List.copyOf(results);
        if (!committedResults.isEmpty()) {
            logAfterCommit(teamId, committedResults);
        }
        return committedResults;
    }

    private static String resultStatus(int requested, int allocated) {
        if (requested == allocated) {
            return "FULFILLED";
        }
        return allocated > 0 ? "PARTIALLY_FULFILLED" : "UNAVAILABLE";
    }

    private static void logAfterCommit(long teamId, List<AllocationResult> results) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                for (AllocationResult result : results) {
                    LOG.info("Facility request processed: teamId={}, requestId={}, facilityCategoryId={}, "
                                    + "requested={}, allocated={}, unmet={}, status={}, facilityIds={}",
                            teamId, result.requestId(), result.facilityCategoryId(), result.requestedQuantity(),
                            result.allocatedQuantity(), result.unmetQuantity(), result.status(), result.facilityIds());
                }
            }
        });
    }
}
