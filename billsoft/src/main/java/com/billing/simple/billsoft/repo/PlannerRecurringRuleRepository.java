package com.billing.simple.billsoft.repo;

import com.billing.simple.billsoft.entities.PlannerRecurringRule;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

@Repository
public interface PlannerRecurringRuleRepository extends JpaRepository<PlannerRecurringRule, Long> {
    List<PlannerRecurringRule> findByFirmIdOrderByPausedAscNextRunDateAscIdDesc(Long firmId);
    List<PlannerRecurringRule> findByFirmIdAndPausedFalseAndNextRunDateLessThanEqual(Long firmId, LocalDate date);
    List<PlannerRecurringRule> findByPausedFalseAndNextRunDateLessThanEqual(LocalDate date);
    Optional<PlannerRecurringRule> findByIdAndFirmId(Long id, Long firmId);
    void deleteByIdAndFirmId(Long id, Long firmId);
}
