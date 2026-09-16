package com.safiraenergia.mercadospot.services.etl.impl;

import com.safiraenergia.mercadospot.dto.etl.ETLProgressDTO;
import com.safiraenergia.mercadospot.dto.etl.ETLResultDTO;
import com.safiraenergia.mercadospot.dto.factura.FacturaDTO;
import com.safiraenergia.mercadospot.enums.ETLStatus;
import com.safiraenergia.mercadospot.etl.extractor.DataExtractor;
import com.safiraenergia.mercadospot.etl.extractor.ExtractorFactory;
import com.safiraenergia.mercadospot.etl.loader.DataLoader;
import com.safiraenergia.mercadospot.etl.loader.LoadResult;
import com.safiraenergia.mercadospot.etl.transformer.DataTransformer;
import com.safiraenergia.mercadospot.exceptions.ETLException;
import com.safiraenergia.mercadospot.exceptions.JobCancelledException;
import com.safiraenergia.mercadospot.services.factura.IFacturaService;
import com.safiraenergia.mercadospot.utils.ETLLogger;
import com.safiraenergia.mercadospot.services.etl.IETLProcessorService;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * Implementación del servicio ETL
 * Aplicando Patrón Singleton, Patrón Observer y Principio de Responsabilidad Única (SRP)
*/
@Slf4j
@Service
public class ETLProcessorServiceImpl implements IETLProcessorService{
    
    private final ExtractorFactory extractorFactory;
    private final DataTransformer transformer;
    private final DataLoader loader;
    private final IFacturaService facturaService;
    private final ETLLogger etlLogger;

    @Value("${etl.batch.size:100}")
    private int batchSize;

    // Almacenamiento de trabajos en progreso
    private final Map<String, ETLProgressDTO> jobProgressMap = new ConcurrentHashMap<>();
    private final Map<String, CompletableFuture<ETLResultDTO>> jobFutureMap = new ConcurrentHashMap<>();
    private final Map<String, Boolean> jobCancellationFlags = new ConcurrentHashMap<>();

    @Autowired
    public ETLProcessorServiceImpl(ExtractorFactory extractorFactory, DataTransformer transformer, DataLoader loader, IFacturaService facturaService, ETLLogger etlLogger) {
        this.extractorFactory = extractorFactory;
        this.transformer = transformer;
        this.loader = loader;
        this.facturaService = facturaService;
        this.etlLogger = etlLogger;
    }
    
    @Override
    public CompletableFuture<ETLResultDTO> processExcelFile(MultipartFile file, String usuarioId, String jobId) {
        // Leer el contenido del archivo ANTES de iniciar el hilo asíncrono
        byte[] fileContent;
        String fileName = file.getOriginalFilename();
        String contentType = file.getContentType();
        
        try {
            fileContent = file.getBytes(); // Leer todo el contenido ahora
            etlLogger.logInfo(jobId, "Archivo leído exitosamente: " + fileName + " (" + fileContent.length + " bytes)");
        } catch (IOException e) {
            etlLogger.logError(jobId, "Error al leer el archivo", e);
            return CompletableFuture.completedFuture(createErrorResult(jobId, "Error al leer el archivo: " + e.getMessage()));
        }

        // inicializamos el progreso inmediatamente para que esté disponible el log
        initializeProgress(jobId, usuarioId, fileName);
        
        // Procesar asíncronamente con los bytes del archivo
        return processExcelFileAsync(jobId, fileContent, contentType, fileName, usuarioId);
    }

