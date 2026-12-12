package com.skuad.sales.service;

import com.skuad.sales.client.inventory.InventoryWarehouseClient;
import com.skuad.sales.client.inventory.InventoryWarehouseClient.SearchUnavailableException;
import com.skuad.sales.dto.*;
import com.skuad.sales.entity.*;
import com.skuad.sales.exception.SalesOrderNotFoundException;
import com.skuad.sales.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

@Service
@Profile("postgres")
@RequiredArgsConstructor
public class SalesOrderService {

    private static final ZoneId SEOUL_ZONE = ZoneId.of("Asia/Seoul");
    private static final int DEFAULT_PERIOD_DAYS = 90;
    private static final int MAX_LOOKBACK_DAYS = 365;
    private static final LocalDate MIN_LIST_DATE = LocalDate.of(1, 1, 1);
    private static final LocalDate MAX_LIST_DATE = LocalDate.of(9999, 12, 31);

    private static final Set<String> HQ_SORTS = Set.of("requestedDate", "totalQuantity", "totalAmount");
    private static final Set<String> BRANCH_SORTS = Set.of("requestedDate", "requestedDeliveryDate");
    private static final List<SalesOrderStatus> DEFAULT_LIST_STATUSES = List.of(
            SalesOrderStatus.REQUESTED,
            SalesOrderStatus.APPROVED,
            SalesOrderStatus.SHIPPED,
            SalesOrderStatus.RECEIVED
    );

