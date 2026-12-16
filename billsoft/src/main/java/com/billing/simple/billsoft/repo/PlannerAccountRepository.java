package com.billing.simple.billsoft.repo;

import com.billing.simple.billsoft.entities.PlannerAccount;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface PlannerAccountRepository extends JpaRepository<PlannerAccount, Long> {
    List<PlannerAccount> findByFirmIdOrderByArchivedAscIdAsc(Long firmId);
    List<PlannerAccount> findByFirmIdAndArchivedFalseOrderByIdAsc(Long firmId);
    Optional<PlannerAccount> findByIdAndFirmId(Long id, Long firmId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT a FROM PlannerAccount a WHERE a.id = :id AND a.firmId = :firmId")
    Optional<PlannerAccount> findByIdAndFirmIdForUpdate(@Param("id") Long id, @Param("firmId") Long firmId);

    Optional<PlannerAccount> findFirstByFirmIdAndNameIgnoreCase(Long firmId, String name);
    boolean existsByIdAndFirmId(Long id, Long firmId);
    long countByFirmId(Long firmId);
}