    @Async("etlTaskExecutor")
    public CompletableFuture<ETLResultDTO> processExcelFileAsync(String jobId, byte[] fileContent, String contentType, String fileName, String usuarioId) {
        ETLProgressDTO progress = initializeProgress(jobId, usuarioId, fileName);
        
        try {
            // 1. Validar archivo
            checkCancelled(jobId, progress);
            validateFile(fileContent, contentType, fileName);
            progress.setStatus(ETLStatus.VALIDATING);
            progress.setCurrentStep("Validando archivo...");
            
            // 2. Extraer datos
            checkCancelled(jobId, progress);
            progress.setStatus(ETLStatus.EXTRACTING);
            progress.setCurrentStep("Extrayendo datos del Excel...");
            
            DataExtractor extractor = extractorFactory.getExtractor(contentType);
            ByteArrayInputStream inputStream = new ByteArrayInputStream(fileContent);
            List<Map<String, Object>> rawData = extractor.extract(inputStream);
            progress.setRecordsExtracted(rawData.size());
            etlLogger.logInfo(jobId, "Extraídos " + rawData.size() + " registros del Excel");
            
            // 3. Transformar datos
            checkCancelled(jobId, progress);
            progress.setStatus(ETLStatus.TRANSFORMING);
            progress.setCurrentStep("Transformando datos...");
            List<FacturaDTO> facturas = transformer.transform(rawData, jobId);
            progress.setRecordsTransformed(facturas.size());
            etlLogger.logInfo(jobId, "Transformados " + facturas.size() + " registros a FacturaDTO");
            
            // 4. Validar datos transformados
            checkCancelled(jobId, progress);
            progress.setStatus(ETLStatus.VALIDATING);
            progress.setCurrentStep("Validando datos...");
            validateFacturas(facturas);
            
            // 5. Cargar datos en batches
            checkCancelled(jobId, progress);
            progress.setStatus(ETLStatus.LOADING);
            LoadResult result = loadInBatches(facturas, progress, jobId);
            
            // 6. Completar proceso
            ETLResultDTO finalResult = buildResult(jobId, progress, result);
            progress.setStatus(ETLStatus.COMPLETED);
            progress.setProgress(100);
            
            etlLogger.logSuccess(jobId, "ETL completado exitosamente", result.getInserted());
            log.info("ETL job {} completed successfully. Inserted: {}, Errors: {}", 
                     jobId, result.getInserted(), result.getErrors().size());
            
            return CompletableFuture.completedFuture(finalResult);
            
        } catch (JobCancelledException e) {
            log.info("ETL job {} cancelado por el usuario", jobId);
            progress.setStatus(ETLStatus.CANCELLED);
            progress.setErrorMessage("Cancelado por el usuario");
            jobProgressMap.put(jobId, progress);
            etlLogger.logWarning(jobId, "Job cancelado");
            return CompletableFuture.completedFuture(createCancelledResult(jobId));
        } catch (Exception e) {
            log.error("ETL job {} failed", jobId, e);
            etlLogger.logError(jobId, "ETL job failed", e);
            progress.setStatus(ETLStatus.FAILED);
            progress.setErrorMessage(e.getMessage());
            
            ETLResultDTO errorResult = createErrorResult(jobId, e.getMessage());
            
            return CompletableFuture.completedFuture(errorResult);
        } finally {
            jobCancellationFlags.remove(jobId);
        }
    }

    private void validateFile(byte[] fileContent, String contentType, String fileName) {
        if (fileContent == null || fileContent.length == 0) {
            throw new ETLException("File is empty");
        }
        
        if (contentType == null || (!contentType.equals("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet") 
                && !contentType.equals("application/vnd.ms-excel"))) {
            throw new ETLException("Invalid file type: " + contentType + ". Only Excel files are allowed");
        }
        
        if (fileContent.length > 100 * 1024 * 1024) { // 100 MB
            throw new ETLException("File size exceeds maximum allowed size (100 MB)");
        }
        
        log.info("File validated - Name: {}, Type: {}, Size: {} bytes", fileName, contentType, fileContent.length);
    }

    private ETLResultDTO createErrorResult(String jobId, String errorMessage) {
        return ETLResultDTO.builder()
            .jobId(jobId)
            .status(ETLStatus.FAILED)
            .errorMessage(errorMessage)
            .startTime(LocalDateTime.now())
            .endTime(LocalDateTime.now())
            .build();
    }

    @Override
    public ETLProgressDTO getJobProgress(String jobId) {
        return jobProgressMap.getOrDefault(jobId, 
            ETLProgressDTO.builder()
                .jobId(jobId)
                .status(ETLStatus.NOT_FOUND)
                .build());
    }
    
    @Override
    public boolean cancelJob(String jobId) {
        ETLProgressDTO progress = jobProgressMap.get(jobId);
        if (progress == null || progress.getStatus() == ETLStatus.COMPLETED || progress.getStatus() == ETLStatus.FAILED || progress.getStatus() == ETLStatus.CANCELLED) {
            return false; // si no hay nada se cancela
        }

        // marcamos la bandera
        jobCancellationFlags.put(jobId, true);
        progress.setStatus(ETLStatus.CANCELLED);
        progress.setErrorMessage("Job cancelado por el usuario");
        progress.setCurrentStep("Cancelado");
        jobProgressMap.put(jobId, progress);

        log.info("ETL job {} marcado para cancelación", jobId);
        etlLogger.logWarning(jobId, "Cancelación solicitada por el usuario");
        return true;
    }

    // helper
    private boolean isCancelled(String jobId) {
        return Boolean.TRUE.equals(jobCancellationFlags.get(jobId));
    }
    
    private void checkCancelled(String jobId, ETLProgressDTO progress) {
        if (Boolean.TRUE.equals(jobCancellationFlags.get(jobId))) {
            progress.setStatus(ETLStatus.CANCELLED);
            jobProgressMap.put(jobId, progress);
            throw new JobCancelledException("Job cancelado por el usuario");
        }
    }
    


    @Override
    public List<ETLResultDTO> getUserJobs(String usuarioId) {
        // Implementar lógica para obtener trabajos de la BD
        return List.of();
    }
    
    @Override
    public CompletableFuture<ETLResultDTO> reprocessFailed(String jobId, List<Long> failedFolios) {
        // Implementar reprocesamiento de facturas fallidas
        log.info("Reprocessing {} failed folios for job {}", failedFolios.size(), jobId);
        return CompletableFuture.completedFuture(null);
    }

