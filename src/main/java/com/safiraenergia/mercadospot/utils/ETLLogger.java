package com.safiraenergia.mercadospot.utils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@Component
@RequiredArgsConstructor
public class ETLLogger {

    private static final Path ETL_LOG_FILE = Path.of("logs/etl-process.log");
    private static final Path ERROR_LOG_FILE = Path.of("logs/etl-errors.log");
    private static final Path SUCCESS_LOG_FILE = Path.of("logs/etl-success.log");

    private static final DateTimeFormatter FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");

    private final JobLogStream stream;
    
    public void logInfo(String jobId, String message) {
        record(jobId, "INFO", message, ETL_LOG_FILE);
        log.info("JOB {}: {}", jobId, message);
    }

    public void logWarning(String jobId, String message) {
        record(jobId, "WARNING", message, ETL_LOG_FILE);
        log.warn("JOB {}: {}", jobId, message);
    }

    public void logSuccess(String jobId, String message, int recordsInserted) {
        String full = message + " - Registros insertados: " + recordsInserted;
        record(jobId, "SUCCESS", full, SUCCESS_LOG_FILE);
        log.info("JOB {}: {}", jobId, full);
    }

    public void logError(String jobId, String message, Exception e) {
        String detail = (e != null && e.getMessage() != null) ? " - " + e.getMessage() : "";
        record(jobId, "ERROR", message + detail, ERROR_LOG_FILE);
        log.error("JOB {}: {}{}", jobId, message, detail, e);
    }

    private void record(String jobId, String level, String message, Path file) {
        String line = String.format("[%s] [%s] %s", now(), level, message);
        writeToFile(file, String.format("[JOB:%s] %s%n", jobId, line));
        stream.publish(jobId, line);
    }

    private static String now() {
        return LocalDateTime.now().format(FORMATTER);
    }

    private synchronized void writeToFile(Path file, String content) {
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, content, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            log.error("No se pudo escribir en el archivo de log: {}", file, e);
        }
    }
}
