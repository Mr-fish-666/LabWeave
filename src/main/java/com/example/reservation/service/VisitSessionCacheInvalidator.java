package com.example.reservation.service;

import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.cache.interceptor.CacheErrorHandler;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import static com.example.reservation.config.VisitCacheConfiguration.DETAIL;
import static com.example.reservation.config.VisitCacheConfiguration.LIST;

@Component
class VisitSessionCacheInvalidator {
    record SessionsChanged() {}

    private final CacheManager caches;
    private final CacheErrorHandler errors;

    VisitSessionCacheInvalidator(CacheManager caches, CacheErrorHandler errors) {
        this.caches = caches;
        this.errors = errors;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void clearSessionCaches(SessionsChanged event) {
        clear(LIST);
        clear(DETAIL);
    }

    private void clear(String name) {
        Cache cache = caches.getCache(name);
        if (cache != null) {
            try {
                cache.invalidate();
            } catch (RuntimeException error) {
                errors.handleCacheClearError(error, cache);
            }
        }
    }
}
