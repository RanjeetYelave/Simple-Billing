package com.billing.simple.billsoft.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.*;

import com.billing.simple.billsoft.dtos.SmartDiscoveryResponse;
import com.billing.simple.billsoft.entities.InvoiceStatus;
import org.springframework.data.domain.PageRequest;

import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.billing.simple.billsoft.dtos.PageResponse;
import com.billing.simple.billsoft.entities.Product;
import com.billing.simple.billsoft.entities.StockMovement;
import com.billing.simple.billsoft.entities.NotificationStatus;
import com.billing.simple.billsoft.repo.ProductRepository;
import com.billing.simple.billsoft.repo.StockMovementRepository;
import com.billing.simple.billsoft.repo.InvoiceItemRepository;
import com.billing.simple.billsoft.repo.SalesReturnItemRepository;
import com.billing.simple.billsoft.repositories.PartyRepository;
import com.billing.simple.billsoft.dtos.ProductBulkUpdateItemDto;
import com.billing.simple.billsoft.dtos.ProductBulkUpdateResponseDto;
import com.billing.simple.billsoft.entities.AppConfig;
import java.nio.charset.StandardCharsets;
import com.billing.simple.billsoft.dtos.ProductBulkRowDto;
import com.billing.simple.billsoft.dtos.ProductImportResponseDto;
import com.billing.simple.billsoft.exception.InsufficientStockException;
import com.billing.simple.billsoft.repo.AppConfigRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

@Service
public class ProductService {

	private final ProductRepository repo;
	private final StockMovementRepository stockMovementRepo;
	private final InvoiceItemRepository invoiceItemRepo;
	private final SalesReturnItemRepository salesReturnItemRepo;
	private final PartyRepository partyRepo;
	private final AppConfigRepository appConfigRepo;

	@org.springframework.beans.factory.annotation.Autowired(required = false)
	@org.springframework.context.annotation.Lazy
	private NotificationService notificationService;

	@org.springframework.beans.factory.annotation.Autowired(required = false)
	private UowTrackingService uowTrackingService;

	@org.springframework.beans.factory.annotation.Autowired(required = false)
	private com.billing.simple.billsoft.repositories.PurchaseOrderItemRepository purchaseOrderItemRepo;

	@org.springframework.beans.factory.annotation.Autowired(required = false)
	private com.billing.simple.billsoft.repositories.PurchaseOrderRepository purchaseOrderRepo;

	@org.springframework.beans.factory.annotation.Autowired(required = false)
	private com.billing.simple.billsoft.repositories.PurchaseOrderReceiptItemRepository purchaseOrderReceiptItemRepo;

	@org.springframework.beans.factory.annotation.Autowired(required = false)
	private com.billing.simple.billsoft.activity.ActivityRecorderService activityRecorder;

	@jakarta.persistence.PersistenceContext
	private jakarta.persistence.EntityManager entityManager;

	public ProductService(ProductRepository repo, StockMovementRepository stockMovementRepo,
			InvoiceItemRepository invoiceItemRepo, SalesReturnItemRepository salesReturnItemRepo,
			PartyRepository partyRepo,
			@org.springframework.beans.factory.annotation.Autowired(required = false) AppConfigRepository appConfigRepo) {
		this.repo = repo;
		this.stockMovementRepo = stockMovementRepo;
		this.invoiceItemRepo = invoiceItemRepo;
		this.salesReturnItemRepo = salesReturnItemRepo;
		this.partyRepo = partyRepo;
		this.appConfigRepo = appConfigRepo;
	}

	public boolean isAllowNegativeStock(Long firmId) {
		if (appConfigRepo == null)
			return false;
		Long targetFirmId = resolveFirmId(firmId);
		String configKey = "INVENTORY_ALLOW_NEGATIVE_STOCK_" + (targetFirmId != null ? targetFirmId : 1L);
		return appConfigRepo.findById(configKey)
				.map(AppConfig::getConfigValue)
				.map(v -> "true".equalsIgnoreCase(v.trim()) || "1".equals(v.trim()))
				.orElse(false);
	}

	@PostConstruct
	public void sanitizeNegativeStock() {
		try {
			List<Product> all = repo.findAll();
			for (Product p : all) {
				boolean changed = false;
				if (p.getInInventory() == null) {
					p.setInInventory(true);
					changed = true;
				}
				if (changed) {
					repo.save(p);
				}
			}
		} catch (Exception ignored) {
		}
	}

	private Long resolveFirmId(Long explicitFirmId) {
		Long target = explicitFirmId != null ? explicitFirmId : com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
		return target;
	}

	private Long validateAndResolveFirmId(Long requestedFirmId) {
		Long authoritative = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
		if (authoritative != null && requestedFirmId != null && !authoritative.equals(requestedFirmId)) {
			throw new com.billing.simple.billsoft.security.TenantSecurityException("Cross-firm access prohibited");
		}
		return authoritative != null ? authoritative : requestedFirmId;
	}

	private List<Long> parseFavoriteIds(String raw) {
		if (raw == null || raw.isBlank()) return new ArrayList<>();
		List<Long> result = new ArrayList<>();
		String[] parts = raw.split("[,;\\s]+");
		for (String p : parts) {
			if (p.isBlank()) continue;
			try {
				long id = Long.parseLong(p.trim());
				if (id > 0 && !result.contains(id)) result.add(id);
			} catch (NumberFormatException ignored) {}
		}
		return result;
	}

