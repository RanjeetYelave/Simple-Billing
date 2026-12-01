package com.billing.simple.billsoft.entities;

import jakarta.persistence.*;
import java.time.LocalDateTime;

/**
 * Lightweight Unit of Work (UoW) activity ledger recording completed logical business operations.
 * Each logical business action (e.g., finalizing an invoice, receiving a purchase order,
 * recording a payment, manual stock adjustment) produces at most one UowEvent.
 */
@Entity
@Table(name = "uow_events", indexes = {
    @Index(name = "idx_uow_firm_occurred", columnList = "firm_id, occurred_at"),
    @Index(name = "idx_uow_occurred", columnList = "occurred_at"),
    @Index(name = "idx_uow_op_occurred", columnList = "operation_type, occurred_at")
})
public class UowEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "idempotency_key", nullable = false, unique = true, length = 160)
    private String idempotencyKey;

    @Column(name = "firm_id")
    private Long firmId;

    @Column(name = "employee_id")
    private Long employeeId;

    @Column(name = "operation_type", nullable = false, length = 60)
    private String operationType;

    @Column(name = "entity_type", length = 60)
    private String entityType;

    @Column(name = "entity_id", length = 80)
    private String entityId;

    @Column(name = "correlation_id", length = 80)
    private String correlationId;

    @Column(name = "source_mode", nullable = false, length = 20)
    private String sourceMode = "TRACKED";

    @Column(name = "occurred_at", nullable = false)
    private LocalDateTime occurredAt;

    public UowEvent() {
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getIdempotencyKey() { return idempotencyKey; }
    public void setIdempotencyKey(String idempotencyKey) { this.idempotencyKey = idempotencyKey; }

    public Long getFirmId() { return firmId; }
    public void setFirmId(Long firmId) { this.firmId = firmId; }

    public Long getEmployeeId() { return employeeId; }
    public void setEmployeeId(Long employeeId) { this.employeeId = employeeId; }

    public String getOperationType() { return operationType; }
    public void setOperationType(String operationType) { this.operationType = operationType; }

    public String getEntityType() { return entityType; }
    public void setEntityType(String entityType) { this.entityType = entityType; }

    public String getEntityId() { return entityId; }
    public void setEntityId(String entityId) { this.entityId = entityId; }

    public String getCorrelationId() { return correlationId; }
    public void setCorrelationId(String correlationId) { this.correlationId = correlationId; }

    public String getSourceMode() { return sourceMode; }
    public void setSourceMode(String sourceMode) { this.sourceMode = sourceMode; }

    public LocalDateTime getOccurredAt() { return occurredAt; }
    public void setOccurredAt(LocalDateTime occurredAt) { this.occurredAt = occurredAt; }
}
