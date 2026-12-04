package com.billing.simple.billsoft.controllers;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import com.billing.simple.billsoft.dtos.SmartDiscoveryResponse;
import com.billing.simple.billsoft.entities.Product;
import com.billing.simple.billsoft.entities.StockMovement;
import com.billing.simple.billsoft.service.ProductService;

@RestController
@RequestMapping("/api/products")
@CrossOrigin
public class ProductController {

	private final ProductService service;

	public ProductController(ProductService service) {
		this.service = service;
	}

	@PostMapping
	public ResponseEntity<Product> create(@RequestBody Product product) {
		return ResponseEntity.ok(service.create(product));
	}

	@GetMapping(value = "/export/csv", produces = "text/csv")
	public ResponseEntity<byte[]> exportCsv(@RequestParam(required = false) Long firmId) {
		byte[] csv = service.exportProductsToCsv(firmId);
		return ResponseEntity.ok()
				.header(org.springframework.http.HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"products.csv\"")
				.body(csv);
	}

	@GetMapping(value = "/template/csv", produces = "text/csv")
	public ResponseEntity<byte[]> downloadTemplateCsv() {
		byte[] csv = service.getProductCsvTemplate();
		return ResponseEntity.ok()
				.header(org.springframework.http.HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"products_template.csv\"")
				.body(csv);
	}

	@GetMapping(value = "/template/xlsx", produces = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
	public ResponseEntity<byte[]> downloadTemplateXlsx() {
		byte[] xlsx = service.getProductXlsxTemplate();
		return ResponseEntity.ok()
				.header(org.springframework.http.HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"products_template.xlsx\"")
				.body(xlsx);
	}

	@PostMapping(value = {"/import/csv", "/import"})
	public ResponseEntity<com.billing.simple.billsoft.dtos.ProductImportResponseDto> importCsv(
			@RequestParam(value = "file", required = false) org.springframework.web.multipart.MultipartFile file,
			@RequestBody(required = false) String rawBody,
			@RequestParam(required = false) Long firmId) {
		if (file != null && !file.isEmpty()) {
			try {
				byte[] bytes = file.getBytes();
				return ResponseEntity.ok(service.importProductsFromFile(bytes, file.getOriginalFilename(), firmId));
			} catch (java.io.IOException e) {
				throw new IllegalArgumentException("Failed to read uploaded file: " + e.getMessage());
			}
		} else if (rawBody != null && !rawBody.trim().isEmpty()) {
			String trimmed = rawBody.trim();
			String csvContent = trimmed;
			if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
				try {
					com.fasterxml.jackson.databind.JsonNode node = new com.fasterxml.jackson.databind.ObjectMapper().readTree(trimmed);
					if (node.has("csv")) {
						csvContent = node.get("csv").asText();
					} else if (node.has("content")) {
						csvContent = node.get("content").asText();
					}
				} catch (Exception ignored) {}
			}
			return ResponseEntity.ok(service.importProductsFromCsv(csvContent, firmId));
		} else {
			throw new IllegalArgumentException("CSV or Excel content or file is required for product import");
		}
	}

