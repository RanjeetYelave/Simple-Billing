package com.billing.simple.billsoft.repo;

import com.billing.simple.billsoft.entities.UowEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;

@Repository
public interface UowEventRepository extends JpaRepository<UowEvent, Long> {

    boolean existsByIdempotencyKey(String idempotencyKey);

    @Query("SELECT COUNT(u) FROM UowEvent u WHERE (:firmId IS NULL OR u.firmId = :firmId) AND u.occurredAt >= :start AND u.occurredAt < :end")
    long countInPeriod(@Param("firmId") Long firmId, @Param("start") LocalDateTime start, @Param("end") LocalDateTime end);

    @Query("SELECT COUNT(u) FROM UowEvent u WHERE (:firmId IS NULL OR u.firmId = :firmId)")
    long countAllForFirm(@Param("firmId") Long firmId);

    @Query("SELECT u.operationType, COUNT(u) FROM UowEvent u WHERE (:firmId IS NULL OR u.firmId = :firmId) AND (:start IS NULL OR u.occurredAt >= :start) AND (:end IS NULL OR u.occurredAt < :end) GROUP BY u.operationType")
    List<Object[]> countByOperationType(@Param("firmId") Long firmId, @Param("start") LocalDateTime start, @Param("end") LocalDateTime end);

    @Query("SELECT u.firmId, COUNT(u) FROM UowEvent u WHERE (:start IS NULL OR u.occurredAt >= :start) AND (:end IS NULL OR u.occurredAt < :end) GROUP BY u.firmId")
    List<Object[]> countByFirm(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end);

    @Query("SELECT u.employeeId, COUNT(u) FROM UowEvent u WHERE u.employeeId IS NOT NULL AND (:firmId IS NULL OR u.firmId = :firmId) AND (:start IS NULL OR u.occurredAt >= :start) AND (:end IS NULL OR u.occurredAt < :end) GROUP BY u.employeeId")
    List<Object[]> countByEmployee(@Param("firmId") Long firmId, @Param("start") LocalDateTime start, @Param("end") LocalDateTime end);

    @Query("SELECT FUNCTION('FORMATDATETIME', u.occurredAt, 'yyyy-MM-dd'), COUNT(u) FROM UowEvent u WHERE (:firmId IS NULL OR u.firmId = :firmId) AND u.occurredAt >= :start AND u.occurredAt < :end GROUP BY FUNCTION('FORMATDATETIME', u.occurredAt, 'yyyy-MM-dd') ORDER BY FUNCTION('FORMATDATETIME', u.occurredAt, 'yyyy-MM-dd')")
    List<Object[]> countDailyTrend(@Param("firmId") Long firmId, @Param("start") LocalDateTime start, @Param("end") LocalDateTime end);
}