    private final SalesOrderRepository salesOrderRepository;
    private final SalesOrderLineRepository salesOrderLineRepository;
    private final SalesDeliveryRepository salesDeliveryRepository;
    private final Optional<InventoryWarehouseClient> inventoryWarehouseClient;
    private final PlatformTransactionManager transactionManager;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public SalesOrderDetailResponse getSalesOrder(String soNumber) {
        SalesOrder order = salesOrderRepository.findBySoNumber(soNumber)
                .orElseThrow(SalesOrderNotFoundException::new);
        return toDetailResponse(order);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public SalesOrderDetailResponse getBranchSalesOrder(String soNumber, String branchWarehouseCode) {
        SalesOrder order = salesOrderRepository.findBySoNumberAndToWarehouseCode(soNumber, branchWarehouseCode)
                .orElseThrow(SalesOrderNotFoundException::new);
        return toDetailResponse(order);
    }

    @Transactional(readOnly = true)
    public SalesOrderSummaryResponse getSalesOrderSummary() {
        return findSummary("");
    }

    @Transactional(readOnly = true)
    public SalesOrderSummaryResponse getBranchSalesOrderSummary(String branchWarehouseCode) {
        if (branchWarehouseCode == null || !branchWarehouseCode.startsWith("WH-BR-")) {
            throw new AccessDeniedException("지점 소속을 확인할 수 없습니다.");
        }

        return findSummary(branchWarehouseCode);
    }

    private SalesOrderSummaryResponse findSummary(String warehouseCode) {
        LocalDate today = LocalDate.now(SEOUL_ZONE);
        LocalDate startDate = today.minusDays(DEFAULT_PERIOD_DAYS - 1L);
        SalesOrderSummaryRow row = salesOrderRepository.findSummary(startDate, today, warehouseCode);

        return new SalesOrderSummaryResponse(
                row.getTotalCount(),
                row.getRequestedCount(),
                row.getApprovedCount(),
                row.getShippedCount(),
                row.getDelayedCount()
        );
    }
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public SalesOrderDashboardResponse getSalesOrderDashboard() {
        LocalDate today = LocalDate.now(SEOUL_ZONE);
        SalesOrderRepository.DashboardCounts counts = salesOrderRepository.findDashboardCounts();

        List<SalesOrderDashboardResponse.WaitingOrder> requestedOrders =
                findDashboardWaitingOrders(SalesOrderStatus.REQUESTED);
        List<SalesOrderDashboardResponse.WaitingOrder> approvedOrders =
                findDashboardWaitingOrders(SalesOrderStatus.APPROVED);

        List<SalesOrderDashboardResponse.DelayedOrder> delayedOrders = new ArrayList<>();
        for (SalesOrderRepository.DelayedDashboardOrderRow row
                : salesOrderRepository.findDelayedDashboardOrders(today)) {
            LocalDate requestedDeliveryDate = row.getRequestedDeliveryDate();
            delayedOrders.add(new SalesOrderDashboardResponse.DelayedOrder(
                    row.getSoNumber(),
                    "SO",
                    row.getToWarehouseCode(),
                    requestedDeliveryDate,
                    formatDashboardItemSummary(row.getFirstItemName(), row.getLineCount()),
                    ChronoUnit.DAYS.between(requestedDeliveryDate, today)
            ));
        }

        return new SalesOrderDashboardResponse(
                counts.getRequestedCount(),
                counts.getApprovedCount(),
                requestedOrders,
                approvedOrders,
                List.copyOf(delayedOrders)
        );
    }

    private List<SalesOrderDashboardResponse.WaitingOrder> findDashboardWaitingOrders(SalesOrderStatus status) {
        return salesOrderRepository.findLatestDashboardOrders(status.name()).stream()
                .map(row -> new SalesOrderDashboardResponse.WaitingOrder(
                        row.getSoNumber(),
                        "SO",
                        row.getToWarehouseCode(),
                        row.getReferenceDate(),
                        formatDashboardItemSummary(row.getFirstItemName(), row.getLineCount())
                ))
                .toList();
    }

    private static String formatDashboardItemSummary(String firstItemName, long lineCount) {
        if (lineCount == 0) {
            return "품목 없음";
        }
        if (lineCount == 1) {
            return firstItemName;
        }
        return firstItemName + " 외 " + (lineCount - 1) + "건";
    }

    public PageResponse<SalesOrderListItemResponse> listSalesOrders(
            SalesOrderListRequest request,
            LocalDate startDate,
            LocalDate endDate,
            List<SalesOrderStatus> statuses,
            String warehouseCode,
            String keyword
    ) {
        return findList(request, startDate, endDate, statuses,
                normalize(warehouseCode), keyword, HQ_SORTS, true);
    }

    public PageResponse<SalesOrderListItemResponse> listBranchSalesOrders(
            SalesOrderListRequest request,
            LocalDate startDate,
            LocalDate endDate,
            List<SalesOrderStatus> statuses,
            String branchWarehouseCode,
            String keyword
    ) {
        if (branchWarehouseCode == null || !branchWarehouseCode.startsWith("WH-BR-")) {
            throw new AccessDeniedException("지점 소속을 확인할 수 없습니다.");
        }
        return findList(request, startDate, endDate, statuses,
                branchWarehouseCode, keyword, BRANCH_SORTS, false);
    }

    private PageResponse<SalesOrderListItemResponse> findList(
            SalesOrderListRequest request,
            LocalDate startDate,
            LocalDate endDate,
            List<SalesOrderStatus> requestedStatuses,
            String warehouseCode,
            String keyword,
            Set<String> allowedSorts,
            boolean includeWarehouseInSearch
    ) {
        validateDate("startDate", startDate);
        validateDate("endDate", endDate);

        LocalDate end = endDate == null ? LocalDate.now(SEOUL_ZONE) : endDate;
        LocalDate requestedStart = startDate == null ? end.minusDays(DEFAULT_PERIOD_DAYS - 1L) : startDate;
        LocalDate start = requestedStart.isBefore(MIN_LIST_DATE) ? MIN_LIST_DATE : requestedStart;
        String rangeField = endDate == null ? "startDate" : "endDate";
        if (start.isAfter(end)) {
            throw new InvalidListRequestException(rangeField, "시작일은 종료일보다 늦을 수 없습니다.");
        }
        if (ChronoUnit.DAYS.between(start, end) > MAX_LOOKBACK_DAYS) {
            throw new InvalidListRequestException(rangeField, "조회 기간은 최대 365일입니다.");
        }

        String sort = request.sort() == null ? "requestedDate" : request.sort();
        if (!allowedSorts.contains(sort)) {
            throw new InvalidListRequestException("sort", "이 목록에서 사용할 수 없는 정렬 기준입니다.");
        }

        List<SalesOrderStatus> statuses = requestedStatuses == null || requestedStatuses.isEmpty()
                ? DEFAULT_LIST_STATUSES : requestedStatuses;
        List<String> statusNames = statuses.stream().map(SalesOrderStatus::name).toList();
        String search = normalize(keyword);
        String[] matchingWarehouseCodes = findMatchingWarehouseCodes(search, includeWarehouseInSearch);

        int pageSize = Integer.parseInt(request.size());
        long offset = (request.page() - 1L) * pageSize;

        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        transaction.setReadOnly(true);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        return transaction.execute(status -> {
            long totalCount = salesOrderRepository.countListRows(
                    start, end, statusNames, warehouseCode, includeWarehouseInSearch, search, matchingWarehouseCodes);
            int totalPages = Math.toIntExact(totalCount / pageSize + (totalCount % pageSize == 0 ? 0 : 1));
            if (offset >= totalCount) {
                return new PageResponse<>(List.of(), totalCount, totalPages);
            }

            List<SalesOrderListRow> rows = salesOrderRepository.findListRows(
                    start, end, statusNames, warehouseCode, includeWarehouseInSearch, search, matchingWarehouseCodes,
                    sort, request.direction(), pageSize, offset);
            List<SalesOrderListItemResponse> items = rows.stream()
                    .map(row -> new SalesOrderListItemResponse(
                            row.getSoNumber(),
                            row.getRequestedDate(),
                            row.getRequestedDeliveryDate(),
                            Math.toIntExact(row.getLineCount()),
                            row.getTotalQuantity(),
                            row.getTotalQuantityUnit(),
                            SalesOrderStatus.valueOf(row.getStatus())
                    ))
                    .toList();

            return new PageResponse<>(items, totalCount, totalPages);
        });
    }

    private String[] findMatchingWarehouseCodes(String search, boolean includeWarehouseInSearch) {
        if (!includeWarehouseInSearch || search.isEmpty()
                || search.length() > InventoryWarehouseClient.MAX_SEARCH_KEYWORD_LENGTH) {
            return new String[0];
        }

        return inventoryWarehouseClient
                .orElseThrow(() -> new SearchUnavailableException("Inventory 지점명 검색이 설정되지 않았습니다."))
                .searchBranchWarehouseCodes(search)
                .toArray(String[]::new);
    }

    private static String normalize(String value) {
        return value == null ? "" : value.strip();
    }

    private static void validateDate(String field, LocalDate date) {
        if (date != null && (date.isBefore(MIN_LIST_DATE) || date.isAfter(MAX_LIST_DATE))) {
            throw new InvalidListRequestException(field, "조회 날짜는 0001-01-01부터 9999-12-31까지 입력할 수 있습니다.");
        }
    }

    public static class InvalidListRequestException extends IllegalArgumentException {

        private final String field;

        public InvalidListRequestException(String field, String message) {
            super(message);
            this.field = field;
        }

        public String getField() {
            return field;
        }
    }

    private SalesOrderDetailResponse toDetailResponse(SalesOrder order) {
        List<SalesOrderLine> orderLines = salesOrderLineRepository.findAllBySoIdOrderByLineNoAsc(order.getId());
        Optional<SalesDelivery> delivery = salesDeliveryRepository.findById(order.getId());
        boolean arrivalConfirmed = order.getStatus() == SalesOrderStatus.RECEIVED;

        List<SalesOrderLineResponse> lines = new ArrayList<>();
        BigDecimal totalAmount = BigDecimal.ZERO;

        for (SalesOrderLine line : orderLines) {
            int orderedQuantity = line.getOrderedQuantity();
            BigDecimal unitPrice = line.getUnitPriceSnapshot();
            BigDecimal lineAmount = unitPrice.multiply(BigDecimal.valueOf(orderedQuantity));
            Integer receivedQuantity = arrivalConfirmed ? line.getReceivedQuantity() : null;
            Integer differenceQuantity = receivedQuantity == null ? null : orderedQuantity - receivedQuantity;

            lines.add(new SalesOrderLineResponse(
                    line.getLineNo(),
                    line.getSku(),
                    line.getNameSnapshot(),
                    line.getUnitSnapshot(),
                    unitPrice,
                    orderedQuantity,
                    receivedQuantity,
                    differenceQuantity,
                    null, // Inventory 연동 전에는 가용재고 미조회
                    lineAmount
            ));
            totalAmount = totalAmount.add(lineAmount);
        }

        return new SalesOrderDetailResponse(
                order.getSoNumber(),
                order.getFromWarehouseCode(),
                order.getToWarehouseCode(),
                order.getStatus(),
                order.getUrgency(),
                order.getRequestedBy(),
                order.getRequestedDate(),
                order.getRequestedAt(),
                order.getRequestedDeliveryDate(),
                order.getNote(),
                order.getApprovedBy(),
                order.getApprovedDate(),
                order.getApprovedAt(),
                order.getRejectionReasonCode(),
                order.getRejectionNote(),
                order.getCanceledBy(),
                order.getCanceledAt(),
                delivery.map(SalesDelivery::getShippedBy).orElse(null),
                delivery.map(SalesDelivery::getShippedDate).orElse(null),
                delivery.map(SalesDelivery::getShippedAt).orElse(null),
                delivery.map(SalesDelivery::getReceivedBy).orElse(null),
                delivery.map(SalesDelivery::getReceivedDate).orElse(null),
                delivery.map(SalesDelivery::getReceivedAt).orElse(null),
                delivery.map(SalesDelivery::getArrivalDifferenceReasonCode).orElse(null),
                delivery.map(SalesDelivery::getArrivalDifferenceNote).orElse(null),
                totalAmount,
                lines
        );
    }
}
