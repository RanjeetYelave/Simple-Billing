package com.billing.simple.billsoft.entities;

import jakarta.persistence.*;
import lombok.*;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@Entity
@Table(name = "planner_accounts", indexes = {
    @Index(name = "idx_planner_accounts_firm", columnList = "firmId, archived, id")
})
public class PlannerAccount {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long firmId;

    @Column(nullable = false, length = 120)
    private String name;

    @Column(nullable = false, length = 30)
    private String accountType; // BANK, CASH, INVESTMENT, SIP_MF, FD_RD, CRYPTO, CUSTOM

    @Column(nullable = false, precision = 15, scale = 2)
    private BigDecimal openingBalance;

    @Column(nullable = false, precision = 15, scale = 2)
    private BigDecimal calculatedBalance;

    @Column(length = 500)
    private String description;

    @Column(nullable = false)
    private boolean archived = false;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    @PrePersist
    public void prePersist() {
        LocalDateTime now = LocalDateTime.now();
        if (createdAt == null) createdAt = now;
        if (updatedAt == null) updatedAt = now;
        if (openingBalance == null) openingBalance = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        else openingBalance = openingBalance.setScale(2, RoundingMode.HALF_UP);
        if (calculatedBalance == null) calculatedBalance = openingBalance;
        else calculatedBalance = calculatedBalance.setScale(2, RoundingMode.HALF_UP);
        if (accountType == null || accountType.isBlank()) accountType = "BANK";
    }

    @PreUpdate
    public void preUpdate() {
        updatedAt = LocalDateTime.now();
        if (openingBalance != null) openingBalance = openingBalance.setScale(2, RoundingMode.HALF_UP);
        if (calculatedBalance != null) calculatedBalance = calculatedBalance.setScale(2, RoundingMode.HALF_UP);
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getFirmId() { return firmId; }
    public void setFirmId(Long firmId) { this.firmId = firmId; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getAccountType() { return accountType; }
    public void setAccountType(String accountType) { this.accountType = accountType; }
    public BigDecimal getOpeningBalance() { return openingBalance; }
    public void setOpeningBalance(BigDecimal openingBalance) { this.openingBalance = openingBalance; }
    public BigDecimal getCalculatedBalance() { return calculatedBalance; }
    public void setCalculatedBalance(BigDecimal calculatedBalance) { this.calculatedBalance = calculatedBalance; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public boolean isArchived() { return archived; }
    public void setArchived(boolean archived) { this.archived = archived; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
