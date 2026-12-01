package com.billing.simple.billsoft.service;

import com.billing.simple.billsoft.entities.AppConfig;
import com.billing.simple.billsoft.entities.UowEvent;
import com.billing.simple.billsoft.repo.AppConfigRepository;
import com.billing.simple.billsoft.repo.UowEventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Coordinates Unit of Work (UoW) event recording with composite-workflow deduplication,
 * transaction rollback safety, idempotency protection, and post-commit cache invalidation.
 *
 * One successfully completed logical business operation = one UoW.
 */
@Service
public class UowTrackingService {

    private static final Logger log = LoggerFactory.getLogger(UowTrackingService.class);
    public static final String TRACKING_START_CONFIG_KEY = "UOW_TRACKING_STARTED_AT";

    private final UowEventRepository uowEventRepository;
    private final AppConfigRepository appConfigRepository;
    private final CopyOnWriteArrayList<Consumer<Long>> cacheInvalidators = new CopyOnWriteArrayList<>();

    private volatile Clock clock = Clock.systemDefaultZone();
    private volatile LocalDateTime cachedTrackingStart;

    private static final class CompositeScope {
        final String rootOperation;
        final String correlationId;
        final Long firmId;
        final Long employeeId;
        boolean rootRecorded = false;

        CompositeScope(String rootOperation, String correlationId, Long firmId, Long employeeId) {
            this.rootOperation = rootOperation;
            this.correlationId = correlationId;
            this.firmId = firmId;
            this.employeeId = employeeId;
        }
    }

    private final ThreadLocal<Deque<CompositeScope>> scopeStack = ThreadLocal.withInitial(ArrayDeque::new);

    public UowTrackingService(UowEventRepository uowEventRepository, AppConfigRepository appConfigRepository) {
        this.uowEventRepository = uowEventRepository;
        this.appConfigRepository = appConfigRepository;
    }

    public void setClock(Clock clock) {
        this.clock = clock != null ? clock : Clock.systemDefaultZone();
    }

    public Clock getClock() {
        return this.clock;
    }

    public void clearCachedTrackingStartForTest() {
        this.cachedTrackingStart = null;
    }

    @jakarta.annotation.PostConstruct
    public void initTrackingStartOnBoot() {
        getOrInitTrackingStartDate();
    }

    public void registerCacheInvalidator(Consumer<Long> invalidator) {
        if (invalidator != null) {
            cacheInvalidators.add(invalidator);
        }
    }

    /**
     * Begins an outermost composite logical operation scope.
     * Nested calls inside the same thread will inherit this scope and will NOT create extra UoWs.
     */
    public String beginComposite(String rootOperation, Long firmId, Long employeeId) {
        Deque<CompositeScope> stack = scopeStack.get();
        String corrId = stack.isEmpty()
                ? UUID.randomUUID().toString()
                : stack.peek().correlationId;
        stack.push(new CompositeScope(rootOperation, corrId, firmId, employeeId));
        return corrId;
    }

    public void endComposite() {
        Deque<CompositeScope> stack = scopeStack.get();
        if (!stack.isEmpty()) {
            stack.pop();
        }
        if (stack.isEmpty()) {
            scopeStack.remove();
        }
    }

    /**
     * Records one UoW for a completed logical operation, respecting composite scopes,
     * transaction boundaries (rolled back if tx rolls back), and idempotency keys.
     */
    public boolean recordCompletedOperation(
            String operationType,
            Long firmId,
            Long employeeId,
            String entityType,
            String entityId,
            String explicitIdempotencyKey) {
        if (operationType == null || operationType.isBlank()) {
            return false;
        }

        Deque<CompositeScope> stack = scopeStack.get();
        String correlationId = null;
        if (!stack.isEmpty()) {
            CompositeScope outermost = stack.peekLast();
            correlationId = outermost.correlationId;
            // If we are inside a nested operation (stack.size() > 1) or outermost already recorded, skip!
            if (stack.size() > 1 && outermost.rootRecorded) {
                return false;
            }
            if (!outermost.rootOperation.equals(operationType) && outermost.rootRecorded) {
                return false;
            }
            if (outermost.rootRecorded) {
                return false;
            }
            if (firmId == null) firmId = outermost.firmId;
            if (employeeId == null) employeeId = outermost.employeeId;
            outermost.rootRecorded = true;
        }

        String idempKey = (explicitIdempotencyKey != null && !explicitIdempotencyKey.isBlank())
                ? explicitIdempotencyKey.trim()
                : buildDeterministicKey(operationType, firmId, entityType, entityId);

        if (uowEventRepository.existsByIdempotencyKey(idempKey)) {
            return false;
        }

        UowEvent ev = new UowEvent();
        ev.setIdempotencyKey(idempKey);
        ev.setFirmId(firmId);
        ev.setEmployeeId(employeeId);
        ev.setOperationType(operationType.trim().toUpperCase());
        ev.setEntityType(entityType);
        ev.setEntityId(entityId);
        ev.setCorrelationId(correlationId);
        ev.setSourceMode("TRACKED");
        ev.setOccurredAt(LocalDateTime.now(clock));

        try {
            uowEventRepository.save(ev);
        } catch (DataIntegrityViolationException dup) {
            return false;
        } catch (Exception ex) {
            log.warn("Failed saving UoW event for {}: {}", operationType, ex.getMessage());
            return false;
        }

        final Long invalidationFirmId = firmId;
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    notifyInvalidators(invalidationFirmId);
                }
            });
        } else {
            notifyInvalidators(invalidationFirmId);
        }
        return true;
    }

    private void notifyInvalidators(Long firmId) {
        for (Consumer<Long> invalidator : cacheInvalidators) {
            try {
                invalidator.accept(firmId);
            } catch (Exception ignored) {
            }
        }
    }

    private String buildDeterministicKey(String op, Long firmId, String entityType, String entityId) {
        if (entityId != null && !entityId.isBlank()) {
            return op + ":" + (firmId != null ? firmId : 0L) + ":" + (entityType != null ? entityType : "ENTITY") + ":" + entityId;
        }
        return op + ":" + (firmId != null ? firmId : 0L) + ":" + UUID.randomUUID();
    }

    /**
     * Returns (and initializes if needed) the timestamp from which live UoW tracking began.
     */
    public LocalDateTime getOrInitTrackingStartDate() {
        if (cachedTrackingStart != null) {
            return cachedTrackingStart;
        }
        try {
            AppConfig cfg = appConfigRepository.findById(TRACKING_START_CONFIG_KEY).orElse(null);
            if (cfg != null && cfg.getConfigValue() != null && !cfg.getConfigValue().isBlank()) {
                cachedTrackingStart = LocalDateTime.parse(cfg.getConfigValue().trim());
                return cachedTrackingStart;
            }
            LocalDateTime now = LocalDateTime.now(clock);
            AppConfig created = new AppConfig();
            created.setConfigKey(TRACKING_START_CONFIG_KEY);
            created.setConfigValue(now.toString());
            appConfigRepository.save(created);
            cachedTrackingStart = now;
            return now;
        } catch (Exception e) {
            return LocalDateTime.now(clock);
        }
    }
}
