package org.zapphyre.managedcache.aop;

import org.aspectj.lang.JoinPoint;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.reflect.MethodSignature;
import org.junit.jupiter.api.Test;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import org.zapphyre.managedcache.annotation.DomainCache;
import org.zapphyre.managedcache.annotation.DomainCacheEvict;
import org.zapphyre.managedcache.config.SegmentCacheRegistry;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ManagedCacheAspectTest {

    record SampleDto(String name) {
    }

    static class SampleService {
        @DomainCache
        public List<SampleDto> loadAll() {
            return List.of();
        }

        @DomainCacheEvict
        public List<SampleDto> replaceAll(List<SampleDto> items) {
            return items;
        }
    }

    @Test
    void cachesEmptyCollectionUntilEvicted() throws Throwable {
        ConcurrentMapCacheManager cacheManager = new ConcurrentMapCacheManager();
        SegmentCacheRegistry registry = new SegmentCacheRegistry(new String[0]) {
            @Override
            public boolean isCacheable(Class<?> clazz, String segment) {
                return SampleDto.class.equals(clazz);
            }

            @Override
            public Set<Class<?>> getAffectedClasses(Class<?> clazz, String segment) {
                return Set.of(clazz);
            }
        };
        ManagedCacheAspect aspect = new ManagedCacheAspect(cacheManager, registry);

        Method loadAllMethod = SampleService.class.getMethod("loadAll");
        DomainCache readCfg = loadAllMethod.getAnnotation(DomainCache.class);
        Method replaceAllMethod = SampleService.class.getMethod("replaceAll", List.class);
        DomainCacheEvict evictCfg = replaceAllMethod.getAnnotation(DomainCacheEvict.class);

        AtomicInteger dbCalls = new AtomicInteger();
        AtomicReference<List<SampleDto>> backing = new AtomicReference<>(List.of());

        ProceedingJoinPoint readPjp = proceedingJoinPoint(loadAllMethod, new Object[0], () -> {
            dbCalls.incrementAndGet();
            return backing.get();
        });

        // Empty list must be cached after first MISS
        assertEquals(List.of(), aspect.handleRead(readPjp, readCfg));
        assertEquals(List.of(), aspect.handleRead(readPjp, readCfg));
        assertEquals(List.of(), aspect.handleRead(readPjp, readCfg));
        assertEquals(1, dbCalls.get());

        // Evict with non-empty replacement -> next read reloads and caches populated list
        List<SampleDto> oneItem = List.of(new SampleDto("one"));
        backing.set(oneItem);
        aspect.handleEvict(joinPoint(replaceAllMethod, new Object[]{oneItem}), evictCfg, oneItem);

        assertEquals(oneItem, aspect.handleRead(readPjp, readCfg));
        assertEquals(2, dbCalls.get());

        assertEquals(oneItem, aspect.handleRead(readPjp, readCfg));
        assertEquals(2, dbCalls.get());

        // Evict back to empty list (inferred from method generic return type) -> reloads and caches empty list again
        List<SampleDto> empty = List.of();
        backing.set(empty);
        aspect.handleEvict(joinPoint(replaceAllMethod, new Object[]{empty}), evictCfg, empty);

        assertEquals(List.of(), aspect.handleRead(readPjp, readCfg));
        assertEquals(List.of(), aspect.handleRead(readPjp, readCfg));
        assertEquals(3, dbCalls.get());
    }

    private static MethodSignature methodSignature(Method method) {
        return (MethodSignature) Proxy.newProxyInstance(
                MethodSignature.class.getClassLoader(),
                new Class<?>[]{MethodSignature.class},
                (proxy, m, args) -> "getMethod".equals(m.getName()) ? method : null);
    }

    private static ProceedingJoinPoint proceedingJoinPoint(Method method, Object[] callArgs, java.util.function.Supplier<Object> body) {
        MethodSignature sig = methodSignature(method);
        return (ProceedingJoinPoint) Proxy.newProxyInstance(
                ProceedingJoinPoint.class.getClassLoader(),
                new Class<?>[]{ProceedingJoinPoint.class},
                (proxy, m, args) -> switch (m.getName()) {
                    case "getSignature" -> sig;
                    case "getArgs" -> callArgs;
                    case "proceed" -> body.get();
                    default -> null;
                });
    }

    private static JoinPoint joinPoint(Method method, Object[] callArgs) {
        MethodSignature sig = methodSignature(method);
        return (JoinPoint) Proxy.newProxyInstance(
                JoinPoint.class.getClassLoader(),
                new Class<?>[]{JoinPoint.class},
                (proxy, m, args) -> switch (m.getName()) {
                    case "getSignature" -> sig;
                    case "getArgs" -> callArgs;
                    default -> null;
                });
    }
}
