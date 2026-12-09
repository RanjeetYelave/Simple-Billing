package com.billing.simple.billsoft.repo;

import com.billing.simple.billsoft.entities.PlannerAccountValuation;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface PlannerAccountValuationRepository extends JpaRepository<PlannerAccountValuation, Long> {
    List<PlannerAccountValuation> findByFirmIdAndAccountIdOrderByValuationDateDescIdDesc(Long firmId, Long accountId);
    List<PlannerAccountValuation> findByFirmIdOrderByValuationDateDescIdDesc(Long firmId);
    Optional<PlannerAccountValuation> findFirstByFirmIdAndAccountIdOrderByValuationDateDescIdDesc(Long firmId, Long accountId);
    Optional<PlannerAccountValuation> findByIdAndFirmId(Long id, Long firmId);
}
