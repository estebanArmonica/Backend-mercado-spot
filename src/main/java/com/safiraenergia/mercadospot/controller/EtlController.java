package com.safiraenergia.mercadospot.controller;

import java.security.Principal;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.safiraenergia.mercadospot.dto.etl.ETLProgressDTO;
import com.safiraenergia.mercadospot.services.etl.IETLProcessorService;
import com.safiraenergia.mercadospot.utils.ETLLogger;
import com.safiraenergia.mercadospot.utils.JobLogStream;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@RestController
@RequestMapping("api/v1/etl")
@RequiredArgsConstructor
@Tag(name = "ETL", description = "Endpoints para procesamiento de archivos excel")
public class EtlController {

    private final IETLProcessorService etlProcessorService;
    private final ETLLogger etlLogger;
    private final JobLogStream jobLogStream;

    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(
        summary = "Subir y procesa archivos excel",
        description = "Procesa un archivo excel con hojas Deudor y Acreedor y carga los datos en la base de datos",
        tags = {"ETL"},
        responses = {
            @ApiResponse(responseCode = "202", description = "Procesamiento iniciado"),
            @ApiResponse(responseCode = "400", description = "Archivo invalido"),
            @ApiResponse(responseCode = "401", description = "No Autorizado"),
        }
    )
    public ResponseEntity<Map<String, String>> uploadExcel(@RequestParam("file") MultipartFile file, Principal principal) {
        String jobId = UUID.randomUUID().toString();
        etlLogger.logInfo(jobId, "Iniciando proceso ETL - Archivo: " + file.getOriginalFilename()
                + " (" + file.getSize() / 1024 + " KB)");

        etlProcessorService.processExcelFile(file, principal.getName(), jobId);

        return ResponseEntity.accepted().body(Map.of(
                "message", "Archivo recibido. Procesamiento iniciado",
                "status", "PROCESSING",
                "jobId", jobId)
        );
    }

    @GetMapping("/progress/{jobId}")
    @Operation(
        summary = "Obtener progreso del trabajo ETL",
        description = "Obtiene el progreso del job mientras este en proceso de migración",
        tags = {"ETL"},
        parameters = {
            @Parameter(
                name = "jobId",
                description = "El jobId es requerido para mostrar y conocer el progreso de una migracion en proceso de ETL",
                example = "ajsdbdsfsdiws",
                required = true
            )
        },
        responses = {
            @ApiResponse(responseCode = "200", description = "Mostrando progreso del ETL"),
            @ApiResponse(responseCode = "400", description = "Proceso de ETL no existe para mostrar"),
            @ApiResponse(responseCode = "401", description = "Error de credenciales invalidas"),
        }
    )
    public ResponseEntity<ETLProgressDTO> getProgress(@PathVariable String jobId) {
        log.info("Consultando progreso del job: {}", jobId);
        ETLProgressDTO progress = etlProcessorService.getJobProgress(jobId);
        return ResponseEntity.ok(progress);
    }

    @GetMapping(value = "/logs/{jobId}", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @Operation(
        summary = "Stream de logs en tiempo real",
        description = "Mantiene una conexión abierta para enviar logs en tiempo real del proceso ETL",
        tags = {"ETL"}
    )
    public SseEmitter streamLogs(@PathVariable String jobId) {
        return jobLogStream.subscribe(jobId);
    }

    @DeleteMapping("/cancel/{jobId}")
    @Operation(
        summary = "Cancelar trabajo ETL en progreso",
        description = "Cancelamos un proceso ETL mediando el jobId",
        tags = {"ETL"},
        parameters = {
            @Parameter(
                name = "jobId",
                description = "El jobId es requerido para mostrar y cancelar el progreso de una migracion en proceso de ETL",
                example = "ajsdbdsfsdiws",
                required = true
            )
        },
        responses = {
            @ApiResponse(responseCode = "200", description = "Cancelando progreso del ETL"),
            @ApiResponse(responseCode = "400", description = "Proceso de ETL no existe para mostrar"),
            @ApiResponse(responseCode = "401", description = "Error de credenciales invalidas"),
        }
    )
    public ResponseEntity<Map<String, String>> cancelJob(@PathVariable String jobId) {
        log.info("Cancelando job: {}", jobId);
        boolean cancelled = etlProcessorService.cancelJob(jobId);

        Map<String, String> response = new HashMap<>();
        if(cancelled) {
            etlLogger.logWarning(jobId, "Proceso cancelado por el usuario");
            response.put("message", "Trabajo cancelado exitosamente");
            return ResponseEntity.ok(response);
        } else {
            response.put("message", "No se pudo cancelar el trabajo o no existe");
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(response);
        }
    }
}
