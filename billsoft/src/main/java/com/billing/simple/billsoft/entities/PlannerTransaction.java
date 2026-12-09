package com.billing.simple.billsoft.entities;

import jakarta.persistence.*;
import lombok.*;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@Entity
@Table(name = "planner_transactions", uniqueConstraints = {
    @UniqueConstraint(name = "uk_planner_txn_firm_rule_sched", columnNames = {"firmId", "recurringRuleId", "scheduledDate"})
}, indexes = {
    @Index(name = "idx_planner_txn_firm_date", columnList = "firmId, transactionDate DESC, id DESC"),
    @Index(name = "idx_planner_txn_firm_acct", columnList = "firmId, accountId"),
    @Index(name = "idx_planner_txn_firm_transfer", columnList = "firmId, transferAccountId")
})
public class PlannerTransaction {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long firmId;

    @Column(nullable = false, length = 20)
    private String type; // INCOME, EXPENSE, TRANSFER

    @Column(nullable = false, length = 200)
    private String title;

    @Column(nullable = false, precision = 15, scale = 2)
    private BigDecimal amount;

    @Column(length = 100)
    private String category;

    @Column(nullable = false)
    private LocalDate transactionDate;

    @Column(nullable = false)
    private Long accountId; // Receiving for INCOME; Spending for EXPENSE; Source for TRANSFER

    private Long transferAccountId; // Destination for TRANSFER

    private Long recurringRuleId;

    private LocalDate scheduledDate;

    @Column(length = 1000)
    private String notes;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    @PrePersist
    public void prePersist() {
        LocalDateTime now = LocalDateTime.now();
        if (createdAt == null) createdAt = now;
        if (updatedAt == null) updatedAt = now;
        if (transactionDate == null) transactionDate = LocalDate.now();
        if (amount != null) amount = amount.setScale(2, RoundingMode.HALF_UP);
    }

    @PreUpdate
    public void preUpdate() {
        updatedAt = LocalDateTime.now();
        if (amount != null) amount = amount.setScale(2, RoundingMode.HALF_UP);
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getFirmId() { return firmId; }
    public void setFirmId(Long firmId) { this.firmId = firmId; }
    public String getType() { return type; }
    public void setType(String type) { this.type = type; }
    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }
    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal amount) { this.amount = amount; }
    public String getCategory() { return category; }
    public void setCategory(String category) { this.category = category; }
    public LocalDate getTransactionDate() { return transactionDate; }
    public void setTransactionDate(LocalDate transactionDate) { this.transactionDate = transactionDate; }
    public Long getAccountId() { return accountId; }
    public void setAccountId(Long accountId) { this.accountId = accountId; }
    public Long getTransferAccountId() { return transferAccountId; }
    public void setTransferAccountId(Long transferAccountId) { this.transferAccountId = transferAccountId; }
    public Long getRecurringRuleId() { return recurringRuleId; }
    public void setRecurringRuleId(Long recurringRuleId) { this.recurringRuleId = recurringRuleId; }
    public LocalDate getScheduledDate() { return scheduledDate; }
    public void setScheduledDate(LocalDate scheduledDate) { this.scheduledDate = scheduledDate; }
    public String getNotes() { return notes; }
    public void setNotes(String notes) { this.notes = notes; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
