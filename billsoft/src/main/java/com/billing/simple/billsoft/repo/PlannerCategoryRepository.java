package com.billing.simple.billsoft.repo;

import com.billing.simple.billsoft.entities.PlannerCategory;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface PlannerCategoryRepository extends JpaRepository<PlannerCategory, Long> {
    List<PlannerCategory> findByFirmIdAndTypeOrderByArchivedAscNameAsc(Long firmId, String type);
    List<PlannerCategory> findByFirmIdAndTypeAndArchivedFalseOrderByNameAsc(Long firmId, String type);
    List<PlannerCategory> findByFirmIdOrderByTypeAscArchivedAscNameAsc(Long firmId);
    Optional<PlannerCategory> findByIdAndFirmId(Long id, Long firmId);
    Optional<PlannerCategory> findFirstByFirmIdAndTypeAndNameIgnoreCase(Long firmId, String type, String name);
    Optional<PlannerCategory> findFirstByFirmIdAndNameIgnoreCase(Long firmId, String name);
    long countByFirmIdAndType(Long firmId, String type);
}
