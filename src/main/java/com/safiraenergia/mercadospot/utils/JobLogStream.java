package com.safiraenergia.mercadospot.utils;

import java.io.IOException;

import java.util.List;
import java.util.Map;
import java.util.Set;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import lombok.extern.slf4j.Slf4j;

@Slf4j
@Component 
public class JobLogStream {
    private static final long EMITTER_TIMEOUT_MS = 30 * 60 * 1000L;

    private final Map<String, List<String>> history = new ConcurrentHashMap<>();
    private final Map<String, List<SseEmitter>> emitters = new ConcurrentHashMap<>();
    private final Set<String> finished = ConcurrentHashMap.newKeySet();

    public synchronized void publish(String jobId, String line) {
        history.computeIfAbsent(jobId, k -> new CopyOnWriteArrayList<>()).add(line);
        for (SseEmitter emitter : emitters.getOrDefault(jobId, List.of())) {
            send(jobId, emitter, line);
        }
    }

    public synchronized SseEmitter subscribe(String jobId) {
        SseEmitter emitter = new SseEmitter(EMITTER_TIMEOUT_MS);

        Runnable remove = () -> emitters.getOrDefault(jobId, List.of()).remove(emitter);
        emitter.onCompletion(remove);
        emitter.onTimeout(remove);
        emitter.onError(ex -> remove.run());

        // reproducimos lo ocurrido antes de que el cliente se conectara
        history.getOrDefault(jobId, List.of()).forEach(line -> send(jobId, emitter, line));

        if (finished.contains(jobId)) {
            emitter.complete();
        } else {
            emitters.computeIfAbsent(jobId, k -> new CopyOnWriteArrayList<>()).add(emitter);
        }
        return emitter;
    }

    public synchronized void complete(String jobId) {
        finished.add(jobId);
        List<SseEmitter> list = emitters.remove(jobId);
        if (list != null) {
            list.forEach(SseEmitter::complete);
        }
    }

    private void send(String jobId, SseEmitter emitter, String line) {
        try {
            emitter.send(SseEmitter.event().name("log").data(line));
        } catch (IOException | IllegalStateException e) {
            log.debug("Cliente SSE desconectado del job {}", jobId);
            emitters.getOrDefault(jobId, List.of()).remove(emitter);
        }
    }
}
