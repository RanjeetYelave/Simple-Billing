package com.billing.simple.billsoft.repo;

import com.billing.simple.billsoft.entities.PlannerTransaction;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

@Repository
public interface PlannerTransactionRepository extends JpaRepository<PlannerTransaction, Long> {
    List<PlannerTransaction> findByFirmIdOrderByTransactionDateDescIdDesc(Long firmId);
    List<PlannerTransaction> findByFirmIdAndTransactionDateBetweenOrderByTransactionDateDescIdDesc(Long firmId, LocalDate from, LocalDate to);
    List<PlannerTransaction> findByFirmIdAndAccountIdOrderByTransactionDateDescIdDesc(Long firmId, Long accountId);
    Optional<PlannerTransaction> findByIdAndFirmId(Long id, Long firmId);
    Optional<PlannerTransaction> findByFirmIdAndRecurringRuleIdAndScheduledDate(Long firmId, Long recurringRuleId, LocalDate scheduledDate);
    boolean existsByFirmIdAndRecurringRuleIdAndScheduledDate(Long firmId, Long recurringRuleId, LocalDate scheduledDate);
    void deleteByIdAndFirmId(Long id, Long firmId);

    @Query("SELECT t FROM PlannerTransaction t WHERE t.firmId = :firmId AND (t.accountId = :accountId OR t.transferAccountId = :accountId) ORDER BY t.transactionDate ASC, t.id ASC")
    List<PlannerTransaction> findAllForAccount(@Param("firmId") Long firmId, @Param("accountId") Long accountId);
}
