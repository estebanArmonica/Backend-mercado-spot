package com.safiraenergia.mercadospot.config;

import com.sun.management.GarbageCollectionNotificationInfo;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import javax.management.ListenerNotFoundException;
import javax.management.NotificationEmitter;
import javax.management.NotificationListener;
import javax.management.openmbean.CompositeData;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryUsage;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

@Slf4j
@Component
@ConditionalOnProperty(name = "app.gc-monitoring.enabled", havingValue = "true", matchIfMissing = true)
public class GarbageCollectorMonitor {

    private record GcStats(LongAdder count, LongAdder totalMs) {
        GcStats() { this(new LongAdder(), new LongAdder()); }
    }

    private record Registration(NotificationEmitter emitter, NotificationListener listener) {}

    private static final long BYTES_PER_MB = 1024 * 1024;

    private final Map<String, GcStats> stats = new ConcurrentHashMap<>();
    private final List<Registration> registrations = new ArrayList<>();
    private final long longGcThresholdMs;

    public GarbageCollectorMonitor(@Value("${app.gc-monitoring.long-gc-threshold-ms:1000}") long longGcThresholdMs) {
        this.longGcThresholdMs = longGcThresholdMs;
    }

    @PostConstruct
    void register() {
        for (GarbageCollectorMXBean bean : ManagementFactory.getGarbageCollectorMXBeans()) {
            if (bean instanceof NotificationEmitter emitter) {
                NotificationListener listener = (notification, handback) -> {
                    if (GarbageCollectionNotificationInfo.GARBAGE_COLLECTION_NOTIFICATION
                            .equals(notification.getType())) {
                        onGc(GarbageCollectionNotificationInfo.from((CompositeData) notification.getUserData()));
                    }
                };
                emitter.addNotificationListener(listener, null, null);
                registrations.add(new Registration(emitter, listener));
            }
        }
        log.info("Monitoreo de Garbage Collector registrado ({} collectors)", registrations.size());
    }

    @PreDestroy
    void unregister() {
        for (Registration r : registrations) {
            try {
                r.emitter().removeNotificationListener(r.listener(), null, null);
            } catch (ListenerNotFoundException e) {
                log.debug("Listener de GC ya removido", e);
            }
        }
        registrations.clear();
    }

    // Debe ser liviano: se ejecuta en un hilo de notificaciones de la JVM
    private void onGc(GarbageCollectionNotificationInfo info) {
        long duration = info.getGcInfo().getDuration();

        GcStats s = stats.computeIfAbsent(info.getGcName(), k -> new GcStats());
        s.count().increment();
        s.totalMs().add(duration);

        if (duration > longGcThresholdMs) {
            log.warn("GC largo: {} - {}ms, acción: {}, memoria antes: {}MB, después: {}MB",
                    info.getGcName(), duration, info.getGcAction(),
                    sumMb(info.getGcInfo().getMemoryUsageBeforeGc()),
                    sumMb(info.getGcInfo().getMemoryUsageAfterGc()));
        } else {
            log.debug("GC: {} - {}ms, acción: {}", info.getGcName(), duration, info.getGcAction());
        }
    }

    @Scheduled(fixedDelayString = "${app.gc-monitoring.log-interval:PT1M}")
    public void logStatistics() {
        stats.forEach((name, s) -> {
            long count = s.count().sum();
            long total = s.totalMs().sum();
            log.info("GC {}: {} colecciones, total {}ms, promedio {}ms",
                    name, count, total, count > 0 ? total / count : 0);
        });

        MemoryUsage heap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
        long usedMb = heap.getUsed() / BYTES_PER_MB;
        long maxMb = heap.getMax() > 0 ? heap.getMax() / BYTES_PER_MB : -1;
        if (maxMb > 0) {
            log.info("Heap: {}MB / {}MB ({}%)", usedMb, maxMb, usedMb * 100 / maxMb);
        } else {
            log.info("Heap: {}MB (máximo no definido)", usedMb);
        }
    }

    private static long sumMb(Map<String, MemoryUsage> usage) {
        return usage.values().stream().mapToLong(MemoryUsage::getUsed).sum() / BYTES_PER_MB;
    }
}