	@PostMapping(value = {"/import/preview"})
	public ResponseEntity<com.billing.simple.billsoft.dtos.ProductImportResponseDto> previewImport(
			@RequestParam(value = "file", required = false) org.springframework.web.multipart.MultipartFile file,
			@RequestBody(required = false) String rawBody,
			@RequestParam(required = false) Long firmId) {
		if (file != null && !file.isEmpty()) {
			try {
				byte[] bytes = file.getBytes();
				return ResponseEntity.ok(service.previewProductsFromFile(bytes, file.getOriginalFilename(), firmId));
			} catch (java.io.IOException e) {
				throw new IllegalArgumentException("Failed to read uploaded file: " + e.getMessage());
			}
		} else if (rawBody != null && !rawBody.trim().isEmpty()) {
			String trimmed = rawBody.trim();
			String csvContent = trimmed;
			if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
				try {
					com.fasterxml.jackson.databind.JsonNode node = new com.fasterxml.jackson.databind.ObjectMapper().readTree(trimmed);
					if (node.has("csv")) {
						csvContent = node.get("csv").asText();
					} else if (node.has("content")) {
						csvContent = node.get("content").asText();
					}
				} catch (Exception ignored) {}
			}
			return ResponseEntity.ok(service.previewProductsFromCsv(csvContent, firmId));
		} else {
			throw new IllegalArgumentException("CSV or Excel content or file is required for product import preview");
		}
	}

	@PostMapping("/bulk")
	public ResponseEntity<List<Product>> createBulk(
			@RequestBody List<com.billing.simple.billsoft.dtos.ProductBulkRowDto> rows,
			@RequestParam(required = false) Long firmId) {
		return ResponseEntity.ok(service.createBulk(rows, firmId));
	}

	@PostMapping("/bulk-deletion-preview")
	public ResponseEntity<Map<String, Object>> previewBulkDeletion(
			@RequestBody Map<String, Object> body,
			@RequestParam(required = false) Long firmId) {
		List<Long> productIds = new java.util.ArrayList<>();
		Object rawIds = body != null ? body.get("productIds") : null;
		if (rawIds instanceof List<?>) {
			for (Object item : (List<?>) rawIds) {
				if (item != null) {
					productIds.add(Long.valueOf(item.toString()));
				}
			}
		}
		return ResponseEntity.ok(service.previewBulkDeletion(productIds, firmId));
	}

	@PostMapping("/archive-conflicts")
	public ResponseEntity<Map<String, Object>> inspectArchiveConflicts(
			@RequestBody Map<String, Object> body,
			@RequestParam(required = false) Long firmId) {
		List<Long> productIds = new java.util.ArrayList<>();
		Object rawIds = body != null ? body.get("productIds") : null;
		if (rawIds instanceof List<?>) {
			for (Object item : (List<?>) rawIds) {
				if (item != null) {
					productIds.add(Long.valueOf(item.toString()));
				}
			}
		}
		return ResponseEntity.ok(service.inspectArchiveConflicts(productIds, firmId));
	}

	@PostMapping("/resolve-archive-conflicts")
	@SuppressWarnings("unchecked")
	public ResponseEntity<Map<String, Object>> resolveArchiveConflicts(
			@RequestBody Map<String, Object> body,
			@RequestParam(required = false) Long firmId) {
		List<Map<String, Object>> resolutions = body != null && body.get("resolutions") instanceof List<?>
				? (List<Map<String, Object>>) body.get("resolutions")
				: java.util.Collections.emptyList();
		return ResponseEntity.ok(service.resolveArchiveConflicts(resolutions, firmId));
	}

	@PutMapping("/bulk")
	public ResponseEntity<com.billing.simple.billsoft.dtos.ProductBulkUpdateResponseDto> updateBulk(
			@RequestBody com.fasterxml.jackson.databind.JsonNode body,
			@RequestParam(required = false) Long firmId) {
		com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();
		mapper.findAndRegisterModules();
		if (body.isArray()) {
			java.util.List<com.billing.simple.billsoft.dtos.ProductBulkUpdateItemDto> rows = mapper.convertValue(
					body, new com.fasterxml.jackson.core.type.TypeReference<java.util.List<com.billing.simple.billsoft.dtos.ProductBulkUpdateItemDto>>() {});
			return ResponseEntity.ok(service.updateBulk(rows, firmId));
		}
		if (body.isObject()) {
			java.util.List<com.billing.simple.billsoft.dtos.ProductBulkUpdateItemDto> rows = body.has("updates") && body.get("updates").isArray()
					? mapper.convertValue(body.get("updates"), new com.fasterxml.jackson.core.type.TypeReference<java.util.List<com.billing.simple.billsoft.dtos.ProductBulkUpdateItemDto>>() {})
					: java.util.Collections.emptyList();
			java.util.List<Long> deleteIds = body.has("deleteIds") && body.get("deleteIds").isArray()
					? mapper.convertValue(body.get("deleteIds"), new com.fasterxml.jackson.core.type.TypeReference<java.util.List<Long>>() {})
					: java.util.Collections.emptyList();
			java.util.List<Long> archiveFallbackIds = body.has("archiveFallbackIds") && body.get("archiveFallbackIds").isArray()
					? mapper.convertValue(body.get("archiveFallbackIds"), new com.fasterxml.jackson.core.type.TypeReference<java.util.List<Long>>() {})
					: java.util.Collections.emptyList();
			if (!deleteIds.isEmpty() || !archiveFallbackIds.isEmpty()) {
				return ResponseEntity.ok(service.applyBulkOperations(rows, deleteIds, archiveFallbackIds, firmId));
			}
			if (body.has("updates") && body.get("updates").isArray()) {
				return ResponseEntity.ok(service.updateBulk(rows, firmId));
			}
		}
		throw new IllegalArgumentException("Invalid bulk update payload: expected array or object with 'updates'/'deleteIds'");
	}

	@GetMapping
	public ResponseEntity<?> getAll(
			@RequestParam(required = false) Long firmId,
			@RequestParam(required = false) Boolean inInventory,
			@RequestParam(required = false) Boolean all,
			@RequestParam(required = false) String search,
			@RequestParam(required = false) Integer page,
			@RequestParam(required = false) Integer size) {
		if (page != null || size != null) {
			org.springframework.data.domain.Pageable pageable = com.billing.simple.billsoft.util.PaginationUtils.createDefaultTransactionPageRequest(
					page != null ? page : 0, size != null ? size : 25, "name");
			return ResponseEntity.ok(service.getPaginatedProducts(firmId, search, pageable));
		}
		if (Boolean.TRUE.equals(all)) {
			return ResponseEntity.ok(service.getAllProducts(firmId));
		}
		if (Boolean.FALSE.equals(inInventory)) {
			return ResponseEntity.ok(service.getUnimportedProducts(firmId));
		}
		return ResponseEntity.ok(service.getAll(firmId, inInventory != null ? inInventory : true));
	}

	@GetMapping("/search")
	public ResponseEntity<List<Product>> searchProducts(
			@RequestParam(value = "q", required = false) String query,
			@RequestParam(value = "firmId", required = false) Long firmParam,
			@RequestHeader(value = "X-Firm-Id", required = false) Long firmHeader) {
		Long firmId = firmHeader != null ? firmHeader : (firmParam != null ? firmParam : com.billing.simple.billsoft.security.TenantContext.getCurrentFirmId());
		return ResponseEntity.ok(service.searchProducts(firmId, query));
	}

	@GetMapping("/unimported")
	public ResponseEntity<List<Product>> getUnimported(@RequestParam(required = false) Long firmId) {
		return ResponseEntity.ok(service.getUnimportedProducts(firmId));
	}

	@PostMapping("/{id}/import-to-inventory")
	public ResponseEntity<Product> importToInventory(@PathVariable Long id) {
		Product imported = service.importToInventory(id);
		if (imported == null) {
			return ResponseEntity.notFound().build();
		}
		return ResponseEntity.ok(imported);
	}

	@GetMapping("/summary")
	public ResponseEntity<Map<String, Object>> getSummary(@RequestParam(required = false) Long firmId) {
		return ResponseEntity.ok(service.getInventorySummary(firmId));
	}

	@GetMapping("/categories")
	public ResponseEntity<List<String>> getCategories(@RequestParam(required = false) Long firmId) {
		return ResponseEntity.ok(service.getCategories(firmId));
	}

	@GetMapping("/smart-discovery")
	public ResponseEntity<SmartDiscoveryResponse> getSmartDiscovery(
			@RequestParam(required = false) Long firmId,
			@RequestParam(required = false, defaultValue = "90") Integer days) {
		return ResponseEntity.ok(service.getSmartDiscovery(firmId, days));
	}

	@GetMapping("/favorites")
	public ResponseEntity<List<Long>> getFavorites(@RequestParam(required = false) Long firmId) {
		return ResponseEntity.ok(service.getFavorites(firmId));
	}

	@PostMapping("/favorites/{productId}/toggle")
	public ResponseEntity<List<Long>> toggleFavorite(
			@PathVariable Long productId,
			@RequestParam(required = false) Long firmId) {
		return ResponseEntity.ok(service.toggleFavorite(productId, firmId));
	}

	@PostMapping("/favorites")
	public ResponseEntity<List<Long>> updateFavorites(
			@RequestBody List<Long> favoriteIds,
			@RequestParam(required = false) Long firmId) {
		return ResponseEntity.ok(service.updateFavorites(favoriteIds, firmId));
	}

	@GetMapping("/movements")
	public ResponseEntity<?> getAllMovements(
			@RequestParam(required = false) Long firmId,
			@RequestParam(required = false) Integer page,
			@RequestParam(required = false) Integer size) {
		if (page != null || size != null) {
			org.springframework.data.domain.Pageable pageable = com.billing.simple.billsoft.util.PaginationUtils.createDefaultTransactionPageRequest(
					page != null ? page : 0, size != null ? size : 25, "createdAt");
			return ResponseEntity.ok(service.getPaginatedMovements(null, firmId, pageable));
		}
		return ResponseEntity.ok(service.getStockMovements(null, firmId));
	}

	@GetMapping("/{id}")
	public ResponseEntity<Product> getById(@PathVariable Long id) {
		Product p = service.getById(id);
		if (p == null)
			return ResponseEntity.notFound().build();
		return ResponseEntity.ok(p);
	}

	@PutMapping("/{id}")
	public ResponseEntity<Product> update(@PathVariable Long id, @RequestBody Product product) {
		Product updated = service.update(id, product);
		if (updated == null)
			return ResponseEntity.notFound().build();
		return ResponseEntity.ok(updated);
	}

	@PostMapping("/{id}/adjust-stock")
	public ResponseEntity<Product> adjustStock(@PathVariable Long id, @RequestBody Map<String, Object> req) {
		BigDecimal qty = BigDecimal.ZERO;
		if (req.get("quantity") != null) {
			try {
				qty = new BigDecimal(req.get("quantity").toString());
			} catch (Exception ignored) { }
		}
		String mode = req.get("mode") != null ? req.get("mode").toString() : "SET";
		String note = req.get("note") != null ? req.get("note").toString() : "";

		Product updated = service.adjustStock(id, qty, mode, note);
		if (updated == null) {
			return ResponseEntity.notFound().build();
		}
		return ResponseEntity.ok(updated);
	}

	@GetMapping("/{id}/movements")
	public ResponseEntity<?> getProductMovements(
			@PathVariable Long id,
			@RequestParam(required = false) Long firmId,
			@RequestParam(required = false) Integer page,
			@RequestParam(required = false) Integer size) {
		if (page != null || size != null) {
			org.springframework.data.domain.Pageable pageable = com.billing.simple.billsoft.util.PaginationUtils.createDefaultTransactionPageRequest(
					page != null ? page : 0, size != null ? size : 25, "createdAt");
			return ResponseEntity.ok(service.getPaginatedMovements(id, firmId, pageable));
		}
		return ResponseEntity.ok(service.getStockMovements(id, firmId));
	}

	@GetMapping("/archived")
	public ResponseEntity<List<Product>> getArchived(@RequestParam(required = false) Long firmId) {
		return ResponseEntity.ok(service.listArchived(firmId));
	}

	@PostMapping("/{id}/archive")
	public ResponseEntity<Product> archiveProduct(
			@PathVariable Long id,
			@RequestBody(required = false) Map<String, Object> body) {
		String reason = (body != null && body.get("reason") != null) ? body.get("reason").toString() : "Archived by user";
		return ResponseEntity.ok(service.archive(id, reason));
	}

	@PostMapping("/{id}/restore")
	public ResponseEntity<Product> restoreProduct(@PathVariable Long id) {
		return ResponseEntity.ok(service.restore(id));
	}

	@PostMapping("/{id}/snooze-stock-warning")
	public ResponseEntity<Product> snoozeStockWarning(
			@PathVariable Long id,
			@RequestParam(required = false, defaultValue = "7") int days,
			@RequestParam(required = false) Long firmId) {
		return ResponseEntity.ok(service.snoozeStockAlert(id, firmId, days));
	}

	@DeleteMapping("/{id}")
	public ResponseEntity<Void> delete(@PathVariable Long id) {
		boolean removed = service.delete(id);
		if (!removed)
			return ResponseEntity.notFound().build();
		return ResponseEntity.noContent().build();
	}
}
