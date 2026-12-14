package com.example.reservation.service;

import com.example.reservation.dto.VisitSessionListResponse;
import com.example.reservation.dto.VisitSessionResponse;
import com.example.reservation.mapper.VisitSessionQueryMapper;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;

import static com.example.reservation.config.VisitCacheConfiguration.DETAIL;
import static com.example.reservation.config.VisitCacheConfiguration.LIST;

@Service
public class VisitSessionQueryService {
    private final VisitSessionQueryMapper sessions;

    VisitSessionQueryService(VisitSessionQueryMapper sessions) {
        this.sessions = sessions;
    }

    @Cacheable(cacheNames = LIST, key = "'upcoming'")
    public VisitSessionListResponse listUpcoming() {
        return new VisitSessionListResponse(sessions.listUpcoming());
    }

    @Cacheable(cacheNames = DETAIL, key = "#p0", unless = "#result == null")
    public VisitSessionResponse findSession(long sessionId) {
        return sessions.findSession(sessionId);
    }
}