    // Métodos de apoyo
    private ETLProgressDTO initializeProgress(String jobId, String usuarioId, String fileName) {
        ETLProgressDTO progress = ETLProgressDTO.builder()
            .jobId(jobId)
            .usuarioId(usuarioId)
            .fileName(fileName)
            .status(ETLStatus.STARTED)
            .progress(0)
            .currentStep("Iniciando proceso....")
            .recordsExtracted(0)
            .recordsTransformed(0)
            .recordsLoaded(0)
            .startTime(LocalDateTime.now())
            .build();
        
        jobProgressMap.put(jobId, progress);
        jobCancellationFlags.put(jobId, false);
        etlLogger.logInfo(jobId, "Progreso inicializado para Job: " + jobId);
        return progress;
    }
    
    private void validateFile(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new ETLException("File is empty");
        }
        
        String contentType = file.getContentType();
        if (contentType == null || (!contentType.equals("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet") 
                && !contentType.equals("application/vnd.ms-excel"))) {
            throw new ETLException("Invalid file type. Only Excel files are allowed");
        }
        
        if (file.getSize() > 100 * 1024 * 1024) { // 100 MB
            throw new ETLException("File size exceeds maximum allowed size (100 MB)");
        }
    }
    
    private void validateFacturas(List<FacturaDTO> facturas) {
        if (facturas == null || facturas.isEmpty()) {
            throw new ETLException("No valid data found in file");
        }

        // contamos facturas validas (con folio > 0)
        long validFacturas = facturas.stream()
            .filter(f -> f.getFolio() != null && f.getFolio() > 0)
            .count();

        if (validFacturas == 0) {
            throw new ETLException("No valid facturas found in file. Check that folio numbers are present.");
        }

        log.info("Found {} valid facturas out of {} total", validFacturas, facturas.size());

        // Validaciones adicionales de negocio
        Map<Long, Long> duplicateMap = facturas.stream()
            .filter(f -> f.getFolio() != null && f.getFolio() > 0)
            .collect(Collectors.groupingBy(FacturaDTO::getFolio, Collectors.counting()));
            
        // Validaciones adicionales de negocio
        long duplicateFolios = duplicateMap.values().stream().filter(count -> count > 1).count();

        if (duplicateFolios > 0) {
            log.warn("Found {} duplicate folios in file", duplicateFolios);
        }
    }
    
    private LoadResult loadInBatches(List<FacturaDTO> facturas, ETLProgressDTO progress, String jobId) {

        // filtramos facturas invalidas antes de cargar
        List<FacturaDTO> validFacturas = facturas.stream()
            .filter(f -> f.getFolio() != null && f.getFolio() > 0)
            .collect(Collectors.toList());
        
        if(validFacturas.isEmpty()){
            log.warn("No valid facturas to load after filtering");
            return new LoadResult(0, 0, facturas.size(), List.of("No valid facturas found"));
        }
        
        log.info("Loading {} valid facturas out of {} total", validFacturas.size(), facturas.size());
        return loadFacturasInChunks(validFacturas, progress, jobId);
    }

    private LoadResult loadFacturasInChunks(List<FacturaDTO> facturas, ETLProgressDTO progress, String jobId) {
        int total = facturas.size();
        int inserted = 0;
        int updated = 0;
        int skipped = 0;
        List<String> errors = new java.util.ArrayList<>();

        for (int i = 0; i < total; i += batchSize) {
            // 👇 CLAVE: verificar cancelación entre cada batch
            checkCancelled(jobId, progress);

            int end = Math.min(i + batchSize, total);
            List<FacturaDTO> batch = facturas.subList(i, end);

            try {
                LoadResult partial = loader.load(batch);
                inserted += partial.getInserted();
                updated  += partial.getUpdated();
                skipped  += partial.getSkipped();
                errors.addAll(partial.getErrors());
            } catch (Exception e) {
                log.error("Error en batch {}-{}", i, end, e);
                errors.add("Batch " + i + "-" + end + ": " + e.getMessage());
            }

            // Actualizamos progreso
            int processed = end;
            progress.setRecordsLoaded(processed);
            progress.setProgress((int) ((processed * 100.0) / total));
            progress.setCurrentStep("Cargando datos... " + processed + "/" + total);
            jobProgressMap.put(jobId, progress);
        }

        return new LoadResult(inserted, updated, skipped, errors);
    }
    
    private ETLResultDTO buildResult(String jobId, ETLProgressDTO progress, LoadResult result) {
        return ETLResultDTO.builder()
            .jobId(jobId)
            .status(progress.getStatus())
            .fileName(progress.getFileName())
            .totalRecordsExtracted(progress.getRecordsExtracted())
            .totalRecordsTransformed(progress.getRecordsTransformed())
            .totalRecordsLoaded(result.getInserted())
            .totalRecordsUpdated(result.getUpdated())
            .totalRecordsSkipped(result.getSkipped())
            .totalErrors(result.getErrors().size())
            .errors(result.getErrors())
            .startTime(progress.getStartTime())
            .endTime(LocalDateTime.now())
            .build();
    }

    private ETLResultDTO createCancelledResult(String jobId) {
        return ETLResultDTO.builder()
            .jobId(jobId)
            .status(ETLStatus.CANCELLED)
            .errorMessage("Cancelado por el usuario")
            .startTime(LocalDateTime.now())
            .endTime(LocalDateTime.now())
            .build();
    }
}