	private String serializeFavoriteIds(List<Long> ids) {
		if (ids == null || ids.isEmpty()) return "";
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < ids.size(); i++) {
			if (i > 0) sb.append(",");
			sb.append(ids.get(i));
		}
		return sb.toString();
	}

	public List<Long> getFavorites(Long requestedFirmId) {
		Long fid = validateAndResolveFirmId(requestedFirmId);
		if (fid == null || appConfigRepo == null) return Collections.emptyList();
		String key = "QUICK_ADD_FAVORITES_" + fid;
		return appConfigRepo.findById(key)
				.map(AppConfig::getConfigValue)
				.map(this::parseFavoriteIds)
				.orElse(Collections.emptyList());
	}

	@Transactional
	public List<Long> toggleFavorite(Long productId, Long requestedFirmId) {
		Long fid = validateAndResolveFirmId(requestedFirmId);
		if (fid == null || productId == null || appConfigRepo == null) return Collections.emptyList();

		if (!repo.existsByIdAndFirmId(productId, fid)) {
			throw new com.billing.simple.billsoft.security.TenantSecurityException("Product does not belong to active firm");
		}

		String key = "QUICK_ADD_FAVORITES_" + fid;
		List<Long> current = new ArrayList<>(getFavorites(fid));
		if (current.contains(productId)) {
			current.remove(productId);
		} else {
			current.add(productId);
		}
		String serialized = serializeFavoriteIds(current);
		appConfigRepo.save(new AppConfig(key, serialized));
		return current;
	}

	@Transactional
	public List<Long> updateFavorites(List<Long> favoriteIds, Long requestedFirmId) {
		Long fid = validateAndResolveFirmId(requestedFirmId);
		if (fid == null || appConfigRepo == null) return Collections.emptyList();

		List<Long> valid = new ArrayList<>();
		if (favoriteIds != null) {
			for (Long pid : favoriteIds) {
				if (pid != null && repo.existsByIdAndFirmId(pid, fid) && !valid.contains(pid)) {
					valid.add(pid);
				}
			}
		}
		String key = "QUICK_ADD_FAVORITES_" + fid;
		String serialized = serializeFavoriteIds(valid);
		appConfigRepo.save(new AppConfig(key, serialized));
		return valid;
	}

	public SmartDiscoveryResponse getSmartDiscovery(Long requestedFirmId, Integer periodDays) {
		Long fid = validateAndResolveFirmId(requestedFirmId);
		int days = (periodDays != null && periodDays > 0) ? periodDays : 90;
		LocalDateTime since = LocalDateTime.now().minusDays(days);

		List<InvoiceStatus> activeStatuses = List.of(
				InvoiceStatus.PAID,
				InvoiceStatus.UNPAID,
				InvoiceStatus.FINAL,
				InvoiceStatus.SENT,
				InvoiceStatus.OVERDUE
		);

		Pageable topLimit = PageRequest.of(0, 100);
		List<Object[]> freqRows = (fid != null)
				? invoiceItemRepo.findFrequentlyUsedProductIdsByFirmId(fid, activeStatuses, since, topLimit)
				: invoiceItemRepo.findFrequentlyUsedProductIdsAll(activeStatuses, since, topLimit);

		List<SmartDiscoveryResponse.ProductUsageStat> freqStats = new ArrayList<>();
		if (freqRows != null) {
			for (Object[] row : freqRows) {
				if (row == null || row.length < 2 || row[0] == null) continue;
				Long pId = ((Number) row[0]).longValue();
				Long count = row[1] != null ? ((Number) row[1]).longValue() : 0L;
				LocalDateTime lastDate = (row.length > 2 && row[2] instanceof LocalDateTime) ? (LocalDateTime) row[2] : null;
				freqStats.add(new SmartDiscoveryResponse.ProductUsageStat(pId, count, lastDate));
			}
		}

		List<Object[]> recentRows = (fid != null)
				? invoiceItemRepo.findRecentlyUsedProductIdsByFirmId(fid, activeStatuses, topLimit)
				: invoiceItemRepo.findRecentlyUsedProductIdsAll(activeStatuses, topLimit);

		List<SmartDiscoveryResponse.ProductUsageStat> recentStats = new ArrayList<>();
		if (recentRows != null) {
			for (Object[] row : recentRows) {
				if (row == null || row.length < 2 || row[0] == null) continue;
				Long pId = ((Number) row[0]).longValue();
				LocalDateTime lastDate = (row[1] instanceof LocalDateTime) ? (LocalDateTime) row[1] : null;
				recentStats.add(new SmartDiscoveryResponse.ProductUsageStat(pId, 1L, lastDate));
			}
		}

		List<Long> favorites = getFavorites(fid);

		SmartDiscoveryResponse response = new SmartDiscoveryResponse();
		response.setFirmId(fid);
		response.setPeriodDays(days);
		response.setFrequentlyUsed(freqStats);
		response.setRecentlyUsed(recentStats);
		response.setFavorites(favorites);
		return response;
	}

	@Transactional
	public Product create(Product product) {
		Long authoritativeFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
		if (authoritativeFirmId != null && product.getFirmId() != null
				&& !authoritativeFirmId.equals(product.getFirmId())) {
			throw new com.billing.simple.billsoft.security.TenantSecurityException(
					"Cross-firm product creation prohibited");
		}
		Long targetFirmId = authoritativeFirmId != null ? authoritativeFirmId : product.getFirmId();
		if (targetFirmId != null) {
			product.setFirmId(targetFirmId);
		}
		if (product.getInInventory() == null) {
			product.setInInventory(true);
		}
		if (product.getStockQuantity() == null || product.getStockQuantity().compareTo(BigDecimal.ZERO) < 0) {
			product.setStockQuantity(BigDecimal.ZERO);
		}
		if (product.getMinStockLevel() == null || product.getMinStockLevel().compareTo(BigDecimal.ZERO) < 0) {
			product.setMinStockLevel(new BigDecimal("5.000"));
		}
		if (product.getItemType() == null || product.getItemType().trim().isEmpty()) {
			product.setItemType("GOODS");
		}
		if (product.getUnit() == null || product.getUnit().trim().isEmpty()) {
			product.setUnit("pcs");
		}
		if (product.getHsnCode() != null) {
			product.setHsnCode(product.getHsnCode().trim().isEmpty() ? null : product.getHsnCode().trim());
		}

		Product saved = repo.save(product);

		// Record initial opening stock ledger if > 0
		if (saved.getStockQuantity() != null && saved.getStockQuantity().compareTo(BigDecimal.ZERO) > 0
				&& !"SERVICE".equalsIgnoreCase(saved.getItemType())) {
			StockMovement movement = StockMovement.builder()
					.productId(saved.getId())
					.productName(saved.getName())
					.firmId(saved.getFirmId())
					.movementType("INITIAL_STOCK")
					.quantityChange(saved.getStockQuantity())
					.previousStock(BigDecimal.ZERO)
					.newStock(saved.getStockQuantity())
					.referenceType("MANUAL")
					.referenceId("OPENING_BALANCE")
					.note("Initial opening stock recorded on creation")
					.createdAt(LocalDateTime.now())
					.build();
			stockMovementRepo.save(movement);
		}

		return saved;
	}

	@Transactional(rollbackFor = Exception.class)
	public List<Product> createBulk(List<com.billing.simple.billsoft.dtos.ProductBulkRowDto> rows, Long clientFirmId) {
		Long authoritativeFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
		if (authoritativeFirmId != null && clientFirmId != null && !authoritativeFirmId.equals(clientFirmId)) {
			throw new com.billing.simple.billsoft.security.TenantSecurityException(
					"Cross-firm bulk product creation prohibited");
		}
		Long targetFirmId = authoritativeFirmId != null ? authoritativeFirmId : clientFirmId;
		if (targetFirmId == null) {
			throw new com.billing.simple.billsoft.security.TenantSecurityException(
					"Active firm context is required for bulk product creation");
		}

		if (rows == null || rows.isEmpty()) {
			throw new IllegalArgumentException("Bulk product batch cannot be empty");
		}

		// Track intra-batch duplicates
		Set<String> batchSkus = new HashSet<>();
		Set<String> batchBarcodes = new HashSet<>();
		List<Product> productsToSave = new ArrayList<>();
		List<BigDecimal> initialStocks = new ArrayList<>();

		for (int i = 0; i < rows.size(); i++) {
			com.billing.simple.billsoft.dtos.ProductBulkRowDto row = rows.get(i);
			int rowNum = row.getRowNumber() != null ? row.getRowNumber() : (i + 1);

			if (row.getName() == null || row.getName().trim().isEmpty()) {
				throw new IllegalArgumentException("Row " + rowNum + ": Product name is required");
			}
			String name = row.getName().trim();

			String sku = row.getSku() != null && !row.getSku().trim().isEmpty() ? row.getSku().trim() : null;
			if (sku != null) {
				String skuLower = sku.toLowerCase();
				if (batchSkus.contains(skuLower)) {
					throw new IllegalArgumentException("Row " + rowNum + ": Duplicate SKU in batch: '" + sku + "'");
				}
				batchSkus.add(skuLower);
				if (repo.existsByFirmIdAndSku(targetFirmId, sku)) {
					throw new IllegalArgumentException(
							"Row " + rowNum + ": Product with SKU '" + sku + "' already exists for this firm");
				}
			}

			String barcode = row.getBarcode() != null && !row.getBarcode().trim().isEmpty() ? row.getBarcode().trim()
					: null;
			if (barcode != null) {
				String barcodeLower = barcode.toLowerCase();
				if (batchBarcodes.contains(barcodeLower)) {
					throw new IllegalArgumentException(
							"Row " + rowNum + ": Duplicate Barcode in batch: '" + barcode + "'");
				}
				batchBarcodes.add(barcodeLower);
				if (repo.existsByFirmIdAndBarcode(targetFirmId, barcode)) {
					throw new IllegalArgumentException(
							"Row " + rowNum + ": Product with Barcode '" + barcode + "' already exists for this firm");
				}
			}

			BigDecimal price = row.getPrice() != null ? row.getPrice() : BigDecimal.ZERO;
			if (price.compareTo(BigDecimal.ZERO) < 0) {
				throw new IllegalArgumentException("Row " + rowNum + ": Selling price cannot be negative");
			}

			BigDecimal costPrice = row.getCostPrice();
			if (costPrice != null && costPrice.compareTo(BigDecimal.ZERO) < 0) {
				throw new IllegalArgumentException("Row " + rowNum + ": Cost price cannot be negative");
			}

			BigDecimal gst = row.getGstPercentage() != null ? row.getGstPercentage() : BigDecimal.ZERO;
			if (gst.compareTo(BigDecimal.ZERO) < 0 || gst.compareTo(new BigDecimal("100.00")) > 0) {
				throw new IllegalArgumentException("Row " + rowNum + ": GST percentage must be between 0 and 100");
			}

			BigDecimal initStock = row.getInitialStock() != null ? row.getInitialStock() : BigDecimal.ZERO;
			if (initStock.compareTo(BigDecimal.ZERO) < 0) {
				throw new IllegalArgumentException("Row " + rowNum + ": Initial stock cannot be negative");
			}

			BigDecimal minStock = row.getMinStockLevel() != null ? row.getMinStockLevel() : new BigDecimal("5.000");
			if (minStock.compareTo(BigDecimal.ZERO) < 0) {
				throw new IllegalArgumentException("Row " + rowNum + ": Minimum stock level cannot be negative");
			}

			String itemType = row.getItemType() != null && !row.getItemType().trim().isEmpty()
					? row.getItemType().trim().toUpperCase()
					: "GOODS";
			String unit = row.getUnit() != null && !row.getUnit().trim().isEmpty()
					? row.getUnit().trim()
					: "pcs";
			String category = row.getCategory() != null && !row.getCategory().trim().isEmpty()
					? row.getCategory().trim()
					: null;

			Product p = Product.builder()
					.firmId(targetFirmId)
					.name(name)
					.sku(sku)
					.barcode(barcode)
					.category(category)
					.itemType(itemType)
					.unit(unit)
					.hsnCode(row.getHsnCode() != null ? row.getHsnCode().trim() : null)
					.price(price)
					.costPrice(costPrice)
					.gstPercentage(gst)
					.stockQuantity(initStock)
					.minStockLevel(minStock)
					.description(row.getDescription())
					.inInventory(row.getInInventory() != null ? row.getInInventory() : true)
					.preferredPartyId(row.getPreferredPartyId())
					.isArchived(false)
					.build();

			productsToSave.add(p);
			initialStocks.add(initStock);
		}

		List<Product> savedProducts = repo.saveAll(productsToSave);

		// Record initial stock movements for physical items with opening stock
		for (int i = 0; i < savedProducts.size(); i++) {
			Product saved = savedProducts.get(i);
			BigDecimal stockQty = initialStocks.get(i);
			if (stockQty != null && stockQty.compareTo(BigDecimal.ZERO) > 0
					&& !"SERVICE".equalsIgnoreCase(saved.getItemType())) {
				StockMovement movement = StockMovement.builder()
						.productId(saved.getId())
						.productName(saved.getName())
						.firmId(saved.getFirmId())
						.movementType("INITIAL_STOCK")
						.quantityChange(stockQty)
						.previousStock(BigDecimal.ZERO)
						.newStock(stockQty)
						.referenceType("MANUAL")
						.referenceId("OPENING_BALANCE")
						.note("Initial opening stock recorded on bulk creation")
						.createdAt(LocalDateTime.now())
						.build();
				stockMovementRepo.save(movement);
			}
		}

		return savedProducts;
	}

	public List<Product> getAll(Long firmId) {
		Long authoritativeFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
		Long targetFirmId = firmId != null ? firmId : authoritativeFirmId;
		if (targetFirmId == null) {
			return Collections.emptyList();
		}
		List<Product> list = repo.findByFirmId(targetFirmId);
		return list.stream()
				.filter(p -> !Boolean.FALSE.equals(p.getInInventory()))
				.filter(p -> p.getIsArchived() == null || !p.getIsArchived())
				.toList();
	}

	public List<Product> getAll(Long firmId, Boolean inInventoryOnly) {
		Long authoritativeFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
		Long targetFirmId = firmId != null ? firmId : authoritativeFirmId;
		if (targetFirmId == null) {
			return Collections.emptyList();
		}
		if (Boolean.FALSE.equals(inInventoryOnly)) {
			return repo.findByFirmIdAndInInventoryFalseAndIsArchivedFalseOrderByNameAsc(targetFirmId);
		}
		if (inInventoryOnly == null) {
			return repo.findByFirmIdAndIsArchivedFalseOrderByNameAsc(targetFirmId);
		}
		return repo.findByFirmIdAndInInventoryTrueAndIsArchivedFalseOrderByNameAsc(targetFirmId);
	}

	public List<Product> getAllProducts(Long firmId) {
		Long authoritativeFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
		Long targetFirmId = firmId != null ? firmId : authoritativeFirmId;
		if (targetFirmId == null) {
			return Collections.emptyList();
		}
		return repo.findByFirmIdAndIsArchivedFalseOrderByNameAsc(targetFirmId);
	}

	public List<Product> searchProducts(Long firmId, String query) {
		Long authoritativeFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
		if (authoritativeFirmId != null && firmId != null && !authoritativeFirmId.equals(firmId)) {
			throw new com.billing.simple.billsoft.security.TenantSecurityException(
					"Cross-firm product search prohibited");
		}
		Long targetFirmId = firmId != null ? firmId : authoritativeFirmId;
		if (targetFirmId == null) {
			return Collections.emptyList();
		}
		List<Product> list = repo.findByFirmId(targetFirmId).stream()
				.filter(p -> p.getIsArchived() == null || !p.getIsArchived())
				.toList();
		return com.billing.simple.billsoft.util.FuzzySearchMatcher.filterAndSort(
				list,
				query,
				p -> Arrays.asList(p.getName(), p.getCategory(), p.getSku(), p.getHsnCode(), p.getBarcode(),
						p.getDescription()),
				50);
	}

	public List<Product> getUnimportedProducts(Long firmId) {
		Long authoritativeFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
		if (authoritativeFirmId != null && firmId != null && !authoritativeFirmId.equals(firmId)) {
			throw new com.billing.simple.billsoft.security.TenantSecurityException(
					"Cross-firm unimported product access prohibited");
		}
		return getAll(firmId, false);
	}

	public PageResponse<Product> getPaginatedProducts(Long firmId, String search, Pageable pageable) {
		Long authoritativeFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
		Long targetFirmId = firmId != null ? firmId : authoritativeFirmId;
		if (targetFirmId == null) {
			return PageResponse.empty(pageable.getPageNumber(), pageable.getPageSize());
		}
		Page<Product> page;
		if (search != null && !search.trim().isEmpty()) {
			page = repo.findByFirmIdAndInInventoryTrueAndIsArchivedFalseAndNameContainingIgnoreCase(targetFirmId,
					search.trim(), pageable);
		} else {
			page = repo.findByFirmIdAndInInventoryTrueAndIsArchivedFalse(targetFirmId, pageable);
		}
		return PageResponse.of(page);
	}

	@Transactional
	public Product importToInventory(Long id) {
		return importToInventory(id, BigDecimal.ZERO);
	}

	@Transactional
	public Product importToInventory(Long id, BigDecimal openingStock) {
		Long fid = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
		if (fid == null) {
			throw new com.billing.simple.billsoft.security.TenantSecurityException(
					"Active firm context is required to import product to inventory");
		}
		Optional<Product> opt = repo.findByIdAndFirmIdForUpdate(id, fid);
		if (opt.isEmpty()) {
			throw new com.billing.simple.billsoft.security.TenantSecurityException(
					"Product not found or unauthorized for firm: " + fid);
		}
		Product p = opt.get();
		applyInventoryOnboarding(p, openingStock, "Initial opening stock recorded on import to inventory");
		return repo.save(p);
	}

	/**
	 * Shared authoritative implementation for promoting a catalog product into
	 * inventory.
	 * Invariant:
	 * - inInventory: false -> true with openingStock > 0 creates INITIAL_STOCK
	 * movement and sets ledger balance.
	 * - inInventory: false -> true with openingStock == 0 creates no stock
	 * movement.
	 * - inInventory: true (already tracked) preserves existing inventory and never
	 * overwrites ledger balance.
	 */
	public StockMovement applyInventoryOnboarding(Product product, BigDecimal openingStock, String note) {
		if (!Boolean.TRUE.equals(product.getInInventory())) {
			product.setInInventory(true);
			if (openingStock != null && openingStock.compareTo(BigDecimal.ZERO) > 0
					&& !"SERVICE".equalsIgnoreCase(product.getItemType())) {
				product.setStockQuantity(openingStock);
				StockMovement movement = StockMovement.builder()
						.productId(product.getId())
						.productName(product.getName())
						.firmId(product.getFirmId())
						.movementType("INITIAL_STOCK")
						.quantityChange(openingStock)
						.previousStock(BigDecimal.ZERO)
						.newStock(openingStock)
						.referenceType("MANUAL")
						.referenceId("OPENING_BALANCE")
						.note(note != null ? note : "Initial opening stock recorded on inventory onboarding")
						.createdAt(LocalDateTime.now())
						.build();
				stockMovementRepo.save(movement);
				return movement;
			}
		}
		return null;
	}

	public Product getById(Long id) {
		Long fid = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
		Product p = (fid != null ? repo.findByIdAndFirmId(id, fid) : repo.findById(id)).orElse(null);
		if (p != null && Boolean.TRUE.equals(p.getIsArchived())) {
			return null;
		}
		return p;
	}

	public Product getById(Long id, Long firmId) {
		Long authoritativeFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
		if (authoritativeFirmId != null && firmId != null && !authoritativeFirmId.equals(firmId)) {
			throw new com.billing.simple.billsoft.security.TenantSecurityException("Cross-firm access prohibited");
		}
		Long fid = authoritativeFirmId != null ? authoritativeFirmId : firmId;
		Product p = (fid != null ? repo.findByIdAndFirmId(id, fid) : repo.findById(id)).orElse(null);
		if (p != null && Boolean.TRUE.equals(p.getIsArchived())) {
			return null;
		}
		return p;
	}

	public Product getByIdIncludingArchived(Long id) {
		Long fid = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
		return (fid != null ? repo.findByIdAndFirmId(id, fid) : repo.findById(id)).orElse(null);
	}

	@Transactional
	public Product update(Long id, Product updated) {
		Long fid = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
		if (fid == null && updated.getFirmId() != null) {
			fid = updated.getFirmId();
		}
		if (fid != null && updated.getFirmId() != null && !updated.getFirmId().equals(fid)) {
			throw new com.billing.simple.billsoft.security.TenantSecurityException(
					"Cross-firm product update prohibited");
		}
		Optional<Product> opt = (fid != null) ? repo.findByIdAndFirmId(id, fid) : repo.findById(id);
		if (opt.isEmpty())
			return null;
		Product existing = opt.get();

		if (updated.getVersion() != null) {
			if (!updated.getVersion().equals(existing.getVersion())) {
				throw new org.springframework.orm.ObjectOptimisticLockingFailureException(Product.class, id);
			}
			existing.setVersion(updated.getVersion());
		}

		if (updated.getName() != null && !updated.getName().trim().isEmpty()) {
			existing.setName(updated.getName().trim());
		}

		if (updated.getPrice() != null) {
			if (updated.getPrice().compareTo(BigDecimal.ZERO) < 0) {
				throw new IllegalArgumentException("Selling price cannot be negative");
			}
			existing.setPrice(updated.getPrice());
		}

		if (updated.getCostPrice() != null) {
			if (updated.getCostPrice().compareTo(BigDecimal.ZERO) < 0) {
				throw new IllegalArgumentException("Cost price cannot be negative");
			}
			existing.setCostPrice(updated.getCostPrice());
		}

		if (updated.getGstPercentage() != null) {
			if (updated.getGstPercentage().compareTo(BigDecimal.ZERO) < 0
					|| updated.getGstPercentage().compareTo(new BigDecimal("100.00")) > 0) {
				throw new IllegalArgumentException("GST percentage must be between 0 and 100");
			}
			existing.setGstPercentage(updated.getGstPercentage());
		}

		if (updated.getMinStockLevel() != null) {
			if (updated.getMinStockLevel().compareTo(BigDecimal.ZERO) < 0) {
				throw new IllegalArgumentException("Minimum stock level cannot be negative");
			}
			existing.setMinStockLevel(updated.getMinStockLevel());
		}

		if (updated.getUnit() != null && !updated.getUnit().trim().isEmpty()) {
			existing.setUnit(updated.getUnit().trim());
		}

		if (updated.getHsnCode() != null) {
			existing.setHsnCode(updated.getHsnCode().trim().isEmpty() ? null : updated.getHsnCode().trim());
		}

		if (updated.getDescription() != null) {
			existing.setDescription(updated.getDescription());
		}

		if (updated.getCategory() != null) {
			existing.setCategory(updated.getCategory().trim().isEmpty() ? null : updated.getCategory().trim());
		}

		if (updated.getItemType() != null && !updated.getItemType().trim().isEmpty()) {
			existing.setItemType(updated.getItemType().trim().toUpperCase());
		}

		// SKU uniqueness validation against active products
		String sku = updated.getSku() != null && !updated.getSku().trim().isEmpty() ? updated.getSku().trim() : null;
		if (sku != null) {
			Optional<Product> conflict = repo.findFirstByFirmIdAndSku(fid, sku);
			if (conflict.isPresent() && !conflict.get().getId().equals(id)
					&& (conflict.get().getIsArchived() == null || !conflict.get().getIsArchived())) {
				throw new IllegalArgumentException("Product with SKU '" + sku + "' already exists for this firm");
			}
		}
		existing.setSku(sku);

		// Barcode uniqueness validation against active products
		String barcode = updated.getBarcode() != null && !updated.getBarcode().trim().isEmpty()
				? updated.getBarcode().trim()
				: null;
		if (barcode != null) {
			Optional<Product> conflict = repo.findFirstByFirmIdAndBarcode(fid, barcode);
			if (conflict.isPresent() && !conflict.get().getId().equals(id)
					&& (conflict.get().getIsArchived() == null || !conflict.get().getIsArchived())) {
				throw new IllegalArgumentException(
						"Product with Barcode '" + barcode + "' already exists for this firm");
			}
		}
		existing.setBarcode(barcode);

		// Preferred Vendor validation
		if (updated.getPreferredPartyId() != null && updated.getPreferredPartyId() > 0) {
			if (partyRepo != null && !partyRepo.existsByIdAndFirmId(updated.getPreferredPartyId(), fid)) {
				throw new IllegalArgumentException("Preferred vendor does not exist for this firm");
			}
			existing.setPreferredPartyId(updated.getPreferredPartyId());
		} else {
			existing.setPreferredPartyId(null);
		}

		// Inventory Onboarding (Shared authoritative logic)
		if (Boolean.TRUE.equals(updated.getInInventory())) {
			applyInventoryOnboarding(existing, updated.getStockQuantity(),
					"Initial opening stock recorded on product edit");
		}

		return repo.save(existing);
	}

	@Transactional(rollbackFor = Exception.class)
	public ProductBulkUpdateResponseDto updateBulk(List<ProductBulkUpdateItemDto> rows, Long clientFirmId) {
		Long authoritativeFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
		if (authoritativeFirmId != null && clientFirmId != null && !authoritativeFirmId.equals(clientFirmId)) {
			throw new com.billing.simple.billsoft.security.TenantSecurityException(
					"Cross-firm bulk product update prohibited");
		}
		Long targetFirmId = authoritativeFirmId != null ? authoritativeFirmId : clientFirmId;
		if (targetFirmId == null) {
			throw new com.billing.simple.billsoft.security.TenantSecurityException(
					"Active firm context is required for bulk product update");
		}

		if (rows == null || rows.isEmpty()) {
			throw new IllegalArgumentException("Bulk product update batch cannot be empty");
		}

		// Track intra-batch duplicates and validate row integrity
		Set<String> batchSkus = new HashSet<>();
		Set<String> batchBarcodes = new HashSet<>();
		Set<Long> productIds = new LinkedHashSet<>();

		for (int i = 0; i < rows.size(); i++) {
			ProductBulkUpdateItemDto row = rows.get(i);
			int rowNum = i + 1;

			if (row.getProductId() == null) {
				throw new IllegalArgumentException("Row " + rowNum + ": Product ID is required");
			}
			if (productIds.contains(row.getProductId())) {
				throw new IllegalArgumentException("Row " + rowNum + ": Duplicate Product ID in bulk update batch");
			}
			productIds.add(row.getProductId());

			if (row.getName() != null && row.getName().trim().isEmpty()) {
				throw new IllegalArgumentException("Row " + rowNum + ": Product name cannot be empty");
			}

			String sku = row.getSku() != null && !row.getSku().trim().isEmpty() ? row.getSku().trim() : null;
			if (sku != null) {
				String skuLower = sku.toLowerCase();
				if (batchSkus.contains(skuLower)) {
					throw new IllegalArgumentException("Row " + rowNum + ": Duplicate SKU in batch: '" + sku + "'");
				}
				batchSkus.add(skuLower);
			}

			String barcode = row.getBarcode() != null && !row.getBarcode().trim().isEmpty() ? row.getBarcode().trim()
					: null;
			if (barcode != null) {
				String barcodeLower = barcode.toLowerCase();
				if (batchBarcodes.contains(barcodeLower)) {
					throw new IllegalArgumentException(
							"Row " + rowNum + ": Duplicate Barcode in batch: '" + barcode + "'");
				}
				batchBarcodes.add(barcodeLower);
			}

			if (row.getPrice() != null && row.getPrice().compareTo(BigDecimal.ZERO) < 0) {
				throw new IllegalArgumentException("Row " + rowNum + ": Selling price cannot be negative");
			}
			if (row.getCostPrice() != null && row.getCostPrice().compareTo(BigDecimal.ZERO) < 0) {
				throw new IllegalArgumentException("Row " + rowNum + ": Cost price cannot be negative");
			}
			if (row.getGstPercentage() != null && (row.getGstPercentage().compareTo(BigDecimal.ZERO) < 0
					|| row.getGstPercentage().compareTo(new BigDecimal("100.00")) > 0)) {
				throw new IllegalArgumentException("Row " + rowNum + ": GST percentage must be between 0 and 100");
			}
			if (row.getMinStockLevel() != null && row.getMinStockLevel().compareTo(BigDecimal.ZERO) < 0) {
				throw new IllegalArgumentException("Row " + rowNum + ": Minimum stock level cannot be negative");
			}
			if (row.getOpeningStock() != null && row.getOpeningStock().compareTo(BigDecimal.ZERO) < 0) {
				throw new IllegalArgumentException("Row " + rowNum + ": Opening stock cannot be negative");
			}
			if (row.getPhysicalStockCount() != null && row.getPhysicalStockCount().compareTo(BigDecimal.ZERO) < 0
					&& !isAllowNegativeStock(targetFirmId)) {
				throw new IllegalArgumentException("Row " + rowNum + ": Physical stock count cannot be negative");
			}
		}

		List<Product> products = repo.findByIdInAndFirmId(productIds, targetFirmId);
		if (products.size() != productIds.size()) {
			throw new IllegalArgumentException("One or more products not found or unauthorized for this firm");
		}

		Map<Long, Product> productMap = new HashMap<>();
		for (Product p : products) {
			productMap.put(p.getId(), p);
		}

		for (int i = 0; i < rows.size(); i++) {
			ProductBulkUpdateItemDto row = rows.get(i);
			int rowNum = i + 1;
			Product existing = productMap.get(row.getProductId());
			if (existing == null) {
				throw new IllegalArgumentException(
						"Row " + rowNum + ": Product ID " + row.getProductId() + " not found");
			}

			// Validate database SKU collision against other products outside the batch
			String sku = row.getSku() != null && !row.getSku().trim().isEmpty() ? row.getSku().trim() : null;
			if (sku != null) {
				Optional<Product> conflict = repo.findFirstByFirmIdAndSku(targetFirmId, sku);
				if (conflict.isPresent() && !conflict.get().getId().equals(existing.getId())) {
					throw new IllegalArgumentException("Row " + rowNum + " ('" + existing.getName() + "'): SKU '" + sku
							+ "' is already in use by another product");
				}
				existing.setSku(sku);
			} else if (row.getSku() != null) {
				existing.setSku(null);
			}

			// Validate database Barcode collision against other products outside the batch
			String barcode = row.getBarcode() != null && !row.getBarcode().trim().isEmpty() ? row.getBarcode().trim()
					: null;
			if (barcode != null) {
				Optional<Product> conflict = repo.findFirstByFirmIdAndBarcode(targetFirmId, barcode);
				if (conflict.isPresent() && !conflict.get().getId().equals(existing.getId())) {
					throw new IllegalArgumentException("Row " + rowNum + " ('" + existing.getName() + "'): Barcode '"
							+ barcode + "' is already in use by another product");
				}
				existing.setBarcode(barcode);
			} else if (row.getBarcode() != null) {
				existing.setBarcode(null);
			}

			// Validate Vendor
			if (row.getPreferredPartyId() != null && row.getPreferredPartyId() > 0) {
				if (partyRepo != null && !partyRepo.existsByIdAndFirmId(row.getPreferredPartyId(), targetFirmId)) {
					throw new IllegalArgumentException("Row " + rowNum + " ('" + existing.getName()
							+ "'): Preferred vendor does not exist for this firm");
				}
				existing.setPreferredPartyId(row.getPreferredPartyId());
			} else if (row.getPreferredPartyId() != null && row.getPreferredPartyId() <= 0) {
				existing.setPreferredPartyId(null);
			}

			// Apply master fields (PATCH semantics: only non-null updates)
			if (row.getName() != null && !row.getName().trim().isEmpty()) {
				existing.setName(row.getName().trim());
			}
			if (row.getCategory() != null) {
				existing.setCategory(row.getCategory().trim().isEmpty() ? null : row.getCategory().trim());
			}
			if (row.getItemType() != null && !row.getItemType().trim().isEmpty()) {
				existing.setItemType(row.getItemType().trim().toUpperCase());
			}
			if (row.getUnit() != null && !row.getUnit().trim().isEmpty()) {
				existing.setUnit(row.getUnit().trim());
			}
			if (row.getHsnCode() != null) {
				existing.setHsnCode(row.getHsnCode().trim().isEmpty() ? null : row.getHsnCode().trim());
			}
			if (row.getPrice() != null) {
				existing.setPrice(row.getPrice());
			}
			if (row.getCostPrice() != null) {
				existing.setCostPrice(row.getCostPrice());
			}
			if (row.getGstPercentage() != null) {
				existing.setGstPercentage(row.getGstPercentage());
			}
			if (row.getMinStockLevel() != null) {
				existing.setMinStockLevel(row.getMinStockLevel());
			}
			if (row.getDescription() != null) {
				existing.setDescription(row.getDescription());
			}

			// Inventory Onboarding (Shared authoritative logic)
			boolean shouldTrack = Boolean.TRUE.equals(row.getTrackInInventory())
					|| Boolean.TRUE.equals(row.getInInventory());
			if (shouldTrack) {
				applyInventoryOnboarding(existing, row.getOpeningStock(),
						"Initial opening stock recorded on bulk product edit");
			}

			// Physical Stock Reconciliation (Authoritative Stock Ledger Audit Trail)
			if (row.getPhysicalStockCount() != null) {
				BigDecimal currentStock = existing.getStockQuantity() != null ? existing.getStockQuantity() : BigDecimal.ZERO;

				// Concurrency Protection: verify current stock has not shifted if expected stock was provided
				if (row.getExpectedCurrentStock() != null && row.getExpectedCurrentStock().compareTo(currentStock) != 0) {
					throw new IllegalStateException("Row " + rowNum + " ('" + existing.getName()
							+ "'): Stock balance was modified concurrently by another transaction (expected: "
							+ row.getExpectedCurrentStock().stripTrailingZeros().toPlainString() + ", actual: "
							+ currentStock.stripTrailingZeros().toPlainString() + "). Please refresh and review before reconciling.");
				}

				BigDecimal newPhysicalCount = row.getPhysicalStockCount();
				if (newPhysicalCount.compareTo(currentStock) != 0) {
					BigDecimal delta = newPhysicalCount.subtract(currentStock);
					existing.setStockQuantity(newPhysicalCount);
					existing.setInInventory(true);

					if (newPhysicalCount.compareTo(BigDecimal.ZERO) > 0 && existing.getStockAlertSnoozedUntil() != null) {
						existing.setStockAlertSnoozedUntil(null);
					}
					if (notificationService != null && newPhysicalCount.compareTo(BigDecimal.ZERO) > 0) {
						try {
							notificationService.resolveByEventKey(targetFirmId, "inventory:stock:item:" + existing.getId());
						} catch (Exception ignored) {
						}
					}

					String note = row.getReconciliationNote() != null && !row.getReconciliationNote().trim().isEmpty()
							? row.getReconciliationNote().trim()
							: "Bulk inventory reconciliation adjustment: "
									+ (delta.compareTo(BigDecimal.ZERO) >= 0 ? "+" : "")
									+ delta.stripTrailingZeros().toPlainString() + " "
									+ (existing.getUnit() != null ? existing.getUnit() : "units")
									+ " (Previous: " + currentStock.stripTrailingZeros().toPlainString()
									+ ", Physical Count: " + newPhysicalCount.stripTrailingZeros().toPlainString() + ")";

					StockMovement movement = StockMovement.builder()
							.productId(existing.getId())
							.productName(existing.getName())
							.firmId(targetFirmId)
							.movementType("MANUAL_ADJUSTMENT")
							.quantityChange(delta)
							.previousStock(currentStock)
							.newStock(newPhysicalCount)
							.referenceType("BULK_RECONCILE")
							.referenceId("BULK_INVENTORY_ADJUSTMENT")
							.note(note)
							.createdAt(LocalDateTime.now())
							.build();
					stockMovementRepo.save(movement);
				}
			}
		}

		List<Product> saved = repo.saveAll(products);

		return ProductBulkUpdateResponseDto.builder()
				.updatedCount(saved.size())
				.deletedCount(0)
				.archivedCount(0)
				.deletedIds(Collections.emptyList())
				.archivedIds(Collections.emptyList())
				.products(saved)
				.message("Successfully updated " + saved.size() + " products")
				.build();
	}

	/**
	 * Authoritative check for dependent business records that prohibit physical deletion.
	 */
	public List<String> getBlockingDependencies(Long productId) {
		if (productId == null) return Collections.emptyList();
		List<String> reasons = new ArrayList<>();
		if (invoiceItemRepo != null && invoiceItemRepo.existsByProduct_Id(productId)) {
			reasons.add("invoices");
		}
		if (salesReturnItemRepo != null && salesReturnItemRepo.existsByProduct_Id(productId)) {
			reasons.add("sales returns");
		}
		if (purchaseOrderItemRepo != null && purchaseOrderItemRepo.existsByProductId(productId)) {
			reasons.add("purchase orders");
		}
		if (purchaseOrderReceiptItemRepo != null && purchaseOrderReceiptItemRepo.existsByProductId(productId)) {
			reasons.add("purchase receipts");
		}
		if (stockMovementRepo != null && stockMovementRepo.existsByProductId(productId)) {
			reasons.add("stock movements");
		}
		return reasons;
	}

	/**
	 * Checks for unresolved pending transactions that prevent safe archiving.
	 * Historical completed records (paid/unpaid invoices, received/cancelled POs, sales returns, stock movements)
	 * do not block archiving because archived products preserve all historical references.
	 */
	public List<String> getPendingArchiveBlockers(Long productId) {
		if (productId == null) return Collections.emptyList();
		List<String> reasons = new ArrayList<>();
		if (purchaseOrderItemRepo != null && purchaseOrderItemRepo.existsOpenPurchaseOrderForProduct(productId)) {
			reasons.add("open purchase orders");
		}
		return reasons;
	}

	public Map<String, Object> previewBulkDeletion(List<Long> productIds, Long clientFirmId) {
		Long authoritativeFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
		if (authoritativeFirmId != null && clientFirmId != null && !authoritativeFirmId.equals(clientFirmId)) {
			throw new com.billing.simple.billsoft.security.TenantSecurityException(
					"Cross-firm bulk archive preview prohibited");
		}
		Long targetFirmId = authoritativeFirmId != null ? authoritativeFirmId : clientFirmId;
		if (targetFirmId == null) {
			throw new com.billing.simple.billsoft.security.TenantSecurityException(
					"Active firm context is required for bulk archive preview");
		}

		Set<Long> uniqueIds = new LinkedHashSet<>();
		if (productIds != null) {
			for (Long id : productIds) {
				if (id != null) uniqueIds.add(id);
			}
		}

		List<Map<String, Object>> archivable = new ArrayList<>();
		List<Map<String, Object>> blocked = new ArrayList<>();
		List<Long> notFoundIds = new ArrayList<>();

		for (Long id : uniqueIds) {
			Optional<Product> opt = repo.findByIdAndFirmId(id, targetFirmId);
			if (opt.isEmpty()) {
				notFoundIds.add(id);
				continue;
			}
			Product p = opt.get();
			List<String> reasons = getPendingArchiveBlockers(p.getId());
			Map<String, Object> item = new LinkedHashMap<>();
			item.put("productId", p.getId());
			item.put("name", p.getName());
			item.put("sku", p.getSku());
			item.put("category", p.getCategory());
			item.put("stockQuantity", p.getStockQuantity());
			item.put("isArchived", Boolean.TRUE.equals(p.getIsArchived()));

			if (reasons.isEmpty()) {
				archivable.add(item);
			} else {
				item.put("reasons", reasons);
				item.put("reasonSummary", "Cannot archive because unresolved pending transactions exist (" + String.join(", ", reasons) + ").");
				blocked.add(item);
			}
		}

		Map<String, Object> result = new LinkedHashMap<>();
		result.put("archivable", archivable);
		result.put("deletable", archivable);
		result.put("blocked", blocked);
		result.put("notFoundIds", notFoundIds);
		return result;
	}

	/**
	 * Structured archive conflict detection across active operational references (draft/open POs)
	 * and historical references (completed invoices, received/cancelled POs, stock movements, sales returns).
	 */
	@Transactional(readOnly = true)
	public Map<String, Object> inspectArchiveConflicts(List<Long> productIds, Long clientFirmId) {
		Long authoritativeFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
		if (authoritativeFirmId != null && clientFirmId != null && !authoritativeFirmId.equals(clientFirmId)) {
			throw new com.billing.simple.billsoft.security.TenantSecurityException(
					"Cross-firm archive conflict inspection prohibited");
		}
		Long targetFirmId = authoritativeFirmId != null ? authoritativeFirmId : clientFirmId;
		if (targetFirmId == null) {
			throw new com.billing.simple.billsoft.security.TenantSecurityException(
					"Active firm context is required for archive conflict inspection");
		}

		Set<Long> uniqueIds = new LinkedHashSet<>();
		if (productIds != null) {
			for (Long id : productIds) {
				if (id != null) uniqueIds.add(id);
			}
		}

		List<Map<String, Object>> productsOut = new ArrayList<>();
		int totalEligibleConflicts = 0;
		int totalBlockingConflicts = 0;
		int totalHistoricalRefs = 0;
		int archivableCount = 0;

		for (Long id : uniqueIds) {
			Optional<Product> opt = repo.findByIdAndFirmId(id, targetFirmId);
			if (opt.isEmpty()) continue;
			Product p = opt.get();

			List<Map<String, Object>> activeConflicts = new ArrayList<>();
			List<Map<String, Object>> historicalReferences = new ArrayList<>();

			if (purchaseOrderItemRepo != null) {
				List<com.billing.simple.billsoft.entities.PurchaseOrderItem> poItems =
						purchaseOrderItemRepo.findByProductIdWithPurchaseOrder(p.getId());
				Map<Long, com.billing.simple.billsoft.entities.PurchaseOrder> seenPo = new LinkedHashMap<>();
				for (var poi : poItems) {
					if (poi.getPurchaseOrder() != null) {
						seenPo.putIfAbsent(poi.getPurchaseOrder().getId(), poi.getPurchaseOrder());
					}
				}
				for (var po : seenPo.values()) {
					var st = po.getStatus();
					if (st == com.billing.simple.billsoft.entities.PurchaseOrderStatus.DRAFT
							|| st == com.billing.simple.billsoft.entities.PurchaseOrderStatus.ISSUED
							|| st == com.billing.simple.billsoft.entities.PurchaseOrderStatus.PARTIALLY_RECEIVED) {
						boolean isDraft = st == com.billing.simple.billsoft.entities.PurchaseOrderStatus.DRAFT;
						Map<String, Object> c = new LinkedHashMap<>();
						c.put("type", "PURCHASE_ORDER");
						c.put("referenceId", po.getId());
						c.put("reference", po.getPoNumber() != null ? po.getPoNumber() : ("PO-" + po.getId()));
						c.put("status", st.name());
						c.put("canResolve", isDraft);
						c.put("action", isDraft ? "REMOVE_FROM_PO" : "PRESERVE_OR_CANCEL_IN_PO");
						c.put("actionLabel", isDraft ? "Remove product from PO" : "Complete or cancel PO first");
						if (!isDraft) {
							c.put("reason", "Issued or partially received Purchase Orders cannot be silently modified.");
						}
						activeConflicts.add(c);
					} else {
						Map<String, Object> h = new LinkedHashMap<>();
						h.put("type", "PURCHASE_ORDER");
						h.put("referenceId", po.getId());
						h.put("reference", po.getPoNumber() != null ? po.getPoNumber() : ("PO-" + po.getId()));
						h.put("status", st != null ? st.name() : "HISTORICAL");
						h.put("action", "PRESERVE_HISTORICAL");
						h.put("actionLabel", "Preserve historical record");
						historicalReferences.add(h);
					}
				}
			}

			if (entityManager != null) {
				long invCount = countEntityRefs("SELECT COUNT(ii) FROM InvoiceItem ii WHERE ii.product.id = :pid", p.getId());
				if (invCount > 0) {
					historicalReferences.add(Map.of(
							"type", "INVOICE",
							"reference", invCount + " Invoice item(s)",
							"status", "Completed / Historical",
							"count", invCount,
							"action", "PRESERVE_HISTORICAL",
							"actionLabel", "Preserve historical record"));
				}
				long smCount = countEntityRefs("SELECT COUNT(sm) FROM StockMovement sm WHERE sm.product.id = :pid", p.getId());
				if (smCount > 0) {
					historicalReferences.add(Map.of(
							"type", "STOCK_MOVEMENT",
							"reference", smCount + " Stock movement(s)",
							"status", "Historical",
							"count", smCount,
							"action", "PRESERVE_HISTORICAL",
							"actionLabel", "Preserve historical record"));
				}
				long srCount = countEntityRefs("SELECT COUNT(sri) FROM SalesReturnItem sri WHERE sri.product.id = :pid", p.getId());
				if (srCount > 0) {
					historicalReferences.add(Map.of(
							"type", "SALES_RETURN",
							"reference", srCount + " Sales return item(s)",
							"status", "Historical",
							"count", srCount,
							"action", "PRESERVE_HISTORICAL",
							"actionLabel", "Preserve historical record"));
				}
			}

			int eligibleCount = (int) activeConflicts.stream().filter(c -> Boolean.TRUE.equals(c.get("canResolve"))).count();
			int blockingCount = activeConflicts.size() - eligibleCount;
			boolean canArchiveImmediately = activeConflicts.isEmpty();
			if (canArchiveImmediately) archivableCount++;
			totalEligibleConflicts += eligibleCount;
			totalBlockingConflicts += blockingCount;
			totalHistoricalRefs += historicalReferences.size();

			Map<String, Object> item = new LinkedHashMap<>();
			item.put("productId", p.getId());
			item.put("name", p.getName());
			item.put("sku", p.getSku());
			item.put("isArchived", Boolean.TRUE.equals(p.getIsArchived()));
			item.put("canArchiveImmediately", canArchiveImmediately);
			item.put("canResolveAll", !activeConflicts.isEmpty() && blockingCount == 0);
			item.put("eligibleConflictCount", eligibleCount);
			item.put("blockingConflictCount", blockingCount);
			item.put("historicalCount", historicalReferences.size());
			item.put("activeConflicts", activeConflicts);
			item.put("historicalReferences", historicalReferences);
			item.put("summaryMessage", buildConflictSummaryMessage(eligibleCount, blockingCount, historicalReferences.size()));
			productsOut.add(item);
		}

		Map<String, Object> out = new LinkedHashMap<>();
		out.put("products", productsOut);
		out.put("archivableCount", archivableCount);
		out.put("totalEligibleConflicts", totalEligibleConflicts);
		out.put("totalBlockingConflicts", totalBlockingConflicts);
		out.put("totalHistoricalReferences", totalHistoricalRefs);
		return out;
	}

	private long countEntityRefs(String jpql, Long productId) {
		try {
			Long cnt = entityManager.createQuery(jpql, Long.class)
					.setParameter("pid", productId)
					.getSingleResult();
			return cnt != null ? cnt : 0L;
		} catch (Exception e) {
			return 0L;
		}
	}

	private static String buildConflictSummaryMessage(int eligible, int blocking, int historical) {
		List<String> parts = new ArrayList<>();
		if (eligible > 0) {
			parts.add("Used in " + eligible + " draft Purchase Order(s). Remove it from the eligible Purchase Order(s) to continue.");
		}
		if (blocking > 0) {
			parts.add(blocking + " issued or partially received Purchase Order(s) must be completed or cancelled first.");
		}
		if (historical > 0) {
			parts.add(historical + " historical reference group(s) will remain unchanged as historical data.");
		}
		return parts.isEmpty() ? "Ready to archive with no active conflicts." : String.join(" ", parts);
	}

	/**
	 * Safely resolves eligible archive conflicts (e.g. removing a product from DRAFT Purchase Orders)
	 * with firm-scoped revalidation, PO total recalculation, and idempotency.
	 */
	@Transactional(rollbackFor = Exception.class)
	public Map<String, Object> resolveArchiveConflicts(List<Map<String, Object>> resolutions, Long clientFirmId) {
		Long authoritativeFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
		if (authoritativeFirmId != null && clientFirmId != null && !authoritativeFirmId.equals(clientFirmId)) {
			throw new com.billing.simple.billsoft.security.TenantSecurityException(
					"Cross-firm archive conflict resolution prohibited");
		}
		Long targetFirmId = authoritativeFirmId != null ? authoritativeFirmId : clientFirmId;
		if (targetFirmId == null) {
			throw new com.billing.simple.billsoft.security.TenantSecurityException(
					"Active firm context is required for archive conflict resolution");
		}

		List<Map<String, Object>> resolved = new ArrayList<>();
		List<Map<String, Object>> failed = new ArrayList<>();
		Set<Long> touchedProductIds = new LinkedHashSet<>();

		if (resolutions != null && purchaseOrderRepo != null && purchaseOrderItemRepo != null) {
			for (Map<String, Object> res : resolutions) {
				if (res == null) continue;
				Long productId = res.get("productId") != null ? Long.valueOf(res.get("productId").toString()) : null;
				Long poId = res.get("poId") != null ? Long.valueOf(res.get("poId").toString()) : null;
				String action = res.get("action") != null ? res.get("action").toString() : "REMOVE_FROM_PO";
				if (productId == null || poId == null) continue;
				touchedProductIds.add(productId);

				if (!"REMOVE_FROM_PO".equalsIgnoreCase(action)) {
					failed.add(Map.of("productId", productId, "poId", poId, "reason", "Unsupported resolution action: " + action));
					continue;
				}

				Optional<com.billing.simple.billsoft.entities.PurchaseOrder> poOpt =
						purchaseOrderRepo.findByIdAndFirmId(poId, targetFirmId);
				if (poOpt.isEmpty()) {
					failed.add(Map.of("productId", productId, "poId", poId, "reason", "Purchase Order not found or unauthorized."));
					continue;
				}
				var po = poOpt.get();
				if (po.getStatus() != com.billing.simple.billsoft.entities.PurchaseOrderStatus.DRAFT) {
					failed.add(Map.of(
							"productId", productId,
							"poId", poId,
							"reference", po.getPoNumber() != null ? po.getPoNumber() : ("PO-" + poId),
							"reason", "Purchase Order status changed to " + po.getStatus() + " and can no longer be modified."));
					continue;
				}

				List<com.billing.simple.billsoft.entities.PurchaseOrderItem> items = po.getItems();
				if (items != null) {
					items.removeIf(item -> productId.equals(item.getProductId()));
					java.math.BigDecimal subtotal = java.math.BigDecimal.ZERO;
					java.math.BigDecimal taxTotal = java.math.BigDecimal.ZERO;
					java.math.BigDecimal grandTotal = java.math.BigDecimal.ZERO;
					for (var item : items) {
						java.math.BigDecimal lineTax = item.getGstAmount() != null ? item.getGstAmount() : java.math.BigDecimal.ZERO;
						java.math.BigDecimal lineTotal = item.getTotalAmount() != null ? item.getTotalAmount() : java.math.BigDecimal.ZERO;
						java.math.BigDecimal lineBase = lineTotal.subtract(lineTax);
						subtotal = subtotal.add(lineBase);
						taxTotal = taxTotal.add(lineTax);
						grandTotal = grandTotal.add(lineTotal);
					}
					po.setSubtotalWithoutTax(subtotal);
					po.setTotalGstAmount(taxTotal);
					po.setTotalAmount(grandTotal);
					purchaseOrderRepo.save(po);
				}

				resolved.add(Map.of(
						"productId", productId,
						"poId", poId,
						"reference", po.getPoNumber() != null ? po.getPoNumber() : ("PO-" + poId),
						"action", "REMOVE_FROM_PO"));
			}
		}

		Map<String, Object> refreshed = inspectArchiveConflicts(new ArrayList<>(touchedProductIds), targetFirmId);
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("resolved", resolved);
		out.put("failed", failed);
		out.put("conflicts", refreshed);
		return out;
	}

	@Transactional(rollbackFor = Exception.class)
	public ProductBulkUpdateResponseDto applyBulkOperations(
			List<ProductBulkUpdateItemDto> updates,
			List<Long> deleteIds,
			List<Long> archiveFallbackIds,
			Long clientFirmId) {
		Long authoritativeFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
		if (authoritativeFirmId != null && clientFirmId != null && !authoritativeFirmId.equals(clientFirmId)) {
			throw new com.billing.simple.billsoft.security.TenantSecurityException(
					"Cross-firm bulk product operation prohibited");
		}
		Long targetFirmId = authoritativeFirmId != null ? authoritativeFirmId : clientFirmId;
		if (targetFirmId == null) {
			throw new com.billing.simple.billsoft.security.TenantSecurityException(
					"Active firm context is required for bulk product operation");
		}

		Set<Long> uniqueArchiveIds = new LinkedHashSet<>();
		if (archiveFallbackIds != null) {
			for (Long id : archiveFallbackIds) {
				if (id != null) uniqueArchiveIds.add(id);
			}
		}
		// Physical deletion is disabled application-wide; treat any deleteIds as archive requests.
		if (deleteIds != null) {
			for (Long id : deleteIds) {
				if (id != null) uniqueArchiveIds.add(id);
			}
		}

		List<ProductBulkUpdateItemDto> filteredUpdates = new ArrayList<>();
		if (updates != null) {
			for (ProductBulkUpdateItemDto row : updates) {
				if (row != null && row.getProductId() != null
						&& !uniqueArchiveIds.contains(row.getProductId())) {
					filteredUpdates.add(row);
				}
			}
		}

		if (filteredUpdates.isEmpty() && uniqueArchiveIds.isEmpty()) {
			throw new IllegalArgumentException("Bulk operation batch cannot be empty");
		}

		List<Product> updatedProducts = Collections.emptyList();
		if (!filteredUpdates.isEmpty()) {
			ProductBulkUpdateResponseDto updRes = updateBulk(filteredUpdates, targetFirmId);
			updatedProducts = updRes.getProducts() != null ? updRes.getProducts() : Collections.emptyList();
		}

		List<Long> archivedIds = new ArrayList<>();
		for (Long id : uniqueArchiveIds) {
			Optional<Product> opt = repo.findByIdAndFirmIdForUpdate(id, targetFirmId);
			if (opt.isEmpty() || Boolean.TRUE.equals(opt.get().getIsArchived())) {
				continue;
			}
			Product p = opt.get();
			List<String> blockers = getPendingArchiveBlockers(p.getId());
			if (!blockers.isEmpty()) {
				throw new IllegalStateException("Cannot archive '" + p.getName()
						+ "' because unresolved pending transactions exist (" + String.join(", ", blockers)
						+ "). Complete or cancel them first.");
			}
			p.setIsArchived(true);
			p.setArchivedAt(LocalDateTime.now());
			p.setArchiveReason("Archived via bulk edit");
			repo.save(p);
			archivedIds.add(p.getId());
		}

		List<String> parts = new ArrayList<>();
		if (!updatedProducts.isEmpty()) parts.add("updated " + updatedProducts.size());
		if (!archivedIds.isEmpty()) parts.add("archived " + archivedIds.size());
		String summary = parts.isEmpty() ? "No changes applied" : "Successfully " + String.join(", ", parts) + " product(s)";

		return ProductBulkUpdateResponseDto.builder()
				.updatedCount(updatedProducts.size())
				.deletedCount(0)
				.archivedCount(archivedIds.size())
				.deletedIds(Collections.emptyList())
				.archivedIds(archivedIds)
				.products(updatedProducts)
				.message(summary)
				.build();
	}

	@Transactional
	public Product archive(Long id, String reason) {
		return com.billing.simple.billsoft.activity.ActivityInstrumentation.trace(
				activityRecorder, "SERVICE", "ProductService", "archiveProduct",
				id != null ? Map.of("productId", id) : null,
				() -> {
					Long fid = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
					Optional<Product> opt = (fid != null) ? repo.findByIdAndFirmId(id, fid) : repo.findById(id);
					if (opt.isEmpty()) {
						throw new com.billing.simple.billsoft.security.TenantSecurityException(
								"Product not found or unauthorized: " + id);
					}
					Product p = opt.get();
					List<String> blockers = getPendingArchiveBlockers(p.getId());
					if (!blockers.isEmpty()) {
						throw new IllegalStateException("Cannot archive '" + p.getName()
								+ "' because unresolved pending transactions exist (" + String.join(", ", blockers)
								+ "). Complete or cancel them first.");
					}
					p.setIsArchived(true);
					p.setArchivedAt(LocalDateTime.now());
					p.setArchiveReason(reason != null && !reason.trim().isEmpty() ? reason.trim() : "Archived by user");
					return repo.save(p);
				});
	}

	@Transactional
	public Product restore(Long id) {
		Long fid = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
		Optional<Product> opt = (fid != null) ? repo.findByIdAndFirmId(id, fid) : repo.findById(id);
		if (opt.isEmpty()) {
			throw new com.billing.simple.billsoft.security.TenantSecurityException(
					"Product not found or unauthorized: " + id);
		}
		Product p = opt.get();
		Long targetFirmId = p.getFirmId();

		// Check for SKU conflicts with active products in same firm
		if (p.getSku() != null && !p.getSku().trim().isEmpty()) {
			String sku = p.getSku().trim();
			if (repo.existsByFirmIdAndSkuAndIsArchivedFalse(targetFirmId, sku)) {
				throw new IllegalStateException(
						"Cannot restore product: an active product with SKU '" + sku + "' already exists");
			}
		}

		// Check for Barcode conflicts with active products in same firm
		if (p.getBarcode() != null && !p.getBarcode().trim().isEmpty()) {
			String barcode = p.getBarcode().trim();
			if (repo.existsByFirmIdAndBarcodeAndIsArchivedFalse(targetFirmId, barcode)) {
				throw new IllegalStateException(
						"Cannot restore product: an active product with Barcode '" + barcode + "' already exists");
			}
		}

		p.setIsArchived(false);
		p.setArchivedAt(null);
		p.setArchiveReason(null);
		return repo.save(p);
	}

	public List<Product> listArchived(Long firmId) {
		Long authoritativeFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
		Long targetFirmId = firmId != null ? firmId : authoritativeFirmId;
		if (targetFirmId == null) {
			return Collections.emptyList();
		}
		return repo.findByFirmIdAndIsArchivedTrueOrderByUpdatedAtDesc(targetFirmId);
	}

	@Transactional
	public boolean delete(Long id) {
		Long fid = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
		Optional<Product> opt = (fid != null) ? repo.findByIdAndFirmId(id, fid) : repo.findById(id);
		if (opt.isEmpty() || Boolean.TRUE.equals(opt.get().getIsArchived())) {
			return false;
		}
		Product p = opt.get();
		List<String> blockers = getPendingArchiveBlockers(p.getId());
		if (!blockers.isEmpty()) {
			throw new IllegalStateException("Cannot archive '" + p.getName()
					+ "' because unresolved pending transactions exist (" + String.join(", ", blockers)
					+ "). Complete or cancel them first.");
		}
		p.setIsArchived(true);
		p.setArchivedAt(LocalDateTime.now());
		if (p.getArchiveReason() == null || p.getArchiveReason().trim().isEmpty()) {
			p.setArchiveReason("Archived via delete");
		}
		repo.save(p);
		return true;
	}

	/**
	 * Adjusts stock directly from inventory manager (Add / Deduct / Set).
	 */
	@Transactional
	public Product adjustStock(Long id, BigDecimal quantity, String mode, String note) {
		Long fid = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
		Optional<Product> opt = (fid != null)
				? repo.findByIdAndFirmIdForUpdate(id, fid)
				: repo.findByIdForUpdate(id);
		if (opt.isEmpty()) {
			throw new com.billing.simple.billsoft.security.TenantSecurityException(
					"Product not found or unauthorized for firm: " + fid);
		}

		Product product = opt.get();
		if (Boolean.TRUE.equals(product.getIsArchived())) {
			throw new IllegalStateException(
					"Cannot adjust stock for archived product '" + product.getName() + "'. Restore it first.");
		}
		BigDecimal prevStock = product.getStockQuantity() != null ? product.getStockQuantity() : BigDecimal.ZERO;
		BigDecimal change = BigDecimal.ZERO;
		BigDecimal newStock = prevStock;

		if (quantity == null || quantity.compareTo(BigDecimal.ZERO) < 0) {
			quantity = BigDecimal.ZERO;
		}

		String movementType = "MANUAL_ADJUSTMENT";
		boolean allowNegative = isAllowNegativeStock(product.getFirmId());
		if ("ADD".equalsIgnoreCase(mode)) {
			change = quantity;
			newStock = prevStock.add(quantity);
		} else if ("SUBTRACT".equalsIgnoreCase(mode) || "DEDUCT".equalsIgnoreCase(mode)) {
			if (prevStock.compareTo(quantity) < 0 && !allowNegative) {
				throw new InsufficientStockException(
						String.format("Insufficient stock for product '%s' (ID: %d). Available: %s, Requested: %s",
								product.getName(), product.getId(),
								prevStock.stripTrailingZeros().toPlainString(),
								quantity.stripTrailingZeros().toPlainString()),
						product.getId(),
						product.getName(),
						prevStock,
						quantity);
			}
			newStock = prevStock.subtract(quantity);
			change = quantity.negate();
		} else { // "SET"
			if (quantity.compareTo(BigDecimal.ZERO) < 0 && !allowNegative) {
				throw new InsufficientStockException(
						String.format("Negative stock not allowed for product '%s' (ID: %d). Target stock: %s",
								product.getName(), product.getId(),
								quantity.stripTrailingZeros().toPlainString()),
						product.getId(),
						product.getName(),
						prevStock,
						quantity);
			}
			newStock = quantity;
			change = newStock.subtract(prevStock);
		}

		product.setStockQuantity(newStock);
		if (newStock.compareTo(BigDecimal.ZERO) > 0) {
			if (product.getStockAlertSnoozedUntil() != null) {
				product.setStockAlertSnoozedUntil(null);
			}
			if (notificationService != null) {
				try {
					notificationService.resolveByEventKey(product.getFirmId(),
							"inventory:stock:item:" + product.getId());
				} catch (Exception ignored) {
				}
			}
		}
		Product saved = repo.save(product);

		StockMovement movement = StockMovement.builder()
				.productId(saved.getId())
				.productName(saved.getName())
				.firmId(saved.getFirmId())
				.movementType(movementType)
				.quantityChange(change)
				.previousStock(prevStock)
				.newStock(newStock)
				.referenceType("MANUAL")
				.referenceId("ADJUSTMENT")
				.note(note != null && !note.trim().isEmpty() ? note.trim() : "Manual stock adjustment (" + mode + ")")
				.createdAt(LocalDateTime.now())
				.build();
		stockMovementRepo.save(movement);

		if (uowTrackingService != null && saved != null) {
			uowTrackingService.recordCompletedOperation(
					"STOCK_ADJUSTMENT",
					saved.getFirmId(),
					com.billing.simple.billsoft.security.TenantContext.getCurrentEmployeeId(),
					"STOCK_MOVEMENT",
					movement.getId() != null ? String.valueOf(movement.getId()) : null,
					null);
		}

		return saved;
	}

	/**
	 * Programmatic stock ledger update for Invoices, Purchase Orders, and Returns.
	 * Preserves ledger invariant: previousStock + actualChange = newStock.
	 * In default strict mode (INVENTORY_ALLOW_NEGATIVE_STOCK = false), deductions
	 * exceeding
	 * available stock throw InsufficientStockException to trigger transaction
	 * rollback.
	 * In negative stock mode (INVENTORY_ALLOW_NEGATIVE_STOCK = true), full
	 * requested quantities
	 * are deducted and a negative stock balance is recorded with a warning audit
	 * trail.
	 */
	@Transactional
	public BigDecimal recordStockMovement(Long productId, Long firmId, String movementType, BigDecimal quantityChange,
			String referenceType, String referenceId, String note) {
		return recordStockMovement(productId, firmId, movementType, quantityChange, referenceType, referenceId, note,
				false);
	}

	@Transactional
	public BigDecimal recordStockMovement(Long productId, Long firmId, String movementType, BigDecimal quantityChange,
			String referenceType, String referenceId, String note, boolean allowNegativeOverride) {
		if (productId == null || quantityChange == null || quantityChange.compareTo(BigDecimal.ZERO) == 0) {
			return BigDecimal.ZERO;
		}

		Long targetFirmId = (firmId != null) ? firmId
				: com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
		Optional<Product> opt = (targetFirmId != null)
				? repo.findByIdAndFirmIdForUpdate(productId, targetFirmId)
				: repo.findByIdForUpdate(productId);
		if (opt.isEmpty()) {
			return BigDecimal.ZERO;
		}

		Product product = opt.get();
		if (entityManager != null && entityManager.contains(product)) {
			try {
				entityManager.refresh(product, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
			} catch (Exception ignored) {
			}
		}

		// Skip stock deduction for service items or products not tracked in inventory
		if ("SERVICE".equalsIgnoreCase(product.getItemType()) || Boolean.FALSE.equals(product.getInInventory())) {
			return BigDecimal.ZERO;
		}

		BigDecimal prevStock = product.getStockQuantity() != null ? product.getStockQuantity() : BigDecimal.ZERO;

		BigDecimal actualChange;
		BigDecimal newStock;
		String movementNote = note;

		if (quantityChange.compareTo(BigDecimal.ZERO) < 0) {
			BigDecimal requestedDeduction = quantityChange.abs();
			boolean allowNegative = allowNegativeOverride || isAllowNegativeStock(targetFirmId);

			if (prevStock.compareTo(requestedDeduction) < 0) {
				if (!allowNegative) {
					throw new InsufficientStockException(
							String.format("Insufficient stock for product '%s' (ID: %d). Available: %s, Requested: %s",
									product.getName(), product.getId(),
									prevStock.stripTrailingZeros().toPlainString(),
									requestedDeduction.stripTrailingZeros().toPlainString()),
							product.getId(),
							product.getName(),
							prevStock,
							requestedDeduction);
				}
				// Negative stock mode: deduct full requested quantity, resulting in negative
				// stock balance
				actualChange = quantityChange;
				newStock = prevStock.subtract(requestedDeduction);
				BigDecimal shortage = requestedDeduction.subtract(prevStock);
				movementNote = (note != null ? note + " " : "")
						+ String.format("[Negative Stock Warning - Shortage: %s, Requested: %s, Resulting Stock: %s]",
								shortage.stripTrailingZeros().toPlainString(),
								requestedDeduction.stripTrailingZeros().toPlainString(),
								newStock.stripTrailingZeros().toPlainString());
			} else {
				actualChange = quantityChange;
				newStock = prevStock.subtract(requestedDeduction);
			}
		} else {
			// Addition / Restoration
			actualChange = quantityChange;
			newStock = prevStock.add(quantityChange);
		}

		product.setStockQuantity(newStock);
		if (newStock.compareTo(BigDecimal.ZERO) > 0) {
			if (product.getStockAlertSnoozedUntil() != null) {
				product.setStockAlertSnoozedUntil(null);
			}
			if (notificationService != null) {
				try {
					notificationService.resolveByEventKey(targetFirmId, "inventory:stock:item:" + product.getId());
				} catch (Exception ignored) {
				}
			}
		}
		repo.save(product);

		if (actualChange.compareTo(BigDecimal.ZERO) != 0) {
			StockMovement movement = StockMovement.builder()
					.productId(product.getId())
					.productName(product.getName())
					.firmId(targetFirmId)
					.movementType(movementType)
					.quantityChange(actualChange)
					.previousStock(prevStock)
					.newStock(newStock)
					.referenceType(referenceType)
					.referenceId(referenceId)
					.note(movementNote)
					.createdAt(LocalDateTime.now())
					.build();
			stockMovementRepo.save(movement);
		}

		return actualChange;
	}

	public List<StockMovement> getStockMovements(Long productId, Long firmId) {
		Long fid = resolveFirmId(firmId);
		if (productId != null) {
			return stockMovementRepo.findByProductIdAndFirmIdOrderByCreatedAtDesc(productId, fid);
		} else {
			return stockMovementRepo.findByFirmIdOrderByCreatedAtDesc(fid);
		}
	}

	public PageResponse<StockMovement> getPaginatedMovements(Long productId, Long firmId, Pageable pageable) {
		Long fid = resolveFirmId(firmId);
		Page<StockMovement> page;
		if (productId != null) {
			page = stockMovementRepo.findByProductIdAndFirmId(productId, fid, pageable);
		} else {
			page = stockMovementRepo.findByFirmId(fid, pageable);
		}
		return PageResponse.of(page);
	}

	public List<String> getCategories(Long firmId) {
		Long fid = resolveFirmId(firmId);
		return repo.findDistinctCategoriesByFirmId(fid);
	}

	public Map<String, Object> getInventorySummary(Long firmId) {
		Long fid = resolveFirmId(firmId);
		List<Product> list = repo.findByFirmId(fid);

		long totalProducts = list.stream().filter(p -> p.getIsArchived() == null || !p.getIsArchived()).count();
		long goodsCount = 0;
		long servicesCount = 0;
		long lowStockCount = 0;
		long outOfStockCount = 0;

		BigDecimal totalRetailValue = BigDecimal.ZERO;
		BigDecimal totalCostValue = BigDecimal.ZERO;
		BigDecimal totalStockUnits = BigDecimal.ZERO;

		BigDecimal totalMarginSum = BigDecimal.ZERO;
		int marginProductCount = 0;

		for (Product p : list) {
			if (Boolean.TRUE.equals(p.getIsArchived())) {
				continue;
			}
			if ("SERVICE".equalsIgnoreCase(p.getItemType())) {
				servicesCount++;
				continue;
			}
			goodsCount++;

			BigDecimal stock = p.getStockQuantity() != null ? p.getStockQuantity() : BigDecimal.ZERO;
			BigDecimal minLevel = p.getMinStockLevel() != null ? p.getMinStockLevel() : new BigDecimal("5.000");
			BigDecimal price = p.getPrice() != null ? p.getPrice() : BigDecimal.ZERO;
			BigDecimal cost = p.getCostPrice() != null ? p.getCostPrice() : BigDecimal.ZERO;

			if (stock.compareTo(BigDecimal.ZERO) <= 0) {
				outOfStockCount++;
			} else if (stock.compareTo(minLevel) <= 0) {
				lowStockCount++;
			}

			if (stock.compareTo(BigDecimal.ZERO) > 0) {
				totalStockUnits = totalStockUnits.add(stock);
				totalRetailValue = totalRetailValue.add(price.multiply(stock));
				totalCostValue = totalCostValue.add(cost.multiply(stock));
			}

			if (price.compareTo(BigDecimal.ZERO) > 0 && cost.compareTo(BigDecimal.ZERO) > 0) {
				BigDecimal margin = price.subtract(cost).divide(price, 4, RoundingMode.HALF_UP)
						.multiply(new BigDecimal("100"));
				totalMarginSum = totalMarginSum.add(margin);
				marginProductCount++;
			}
		}

		BigDecimal avgGrossMargin = marginProductCount > 0
				? totalMarginSum.divide(new BigDecimal(marginProductCount), 1, RoundingMode.HALF_UP)
				: BigDecimal.ZERO;

		Map<String, Object> summary = new HashMap<>();
		summary.put("totalProducts", totalProducts);
		summary.put("goodsCount", goodsCount);
		summary.put("servicesCount", servicesCount);
		summary.put("totalStockUnits", totalStockUnits.setScale(2, RoundingMode.HALF_UP));
		summary.put("lowStockCount", lowStockCount);
		summary.put("outOfStockCount", outOfStockCount);
		summary.put("totalRetailValue", totalRetailValue.setScale(2, RoundingMode.HALF_UP));
		summary.put("totalCostValue", totalCostValue.setScale(2, RoundingMode.HALF_UP));
		summary.put("totalValuationAtCost", totalCostValue.setScale(2, RoundingMode.HALF_UP));
		summary.put("averageGrossMarginPercent", avgGrossMargin);
		summary.put("estimatedMarginPercent", avgGrossMargin);

		return summary;
	}

	public byte[] exportProductsToCsv(Long clientFirmId) {
		Long authoritativeFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
		Long targetFirmId = authoritativeFirmId != null ? authoritativeFirmId : clientFirmId;
		if (targetFirmId == null) {
			throw new com.billing.simple.billsoft.security.TenantSecurityException(
					"Active firm context is required to export products");
		}
		List<Product> products = repo.findByFirmIdAndIsArchivedFalseOrderByNameAsc(targetFirmId);
		StringBuilder csv = new StringBuilder();
		csv.append(
				"Product Name,HSN/SAC Code,Barcode,Category,Item Type,Selling Price,Cost Price,GST %,Stock Quantity,Min Stock Level,Unit,Description,Track in Inventory,SKU\n");
		for (Product p : products) {
			csv.append(escapeCsv(p.getName())).append(",");
			csv.append(escapeCsv(p.getHsnCode() != null ? p.getHsnCode() : "")).append(",");
			csv.append(escapeCsv(p.getBarcode() != null ? p.getBarcode() : "")).append(",");
			csv.append(escapeCsv(p.getCategory() != null ? p.getCategory() : "")).append(",");
			csv.append(escapeCsv(p.getItemType() != null ? p.getItemType() : "GOODS")).append(",");
			csv.append(p.getPrice() != null ? p.getPrice().stripTrailingZeros().toPlainString() : "0").append(",");
			csv.append(p.getCostPrice() != null ? p.getCostPrice().stripTrailingZeros().toPlainString() : "")
					.append(",");
			csv.append(p.getGstPercentage() != null ? p.getGstPercentage().stripTrailingZeros().toPlainString() : "0")
					.append(",");
			csv.append(p.getStockQuantity() != null ? p.getStockQuantity().stripTrailingZeros().toPlainString() : "0")
					.append(",");
			csv.append(p.getMinStockLevel() != null ? p.getMinStockLevel().stripTrailingZeros().toPlainString() : "5")
					.append(",");
			csv.append(escapeCsv(p.getUnit() != null ? p.getUnit() : "pcs")).append(",");
			csv.append(escapeCsv(p.getDescription() != null ? p.getDescription() : "")).append(",");
			csv.append(Boolean.FALSE.equals(p.getInInventory()) ? "No" : "Yes").append(",");
			csv.append(escapeCsv(p.getSku() != null ? p.getSku() : "")).append("\n");
		}
		return csv.toString().getBytes(StandardCharsets.UTF_8);
	}

	public byte[] getProductCsvTemplate() {
		String template = "Product Name,HSN/SAC Code,SKU,Barcode,Category,Item Type,Selling Price,Cost Price,GST %,Initial Stock,Min Stock,Unit,Description\n"
				+ "Sample Product A,84713010,SKU-PROD-001,8901234567890,Electronics,GOODS,25000.00,20000.00,18,10,2,pcs,Sample Goods Item\n"
				+ "Consulting Service,998311,SKU-SRV-002,,Services,SERVICE,5000.00,0.00,18,0,0,hours,Professional Services\n";
		return template.getBytes(StandardCharsets.UTF_8);
	}

	public byte[] getProductXlsxTemplate() {
		return com.billing.simple.billsoft.util.ProductBulkImportUtils.generateXlsxTemplate();
	}

	@Transactional(rollbackFor = Exception.class)
	public ProductImportResponseDto importProductsFromFile(byte[] bytes, String filename, Long clientFirmId) {
		if (bytes == null || bytes.length == 0) {
			throw new IllegalArgumentException(
					"Uploaded file is empty. Please provide a CSV or Excel file containing product data.");
		}

		if (com.billing.simple.billsoft.util.ProductBulkImportUtils.isLegacyXls(bytes, filename)) {
			throw new IllegalArgumentException(
					"Legacy Excel 97-2003 (.xls) format is not supported. Please save the workbook as Excel (.xlsx) or CSV (.csv) and re-upload.");
		}

		if (com.billing.simple.billsoft.util.ProductBulkImportUtils.isZipOrXlsx(bytes, filename)) {
			try {
				return importProductsFromXlsx(bytes, clientFirmId);
			} catch (IllegalArgumentException e) {
				throw e;
			} catch (Exception e) {
				throw new IllegalArgumentException("Failed to parse Excel (.xlsx) file: " + e.getMessage(), e);
			}
		}

		// Detect corrupted/binary unsupported formats (e.g. PDF, image, binary
		// executables)
		if (isBinaryNonText(bytes)) {
			throw new IllegalArgumentException(
					"Unsupported file format. Please upload a valid CSV (.csv) or Excel (.xlsx) file.");
		}

		String csvText = com.billing.simple.billsoft.util.ProductBulkImportUtils.cleanUtf8String(bytes);
		return importProductsFromCsv(csvText, clientFirmId);
	}

	private boolean isBinaryNonText(byte[] bytes) {
		int checkLen = Math.min(bytes.length, 512);
		int nullBytes = 0;
		for (int i = 0; i < checkLen; i++) {
			if (bytes[i] == 0) {
				nullBytes++;
			}
		}
		return nullBytes > 2;
	}

	@Transactional(rollbackFor = Exception.class)
	public ProductImportResponseDto importProductsFromXlsx(byte[] bytes, Long clientFirmId) {
		try {
			List<List<String>> parsedLines = com.billing.simple.billsoft.util.ProductBulkImportUtils.parseXlsx(bytes);
			return processProductsTable(parsedLines, clientFirmId, false);
		} catch (IllegalArgumentException e) {
			throw e;
		} catch (Exception e) {
			throw new IllegalArgumentException("Failed to read Excel worksheet: " + e.getMessage(), e);
		}
	}

	@Transactional(rollbackFor = Exception.class)
	public ProductImportResponseDto importProductsFromCsv(String csvContent, Long clientFirmId) {
		if (csvContent == null || csvContent.trim().isEmpty()) {
			throw new IllegalArgumentException("CSV content is empty");
		}
		List<List<String>> parsedLines = parseCsv(csvContent);
		return processProductsTable(parsedLines, clientFirmId, false);
	}

	@Transactional(rollbackFor = Exception.class)
	public ProductImportResponseDto importProductsFromTable(List<List<String>> parsedLines, Long clientFirmId) {
		return processProductsTable(parsedLines, clientFirmId, false);
	}

	public ProductImportResponseDto previewProductsFromFile(byte[] bytes, String filename, Long clientFirmId) {
		if (bytes == null || bytes.length == 0) {
			throw new IllegalArgumentException(
					"Uploaded file is empty. Please provide a CSV or Excel file containing product data.");
		}
		if (com.billing.simple.billsoft.util.ProductBulkImportUtils.isLegacyXls(bytes, filename)) {
			throw new IllegalArgumentException(
					"Legacy Excel 97-2003 (.xls) format is not supported. Please save the workbook as Excel (.xlsx) or CSV (.csv) and re-upload.");
		}
		if (com.billing.simple.billsoft.util.ProductBulkImportUtils.isZipOrXlsx(bytes, filename)) {
			try {
				List<List<String>> parsedLines = com.billing.simple.billsoft.util.ProductBulkImportUtils
						.parseXlsx(bytes);
				return processProductsTable(parsedLines, clientFirmId, true);
			} catch (IllegalArgumentException e) {
				throw e;
			} catch (Exception e) {
				throw new IllegalArgumentException("Failed to parse Excel (.xlsx) file: " + e.getMessage(), e);
			}
		}
		if (isBinaryNonText(bytes)) {
			throw new IllegalArgumentException(
					"Unsupported file format. Please upload a valid CSV (.csv) or Excel (.xlsx) file.");
		}
		String csvText = com.billing.simple.billsoft.util.ProductBulkImportUtils.cleanUtf8String(bytes);
		return previewProductsFromCsv(csvText, clientFirmId);
	}

	public ProductImportResponseDto previewProductsFromCsv(String csvContent, Long clientFirmId) {
		if (csvContent == null || csvContent.trim().isEmpty()) {
			throw new IllegalArgumentException("CSV content is empty");
		}
		List<List<String>> parsedLines = parseCsv(csvContent);
		return processProductsTable(parsedLines, clientFirmId, true);
	}

	private static final Set<String> SUPPORTED_UNITS = Set.of(
			"pcs", "piece", "pieces", "kg", "g", "gram", "grams",
			"litre", "ltr", "litres", "ml", "m", "meter", "meters",
			"cm", "box", "boxes", "packet", "pkt", "packets",
			"dozen", "ft", "feet", "nos", "set", "sets",
			"hours", "hrs", "days", "month", "mon",
			"roll", "rolls", "bundle", "bundles", "can", "drum",
			"bag", "bags", "pair", "pairs", "sqft", "sqm");

	private static String normalizeUnit(String rawUnit) {
		if (rawUnit == null || rawUnit.trim().isEmpty()) {
			return "pcs";
		}
		String u = rawUnit.trim().toLowerCase();
		switch (u) {
			case "piece":
			case "pieces":
				return "pcs";
			case "gram":
			case "grams":
				return "g";
			case "ltr":
			case "litres":
				return "litre";
			case "meter":
			case "meters":
				return "m";
			case "boxes":
				return "box";
			case "pkt":
			case "packets":
				return "packet";
			case "feet":
				return "ft";
			case "sets":
				return "set";
			case "hrs":
				return "hours";
			case "mon":
				return "month";
			case "rolls":
				return "roll";
			case "bundles":
				return "bundle";
			case "bags":
				return "bag";
			case "pairs":
				return "pair";
			default:
				return rawUnit.trim();
		}
	}

	private static boolean isSupportedUnit(String unit) {
		if (unit == null || unit.trim().isEmpty())
			return true;
		return SUPPORTED_UNITS.contains(unit.trim().toLowerCase());
	}

	private static class ParseResult<T> {
		final T value;
		final boolean hasError;

		ParseResult(T value, boolean hasError) {
			this.value = value;
			this.hasError = hasError;
		}
	}

	private ParseResult<BigDecimal> parseNumeric(String str, BigDecimal defaultVal) {
		if (str == null || str.trim().isEmpty()) {
			return new ParseResult<>(defaultVal, false);
		}
		String clean = str.trim().replace(",", "");
		try {
			return new ParseResult<>(new BigDecimal(clean), false);
		} catch (Exception e) {
			return new ParseResult<>(defaultVal, true);
		}
	}

	private ProductImportResponseDto processProductsTable(List<List<String>> parsedLines, Long clientFirmId,
			boolean isPreview) {
		Long authoritativeFirmId = com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId();
		if (authoritativeFirmId != null && clientFirmId != null && !authoritativeFirmId.equals(clientFirmId)) {
			throw new com.billing.simple.billsoft.security.TenantSecurityException(
					"Cross-firm product import prohibited");
		}
		Long targetFirmId = authoritativeFirmId != null ? authoritativeFirmId : clientFirmId;
		if (targetFirmId == null) {
			throw new com.billing.simple.billsoft.security.TenantSecurityException(
					"Active firm context is required to import products");
		}
		if (parsedLines == null || parsedLines.isEmpty()) {
			throw new IllegalArgumentException("No data rows found in uploaded file");
		}

		List<String> firstRow = parsedLines.get(0);
		boolean hasHeader = isHeaderRow(firstRow);
		Map<String, Integer> colMap = hasHeader ? mapHeaders(firstRow) : getDefaultColMap();
		int startIdx = hasHeader ? 1 : 0;

		if (hasHeader && parsedLines.size() <= 1) {
			throw new IllegalArgumentException("The file contains headers but no product data rows to import");
		}

		List<ProductBulkRowDto> bulkRows = new ArrayList<>();
		List<Product> previewProducts = new ArrayList<>();
		List<String> warnings = new ArrayList<>();
		List<String> errors = new ArrayList<>();
		int skippedCount = 0;
		boolean legacySkuWithoutHsn = hasHeader && colMap.containsKey("sku") && !colMap.containsKey("hsn");

		Set<String> batchSkus = new HashSet<>();
		Set<String> batchBarcodes = new HashSet<>();
		Set<String> batchNamesWithoutIdentifiers = new HashSet<>();

		for (int i = startIdx; i < parsedLines.size(); i++) {
			List<String> cols = parsedLines.get(i);
			int rowNum = i + 1; // 1-based spreadsheet row number

			// Check if row is completely empty
			boolean isRowBlank = true;
			for (String cell : cols) {
				if (cell != null && !cell.trim().isEmpty()) {
					isRowBlank = false;
					break;
				}
			}
			if (isRowBlank) {
				skippedCount++;
				continue;
			}

			boolean rowHasError = false;

			String name = getColVal(cols, colMap, "name");
			if (name == null || name.trim().isEmpty()) {
				errors.add("Row " + rowNum + ": Product name is required");
				rowHasError = true;
			}

			String hsn = getColVal(cols, colMap, "hsn");
			String sku = getColVal(cols, colMap, "sku");

			hsn = (hsn != null && !hsn.trim().isEmpty()) ? hsn.trim() : null;
			sku = (sku != null && !sku.trim().isEmpty()) ? sku.trim() : null;

			if (legacySkuWithoutHsn && sku != null) {
				warnings.add("Row " + rowNum + " ('" + (name != null ? name.trim() : "Unknown")
						+ "'): Preserved legacy SKU '" + sku + "' without automatic assignment as HSN/SAC code.");
			}

			String barcode = getColVal(cols, colMap, "barcode");
			barcode = (barcode != null && !barcode.trim().isEmpty()) ? barcode.trim() : null;

			if (sku != null) {
				String skuLower = sku.toLowerCase();
				if (batchSkus.contains(skuLower)) {
					errors.add("Row " + rowNum + ": Duplicate SKU in batch: '" + sku + "'");
					rowHasError = true;
				} else {
					batchSkus.add(skuLower);
					if (repo.existsByFirmIdAndSku(targetFirmId, sku)) {
						errors.add("Row " + rowNum + ": Product with SKU '" + sku + "' already exists for this firm");
						rowHasError = true;
					}
				}
			}

			if (barcode != null) {
				String barcodeLower = barcode.toLowerCase();
				if (batchBarcodes.contains(barcodeLower)) {
					errors.add("Row " + rowNum + ": Duplicate Barcode in batch: '" + barcode + "'");
					rowHasError = true;
				} else {
					batchBarcodes.add(barcodeLower);
					if (repo.existsByFirmIdAndBarcode(targetFirmId, barcode)) {
						errors.add("Row " + rowNum + ": Product with Barcode '" + barcode
								+ "' already exists for this firm");
						rowHasError = true;
					}
				}
			}

			if (sku == null && barcode == null && name != null && !name.trim().isEmpty()) {
				String nameLower = name.trim().toLowerCase();
				if (batchNamesWithoutIdentifiers.contains(nameLower)) {
					errors.add("Row " + rowNum + ": Duplicate product name in batch: '" + name.trim()
							+ "' (please assign unique SKUs or distinct names)");
					rowHasError = true;
				} else {
					batchNamesWithoutIdentifiers.add(nameLower);
				}
			}

			String category = getColVal(cols, colMap, "category");
			category = (category != null && !category.trim().isEmpty()) ? category.trim() : null;

			String rawItemType = getColVal(cols, colMap, "itemtype");
			String itemType = "GOODS";
			if (rawItemType != null && !rawItemType.trim().isEmpty()) {
				String it = rawItemType.trim().toUpperCase();
				if (!"GOODS".equals(it) && !"SERVICE".equals(it)) {
					errors.add("Row " + rowNum + ": Invalid Item Type '" + rawItemType.trim()
							+ "'. Must be 'GOODS' or 'SERVICE'");
					rowHasError = true;
				} else {
					itemType = it;
				}
			}

			String rawUnit = getColVal(cols, colMap, "unit");
			if (rawUnit != null && !rawUnit.trim().isEmpty() && !isSupportedUnit(rawUnit)) {
				errors.add("Row " + rowNum + ": Unknown or unsupported unit '" + rawUnit.trim()
						+ "'. Supported units: pcs, kg, g, litre, ml, m, cm, box, dozen, ft, nos, set, hours, days");
				rowHasError = true;
			}
			String unit = normalizeUnit(rawUnit);

			String desc = getColVal(cols, colMap, "description");
			desc = (desc != null && !desc.trim().isEmpty()) ? desc.trim() : null;

			String rawPrice = getColVal(cols, colMap, "price");
			ParseResult<BigDecimal> priceRes = parseNumeric(rawPrice, BigDecimal.ZERO);
			BigDecimal price = priceRes.value;
			if (priceRes.hasError) {
				errors.add("Row " + rowNum + ": Invalid selling price '" + rawPrice.trim()
						+ "'. Must be a valid numeric amount");
				rowHasError = true;
			} else if (price.compareTo(BigDecimal.ZERO) < 0) {
				errors.add("Row " + rowNum + ": Selling price cannot be negative");
				rowHasError = true;
			}

			String rawCostPrice = getColVal(cols, colMap, "costprice");
			ParseResult<BigDecimal> costRes = parseNumeric(rawCostPrice, null);
			BigDecimal costPrice = costRes.value;
			if (costRes.hasError) {
				errors.add("Row " + rowNum + ": Invalid cost price '" + rawCostPrice.trim()
						+ "'. Must be a valid numeric amount");
				rowHasError = true;
			} else if (costPrice != null && costPrice.compareTo(BigDecimal.ZERO) < 0) {
				errors.add("Row " + rowNum + ": Cost price cannot be negative");
				rowHasError = true;
			}

			String rawGst = getColVal(cols, colMap, "gst");
			ParseResult<BigDecimal> gstRes = parseNumeric(rawGst, BigDecimal.ZERO);
			BigDecimal gst = gstRes.value;
			if (gstRes.hasError) {
				errors.add("Row " + rowNum + ": Invalid GST percentage '" + rawGst.trim()
						+ "'. Must be a valid numeric percentage between 0 and 100");
				rowHasError = true;
			} else if (gst.compareTo(BigDecimal.ZERO) < 0 || gst.compareTo(new BigDecimal("100.00")) > 0) {
				errors.add("Row " + rowNum + ": GST percentage must be between 0 and 100");
				rowHasError = true;
			}

			String rawInitStock = getColVal(cols, colMap, "initialstock");
			ParseResult<BigDecimal> initStockRes = parseNumeric(rawInitStock, BigDecimal.ZERO);
			BigDecimal initStock = initStockRes.value;
			if (initStockRes.hasError) {
				errors.add("Row " + rowNum + ": Invalid initial stock quantity '" + rawInitStock.trim()
						+ "'. Must be a valid numeric quantity");
				rowHasError = true;
			} else if (initStock.compareTo(BigDecimal.ZERO) < 0) {
				errors.add("Row " + rowNum + ": Initial stock cannot be negative");
				rowHasError = true;
			}

			String rawMinStock = getColVal(cols, colMap, "minstock");
			ParseResult<BigDecimal> minStockRes = parseNumeric(rawMinStock, new BigDecimal("5.000"));
			BigDecimal minStock = minStockRes.value;
			if (minStockRes.hasError) {
				errors.add("Row " + rowNum + ": Invalid minimum stock level '" + rawMinStock.trim()
						+ "'. Must be a valid numeric quantity");
				rowHasError = true;
			} else if (minStock.compareTo(BigDecimal.ZERO) < 0) {
				errors.add("Row " + rowNum + ": Minimum stock level cannot be negative");
				rowHasError = true;
			}

			String trackInvStr = getColVal(cols, colMap, "trackininventory");
			boolean inInventory = trackInvStr == null
					|| !("no".equalsIgnoreCase(trackInvStr.trim()) || "false".equalsIgnoreCase(trackInvStr.trim()));

			if (!rowHasError) {
				ProductBulkRowDto rowDto = ProductBulkRowDto.builder()
						.name(name.trim())
						.hsnCode(hsn)
						.sku(sku)
						.barcode(barcode)
						.category(category)
						.itemType(itemType)
						.unit(unit)
						.description(desc)
						.price(price)
						.costPrice(costPrice)
						.gstPercentage(gst)
						.initialStock(initStock)
						.minStockLevel(minStock)
						.inInventory(inInventory)
						.rowNumber(rowNum)
						.build();

				bulkRows.add(rowDto);

				previewProducts.add(Product.builder()
						.firmId(targetFirmId)
						.name(name.trim())
						.hsnCode(hsn)
						.sku(sku)
						.barcode(barcode)
						.category(category)
						.itemType(itemType)
						.unit(unit)
						.description(desc)
						.price(price)
						.costPrice(costPrice)
						.gstPercentage(gst)
						.stockQuantity(initStock)
						.minStockLevel(minStock)
						.inInventory(inInventory)
						.isArchived(false)
						.build());
			}
		}

		if (isPreview) {
			return ProductImportResponseDto.builder()
					.totalRows(bulkRows.size() + errors.size() + skippedCount)
					.importedCount(bulkRows.size())
					.skippedCount(skippedCount)
					.failedCount(errors.size())
					.products(previewProducts)
					.warnings(warnings)
					.errors(errors)
					.build();
		}

		if (!errors.isEmpty()) {
			throw new IllegalArgumentException(
					"Import failed with " + errors.size() + " validation error(s):\n" + String.join("\n", errors));
		}

		if (bulkRows.isEmpty()) {
			throw new IllegalArgumentException("No valid product rows found to import");
		}

		List<Product> saved = createBulk(bulkRows, targetFirmId);
		return ProductImportResponseDto.builder()
				.totalRows(bulkRows.size() + skippedCount)
				.importedCount(saved.size())
				.skippedCount(skippedCount)
				.failedCount(0)
				.products(saved)
				.warnings(warnings)
				.errors(Collections.emptyList())
				.build();
	}

	private boolean isHeaderRow(List<String> row) {
		for (String c : row) {
			String norm = normalizeHeader(c);
			if (norm.equals("name") || norm.equals("productname") || norm.equals("itemname")
					|| norm.equals("product") || norm.equals("item")
					|| norm.equals("hsnsaccode") || norm.equals("hsncode") || norm.equals("hsn")
					|| norm.equals("sac") || norm.equals("saccode")
					|| norm.equals("sku") || norm.equals("price") || norm.equals("sellingprice")
					|| norm.equals("rate")) {
				return true;
			}
		}
		return false;
	}

	private String normalizeHeader(String h) {
		if (h == null)
			return "";
		return h.toLowerCase().replaceAll("[^a-z0-9]", "");
	}

	private Map<String, Integer> mapHeaders(List<String> headers) {
		Map<String, Integer> map = new HashMap<>();
		for (int i = 0; i < headers.size(); i++) {
			String norm = normalizeHeader(headers.get(i));
			if (norm.equals("name") || norm.equals("productname") || norm.equals("itemname") || norm.equals("product")
					|| norm.equals("item") || norm.equals("title") || norm.equals("itemdescription")
					|| norm.equals("descriptionandsku")) {
				map.putIfAbsent("name", i);
			} else if (norm.equals("hsnsaccode") || norm.equals("hsnsac") || norm.equals("hsncode")
					|| norm.equals("saccode") || norm.equals("hsn") || norm.equals("sac") || norm.equals("hsnsaccodes")
					|| norm.equals("hsntaxcode")) {
				map.putIfAbsent("hsn", i);
			} else if (norm.equals("sku") || norm.equals("skucode") || norm.equals("itemcode")) {
				map.putIfAbsent("sku", i);
			} else if (norm.equals("barcode") || norm.equals("barcodenumber") || norm.equals("upc")
					|| norm.equals("ean")) {
				map.putIfAbsent("barcode", i);
			} else if (norm.equals("category") || norm.equals("group") || norm.equals("productcategory")) {
				map.putIfAbsent("category", i);
			} else if (norm.equals("itemtype") || norm.equals("type")) {
				map.putIfAbsent("itemtype", i);
			} else if (norm.equals("sellingprice") || norm.equals("price") || norm.equals("rate")
					|| norm.equals("baseprice") || norm.equals("unitprice") || norm.equals("mrp")) {
				map.putIfAbsent("price", i);
			} else if (norm.equals("costprice") || norm.equals("purchaseprice") || norm.equals("cost")
					|| norm.equals("buyprice")) {
				map.putIfAbsent("costprice", i);
			} else if (norm.equals("gst") || norm.equals("gstpercent") || norm.equals("gstpercentage")
					|| norm.equals("tax") || norm.equals("taxpercent") || norm.equals("taxrate")) {
				map.putIfAbsent("gst", i);
			} else if (norm.equals("initialstock") || norm.equals("openingstock") || norm.equals("stockquantity")
					|| norm.equals("stock") || norm.equals("quantity") || norm.equals("qty")) {
				map.putIfAbsent("initialstock", i);
			} else if (norm.equals("minstocklevel") || norm.equals("minstock") || norm.equals("minimumstock")
					|| norm.equals("alertstock")) {
				map.putIfAbsent("minstock", i);
			} else if (norm.equals("unit") || norm.equals("uom") || norm.equals("unitofmeasure")) {
				map.putIfAbsent("unit", i);
			} else if (norm.equals("description") || norm.equals("desc") || norm.equals("notes")) {
				map.putIfAbsent("description", i);
			} else if (norm.equals("trackininventory") || norm.equals("ininventory") || norm.equals("trackstock")) {
				map.putIfAbsent("trackininventory", i);
			}
		}
		return map;
	}

	private Map<String, Integer> getDefaultColMap() {
		Map<String, Integer> map = new HashMap<>();
		map.put("name", 0);
		map.put("hsn", 1);
		map.put("barcode", 2);
		map.put("category", 3);
		map.put("price", 4);
		map.put("costprice", 5);
		map.put("gst", 6);
		map.put("initialstock", 7);
		map.put("minstock", 8);
		map.put("unit", 9);
		map.put("itemtype", 10);
		map.put("description", 11);
		return map;
	}

	private String getColVal(List<String> cols, Map<String, Integer> map, String key) {
		Integer idx = map.get(key);
		if (idx != null && idx < cols.size()) {
			return cols.get(idx);
		}
		return null;
	}

	private BigDecimal parseDecimal(String str, BigDecimal defaultVal) {
		if (str == null || str.trim().isEmpty())
			return defaultVal;
		try {
			return new BigDecimal(str.trim().replaceAll("[^0-9.-]", ""));
		} catch (Exception e) {
			return defaultVal;
		}
	}

	private String escapeCsv(String val) {
		if (val == null)
			return "";
		if (val.contains(",") || val.contains("\"") || val.contains("\n") || val.contains("\r")) {
			return "\"" + val.replace("\"", "\"\"") + "\"";
		}
		return val;
	}

	public static List<List<String>> parseCsv(String text) {
		return com.billing.simple.billsoft.util.ProductBulkImportUtils.parseCsv(text);
	}

	@Transactional
	public Product snoozeStockAlert(Long productId, Long requestedFirmId, int days) {
		Long firmId = resolveFirmId(requestedFirmId);
		Product p = (firmId != null)
				? repo.findByIdAndFirmId(productId, firmId)
						.orElseThrow(() -> new IllegalArgumentException("Product not found with id " + productId))
				: repo.findById(productId)
						.orElseThrow(() -> new IllegalArgumentException("Product not found with id " + productId));
		int effectiveDays = days > 0 ? days : 7;
		LocalDateTime expiry = LocalDateTime.now().plusDays(effectiveDays);
		p.setStockAlertSnoozedUntil(expiry);
		p.setUpdatedAt(LocalDateTime.now());
		Product saved = repo.save(p);

		if (notificationService != null) {
			try {
				notificationService.resolveByEventKey(p.getFirmId(), "inventory:stock:item:" + p.getId(),
						NotificationStatus.SNOOZED);
			} catch (Exception ignored) {
			}
		}
		return saved;
	}
}
