package com.billing.simple.billsoft.repo;

import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import com.billing.simple.billsoft.entities.StockMovement;

@Repository
public interface StockMovementRepository extends JpaRepository<StockMovement, Long> {

       List<StockMovement> findByFirmIdOrderByCreatedAtDesc(Long firmId);

       List<StockMovement> findByProductIdAndFirmIdOrderByCreatedAtDesc(Long productId, Long firmId);

       List<StockMovement> findByProductIdOrderByCreatedAtDesc(Long productId);

       Page<StockMovement> findByFirmId(Long firmId, Pageable pageable);

       Page<StockMovement> findByProductIdAndFirmId(Long productId, Long firmId, Pageable pageable);

       Page<StockMovement> findByProductId(Long productId, Pageable pageable);

       Optional<StockMovement> findByIdAndFirmId(Long id, Long firmId);

       boolean existsByIdAndFirmId(Long id, Long firmId);

    boolean existsByProductId(Long productId);

       void deleteByIdAndFirmId(Long id, Long firmId);

       long countByFirmId(Long firmId);

       @org.springframework.data.jpa.repository.Query("SELECT COUNT(sm) FROM StockMovement sm WHERE sm.firmId = :firmId AND sm.createdAt > :since")
       long countCreatedSince(@org.springframework.data.repository.query.Param("firmId") Long firmId,
                     @org.springframework.data.repository.query.Param("since") java.time.LocalDateTime since);

       List<StockMovement> findByReferenceTypeAndReferenceId(String referenceType, String referenceId);

       @org.springframework.data.jpa.repository.Query("SELECT sm.productId, SUM(sm.quantityChange) FROM StockMovement sm "
                     +
                     "WHERE sm.firmId = :firmId AND sm.referenceType = 'INVOICE' " +
                     "AND (sm.referenceId = :invoiceNumber OR sm.referenceId = :invoiceIdStr) " +
                     "GROUP BY sm.productId")
       List<Object[]> sumQuantityChangeByProductIdForInvoice(
                     @org.springframework.data.repository.query.Param("firmId") Long firmId,
                     @org.springframework.data.repository.query.Param("invoiceNumber") String invoiceNumber,
                     @org.springframework.data.repository.query.Param("invoiceIdStr") String invoiceIdStr);
}
