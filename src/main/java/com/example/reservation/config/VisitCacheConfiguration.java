package com.example.reservation.config;

import com.example.reservation.dto.VisitSessionListResponse;
import com.example.reservation.dto.VisitSessionResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cache.Cache;
import org.springframework.cache.annotation.CachingConfigurer;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.interceptor.CacheErrorHandler;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.cache.BatchStrategies;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.cache.RedisCacheWriter;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.serializer.JacksonJsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializationContext.SerializationPair;

import java.time.Duration;
import java.util.Map;

@Configuration(proxyBeanMethods = false)
@EnableCaching
public class VisitCacheConfiguration implements CachingConfigurer {
    public static final String LIST = "visitSessionList";
    public static final String DETAIL = "visitSessionDetail";

    private static final Logger LOG = LoggerFactory.getLogger(VisitCacheConfiguration.class);

    @Bean
    RedisCacheManager visitCacheManager(RedisConnectionFactory connections) {
        RedisCacheConfiguration defaults = RedisCacheConfiguration.defaultCacheConfig()
                .entryTtl(Duration.ofSeconds(20))
                .disableCachingNullValues()
                .prefixCacheNameWith("reservation:v3.6:");
        RedisCacheWriter writer = RedisCacheWriter.create(connections,
                options -> options.batchStrategy(BatchStrategies.scan(1000)).immediateWrites());
        return RedisCacheManager.builder(writer)
                .cacheDefaults(defaults)
                .withInitialCacheConfigurations(Map.of(
                        LIST, defaults.serializeValuesWith(SerializationPair.fromSerializer(
                                new JacksonJsonRedisSerializer<>(VisitSessionListResponse.class))),
                        DETAIL, defaults.serializeValuesWith(SerializationPair.fromSerializer(
                                new JacksonJsonRedisSerializer<>(VisitSessionResponse.class)))))
                .disableCreateOnMissingCache()
                .build();
    }

    @Bean
    @Override
    public CacheErrorHandler errorHandler() {
        return new CacheErrorHandler() {
            @Override
            public void handleCacheGetError(RuntimeException error, Cache cache, Object key) {
                logFailure("GET", cache, error);
            }

            @Override
            public void handleCachePutError(RuntimeException error, Cache cache, Object key, Object value) {
                logFailure("SET", cache, error);
            }

            @Override
            public void handleCacheEvictError(RuntimeException error, Cache cache, Object key) {
                logFailure("EVICT", cache, error);
            }

            @Override
            public void handleCacheClearError(RuntimeException error, Cache cache) {
                logFailure("EVICT", cache, error);
            }
        };
    }

    private static void logFailure(String operation, Cache cache, RuntimeException error) {
        LOG.warn("Redis {} failed for cache {} ({})", operation, cache.getName(), error.getClass().getSimpleName());
    }
}
