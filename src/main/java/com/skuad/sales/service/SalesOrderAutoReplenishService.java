package com.skuad.sales.service;

import com.skuad.sales.client.inventory.InventoryWarehouseClient;
import com.skuad.sales.client.inventory.InventoryWarehouseClient.SupplyWarehouse;
import com.skuad.sales.client.inventory.InventoryWarehouseClient.WarehouseDetails;
import com.skuad.sales.client.inventory.InventoryWarehouseClient.WarehouseLookupUnavailableException;
import com.skuad.sales.client.item.ItemLookupClient.LookupItem;
import com.skuad.sales.dto.SalesOrderAutoReplenishRequest;
import com.skuad.sales.dto.SalesOrderAutoReplenishResponse;
import com.skuad.sales.entity.SalesOrderUrgency;
import com.skuad.sales.repository.SalesOrderAutoReplenishResultRepository;
import com.skuad.sales.repository.SalesOrderRepository;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

@Service
@Profile("postgres")
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class SalesOrderAutoReplenishService {

    private static final ZoneId SEOUL_ZONE = ZoneId.of("Asia/Seoul");
    private static final String LOCK_SQL =
            "SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(?, 0))";

    private final JdbcTemplate jdbcTemplate;
    private final SalesOrderAutoReplenishResultRepository resultRepository;
    private final SalesOrderRepository salesOrderRepository;
    private final JsonMapper jsonMapper;
    private final SalesOrderService salesOrderService;
    private final Optional<InventoryWarehouseClient> inventoryWarehouseClient;

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public SalesOrderAutoReplenishResponse receiveAutoReplenish(SalesOrderAutoReplenishRequest request) {
        Optional<SalesOrderAutoReplenishResponse> original = findOriginalResponseForUpdate(request);
        if (original.isPresent()) {
            return original.get();
        }

        String warehouseCode = request.warehouseCode().strip().toUpperCase(Locale.ROOT);
        String supplyCode = requireActiveSupplyWarehouse(warehouseCode);
        LookupItem item = requireActiveItem(request.sku());

        Optional<String> existing = findInProgressOrderForUpdate(warehouseCode, request.sku());
        SalesOrderAutoReplenishResponse response = existing
                .map(soNumber -> new SalesOrderAutoReplenishResponse(soNumber, false))
                .orElseGet(() -> createAutoReplenishOrder(request, warehouseCode, supplyCode, item));

        int inserted = resultRepository.insertIfAbsent(
                request.usageNo(), jsonMapper.writeValueAsString(request),
                response.soNumber(), response.created());
        if (inserted != 1) {
            throw new IllegalStateException("자동 발주의 최초 처리 결과를 저장할 수 없습니다.");
        }
        return response;
    }

    private String requireActiveSupplyWarehouse(String warehouseCode) {
        WarehouseDetails branch = inventoryWarehouseClient
                .orElseThrow(() -> new WarehouseLookupUnavailableException("Inventory 창고 조회가 설정되지 않았습니다."))
                .findByCode(warehouseCode)
                .orElseThrow(() -> new AutoReplenishBusinessException(
                        "WAREHOUSE_NOT_FOUND", "수령 지점 창고를 찾을 수 없습니다."));

        if (!"BRANCH".equals(branch.type())) {
            throw new SalesOrderService.InvalidCreateRequestException(
                    "warehouseCode", "수령 창고는 지점 창고여야 합니다.");
        }
        if (!Boolean.TRUE.equals(branch.active())) {
            throw new AutoReplenishBusinessException("WAREHOUSE_INACTIVE", "수령 지점 창고가 비활성 상태입니다.");
        }

        SupplyWarehouse supply = branch.supplyWarehouse();
        if (supply == null || !supply.code().startsWith("WH-HQ-") || !Boolean.TRUE.equals(supply.active())) {
            throw new AutoReplenishBusinessException(
                    "SO_SUPPLY_WAREHOUSE_INVALID", "지점의 활성 담당 본사 창고를 확인해 주세요.");
        }
        return supply.code();
    }

    private LookupItem requireActiveItem(String sku) {
        LookupItem item = salesOrderService.lookupItemsBySku(List.of(sku)).get(sku);
        if (item == null) {
            throw new AutoReplenishBusinessException("ITEM_NOT_FOUND", "부품을 찾을 수 없습니다. " + sku);
        }
        if (!item.active()) {
            throw new AutoReplenishBusinessException("ITEM_INACTIVE", "부품이 비활성 상태입니다. " + sku);
        }
        return item;
    }

    private SalesOrderAutoReplenishResponse createAutoReplenishOrder(
            SalesOrderAutoReplenishRequest request, String warehouseCode, String supplyCode, LookupItem item
    ) {
        LocalDateTime requestedAt = LocalDateTime.now(SEOUL_ZONE);
        var line = SalesOrderService.snapshotCreateLine(item, request.quantity());
        var requester = new SalesOrderService.Requester(
                request.requestedBy().employeeNumber(), request.requestedBy().name(), null);
        var order = salesOrderService.saveRequestedSalesOrder(
                supplyCode, warehouseCode, SalesOrderUrgency.NORMAL, requester,
                requestedAt, requestedAt.toLocalDate().plusDays(7),
                "안전재고 자동 발주 (" + request.usageNo() + ")", List.of(line));
        return new SalesOrderAutoReplenishResponse(order.soNumber(), true);
    }

    public Optional<SalesOrderAutoReplenishResponse> findOriginalResponseForUpdate(
            SalesOrderAutoReplenishRequest request
    ) {
        lock("sales:auto-replenish:usage:" + request.usageNo());

        return resultRepository.findById(request.usageNo()).map(saved -> {
            SalesOrderAutoReplenishRequest original = jsonMapper.readValue(
                    saved.getRequestBody(), SalesOrderAutoReplenishRequest.class);
            if (!original.equals(request)) {
                throw new AutoReplenishKeyMismatchException(saved.getUsageNo(), saved.getSoNumber());
            }
            return new SalesOrderAutoReplenishResponse(saved.getSoNumber(), saved.isCreated());
        });
    }

    public Optional<String> findInProgressOrderForUpdate(String warehouseCode, String sku) {
        String normalizedWarehouseCode = warehouseCode.strip().toUpperCase(Locale.ROOT);
        lock("sales:auto-replenish:pair:" + normalizedWarehouseCode + ":" + sku);
        return salesOrderRepository.findInProgressSoNumberForUpdate(normalizedWarehouseCode, sku);
    }

    private void lock(String key) {
        jdbcTemplate.queryForObject(LOCK_SQL, Integer.class, key);
    }

    @Getter
    public static class AutoReplenishBusinessException extends RuntimeException {
        private final String code;

        public AutoReplenishBusinessException(String code, String message) {
            super(message);
            this.code = code;
        }
    }

    @Getter
    public static class AutoReplenishKeyMismatchException extends RuntimeException {
        private final String usageNo;
        private final String soNumber;

        public AutoReplenishKeyMismatchException(String usageNo, String soNumber) {
            super("같은 현장 사용 번호에 다른 자동 발주 요청이 들어왔습니다.");
            this.usageNo = usageNo;
            this.soNumber = soNumber;
        }
    }
}
