package com.billing.simple.billsoft.repositories;

import com.billing.simple.billsoft.entities.PurchaseOrderItem;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface PurchaseOrderItemRepository extends JpaRepository<PurchaseOrderItem, Long> {

    List<PurchaseOrderItem> findByPurchaseOrderId(Long purchaseOrderId);

    @org.springframework.data.jpa.repository.Query("SELECT poi FROM PurchaseOrderItem poi JOIN FETCH poi.purchaseOrder po WHERE poi.productId = :productId")
    List<PurchaseOrderItem> findByProductIdWithPurchaseOrder(@org.springframework.data.repository.query.Param("productId") Long productId);

    boolean existsByProductId(Long productId);

    @org.springframework.data.jpa.repository.Query("SELECT COUNT(poi) > 0 FROM PurchaseOrderItem poi JOIN poi.purchaseOrder po " +
            "WHERE poi.productId = :productId AND po.status IN (" +
            "com.billing.simple.billsoft.entities.PurchaseOrderStatus.DRAFT, " +
            "com.billing.simple.billsoft.entities.PurchaseOrderStatus.ISSUED, " +
            "com.billing.simple.billsoft.entities.PurchaseOrderStatus.PARTIALLY_RECEIVED)")
    boolean existsOpenPurchaseOrderForProduct(@org.springframework.data.repository.query.Param("productId") Long productId);
}
