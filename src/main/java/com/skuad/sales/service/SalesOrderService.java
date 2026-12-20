package com.skuad.sales.service;

import com.skuad.sales.client.inventory.InventoryStockChangeClient;
import com.skuad.sales.client.inventory.InventoryStockChangeClient.StockChangeRejectedException;
import com.skuad.sales.client.inventory.InventoryStockChangeClient.StockChangeUnavailableException;
import com.skuad.sales.client.inventory.InventoryStockChangeRequest;
import com.skuad.sales.client.inventory.InventoryStockChangeResponse;
import com.skuad.sales.client.inventory.InventoryStockChangeResultResponse;
import com.skuad.sales.client.inventory.InventoryStockChangeResultResponse.Status;
import com.skuad.sales.client.inventory.InventoryWarehouseClient;
import com.skuad.sales.client.inventory.InventoryWarehouseClient.SearchUnavailableException;
import com.skuad.sales.client.inventory.InventoryWarehouseClient.StockAvailability;
import com.skuad.sales.client.inventory.InventoryWarehouseClient.StockLookupUnavailableException;
import com.skuad.sales.client.inventory.InventoryWarehouseClient.SupplyWarehouse;
import com.skuad.sales.client.inventory.InventoryWarehouseClient.WarehouseDetails;
import com.skuad.sales.client.inventory.InventoryWarehouseClient.WarehouseLookupUnavailableException;
import com.skuad.sales.client.item.ItemLookupClient;
import com.skuad.sales.client.item.ItemLookupClient.ItemLookupResponse;
import com.skuad.sales.client.item.ItemLookupClient.ItemLookupUnavailableException;
import com.skuad.sales.client.item.ItemLookupClient.LookupItem;
import com.skuad.sales.dto.*;
import com.skuad.sales.entity.*;
import com.skuad.sales.exception.SalesOrderNotFoundException;
import com.skuad.sales.repository.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.jdbc.autoconfigure.DataSourceProperties;
import org.springframework.context.annotation.Profile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.regex.Pattern;

@Service
@Profile("postgres")
@RequiredArgsConstructor
@Slf4j
public class SalesOrderService {

    private static final ZoneId SEOUL_ZONE = ZoneId.of("Asia/Seoul");
    private static final int DEFAULT_PERIOD_DAYS = 90;
    private static final int MAX_LIST_PERIOD_DAYS = 365;
    private static final LocalDate MIN_LIST_DATE = LocalDate.of(1, 1, 1);
    private static final LocalDate MAX_LIST_DATE = LocalDate.of(9999, 12, 31);
    private static final Pattern CREATE_SKU_PATTERN = Pattern.compile("[A-Z0-9-]{1,50}");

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
    private final Optional<ItemLookupClient> itemLookupClient;
    private final PlatformTransactionManager transactionManager;
    private final Optional<InventoryStockChangeClient> inventoryStockChangeClient;
    private final JsonMapper jsonMapper;
    private final ShipmentDraftProgressRepository shipmentDraftProgressRepository;
    private final Set<String> activeShipmentOrders = ConcurrentHashMap.newKeySet();

    @Autowired
    private DataSourceProperties arrivalLockDataSource;

    @Value("${SALES_SHIPMENT_START_ENABLED:true}")
    private boolean shipmentStartEnabled = true;

    public SalesOrderCreateResponse submitSalesOrder(
            SalesOrderCreateRequest request, Requester requester, String branchWarehouseCode
    ) {
        if (requester.employeeNumber() == null || requester.employeeNumber().isBlank()
                || branchWarehouseCode == null || !branchWarehouseCode.startsWith("WH-BR-")) {
            throw new AccessDeniedException("발주를 제출할 지점 소속을 확인할 수 없습니다.");
        }

        LocalDateTime requestedAt = LocalDateTime.now(SEOUL_ZONE);
        LocalDate today = requestedAt.toLocalDate();
        LocalDate desiredArrivalDate = request.desiredArrivalDate();
        if (desiredArrivalDate == null || desiredArrivalDate.isBefore(today)
                || desiredArrivalDate.isAfter(today.plusDays(60))) {
            throw new InvalidCreateRequestException("desiredArrivalDate",
                    "도착 희망일은 오늘부터 60일 뒤까지 선택해 주세요.");
        }

        List<PreparedCreateLine> lines = prepareCreateLines(request);
        String fromWarehouseCode = requireActiveSupplyWarehouse(branchWarehouseCode);
        SalesOrderUrgency urgency = request.urgency() == null
                ? SalesOrderUrgency.NORMAL
                : SalesOrderUrgency.valueOf(request.urgency());

        return new TransactionTemplate(transactionManager).execute(transaction ->
                saveRequestedSalesOrder(
                        fromWarehouseCode, branchWarehouseCode, urgency, requester,
                        requestedAt, desiredArrivalDate, request.memo(), lines));
    }

    SalesOrderCreateResponse saveRequestedSalesOrder(
            String fromWarehouseCode, String toWarehouseCode, SalesOrderUrgency urgency,
            Requester requester, LocalDateTime requestedAt, LocalDate requestedDeliveryDate,
            String note, List<PreparedCreateLine> lines
    ) {
        long sequence = salesOrderRepository.nextSalesOrderSequence();
        String soNumber = String.format(Locale.ROOT, "SO-%04d-%04d", requestedAt.getYear(), sequence);

        SalesOrder order = salesOrderRepository.save(SalesOrder.builder()
                .soNumber(soNumber)
                .fromWarehouseCode(fromWarehouseCode)
                .toWarehouseCode(toWarehouseCode)
                .urgency(urgency)
                .requestedBy(requester.employeeNumber())
                .requesterNameSnapshot(requester.name())
                .requesterRoleSnapshot(requester.role())
                .requestedAt(requestedAt)
                .requestedDeliveryDate(requestedDeliveryDate)
                .note(note)
                .build());

        List<SalesOrderLine> orderLines = new ArrayList<>(lines.size());
        for (int index = 0; index < lines.size(); index++) {
            PreparedCreateLine line = lines.get(index);
            orderLines.add(SalesOrderLine.builder()
                    .soId(order.getId())
                    .lineNo(index + 1)
                    .sku(line.sku())
                    .nameSnapshot(line.name())
                    .unitSnapshot(line.unit())
                    .unitPriceSnapshot(line.unitPrice())
                    .orderedQuantity(line.quantity())
                    .build());
        }

        salesOrderLineRepository.saveAll(orderLines);
        return new SalesOrderCreateResponse(order.getSoNumber(), order.getStatus());
    }

    public SalesOrderStatus approveSalesOrder(String soNumber, InventoryStockChangeRequest.Actor actor) {
        String approvedBy = actor == null ? null : actor.employeeNumber();
        if (approvedBy == null || approvedBy.isBlank()) {
            throw new AccessDeniedException("승인자를 확인할 수 없습니다.");
        }

        String conflictMessage = "요청 상태의 발주만 승인할 수 있습니다.";
        SalesOrder order = findSalesOrder(soNumber);
        requireRequested(order, conflictMessage);

        List<SalesOrderLine> orderLines =
                salesOrderLineRepository.findAllBySoIdOrderByLineNoAsc(order.getId());

        try {
            if (orderLines.isEmpty() || orderLines.size() > 100) {
                throw new ApprovalPrerequisiteException("VALIDATION_ERROR",
                        "승인할 발주에는 품목이 1개 이상 100개 이하여야 합니다.");
            }
            validateApprovalWarehouses(order);
            validateApprovalItems(orderLines);
            validateApprovalStock(order, orderLines);
        } catch (ApprovalPrerequisiteException | ApprovalWarehouseInactiveException
                 | ApprovalStockInsufficientException | WarehouseLookupUnavailableException
                 | ItemLookupUnavailableException | StockLookupUnavailableException exception) {
            requireRequested(findSalesOrder(soNumber), conflictMessage);
            throw exception;
        }

        return new TransactionTemplate(transactionManager).execute(transaction -> {
            SalesOrder lockedOrder = salesOrderRepository.findForUpdateBySoNumber(soNumber)
                    .orElseThrow(SalesOrderNotFoundException::new);
            requireRequested(lockedOrder, conflictMessage);

            lockedOrder.approve(approvedBy, actor.name(), LocalDateTime.now(SEOUL_ZONE));
            return lockedOrder.getStatus();
        });
    }

    @Transactional
    public SalesOrderStatus rejectSalesOrder(String soNumber, SalesOrderRejectRequest request) {
        String reasonCode = request.reasonCode();
        String memo = request.memo();

        if ("OTHER".equals(reasonCode) && (memo == null || memo.isBlank())) {
            throw new RejectionMemoRequiredException();
        }

        SalesOrder order = salesOrderRepository.findForUpdateBySoNumber(soNumber)
                .orElseThrow(SalesOrderNotFoundException::new);
        requireRequested(order, "요청 상태의 발주만 반려할 수 있습니다.");

        order.reject(reasonCode, memo);
        return order.getStatus();
    }

    public SalesOrderStatus cancelSalesOrder(
            String soNumber, InventoryStockChangeRequest.Actor actor, String branchWarehouseCode, String role
    ) {
        boolean branchManager = "BRANCH_MANAGER".equals(role);
        boolean branchStaff = "BRANCH_STAFF".equals(role);
        String canceledBy = actor == null ? null : actor.employeeNumber();
        if ((!branchManager && !branchStaff)
                || canceledBy == null || canceledBy.isBlank()
                || branchWarehouseCode == null || !branchWarehouseCode.startsWith("WH-BR-")) {
            throw new AccessDeniedException("발주를 취소할 권한이 없습니다.");
        }

        if (!activeShipmentOrders.add(soNumber)) {
            SalesOrder order = salesOrderRepository.findBySoNumberAndToWarehouseCode(soNumber, branchWarehouseCode)
                    .orElseThrow(SalesOrderNotFoundException::new);
            if (branchStaff && !canceledBy.equals(order.getRequestedBy())) {
                throw new AccessDeniedException("본인이 작성한 발주만 취소할 수 있습니다.");
            }
            throw new SalesOrderStatusConflictException("출고 또는 미반영 확정이 진행 중인 발주입니다.");
        }

        try {
            TransactionTemplate transaction = new TransactionTemplate(transactionManager);
            transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            Optional<PreparedShipment> cancellation = transaction.execute(status -> {
                SalesOrder order = lockOrderForCancellation(soNumber, canceledBy, branchWarehouseCode, branchStaff);
                if (order.getInventoryChangeType() == null) {
                    order.cancel(canceledBy, actor.name(), LocalDateTime.now(SEOUL_ZONE));
                    return Optional.empty();
                }
                if (!SalesOrder.SHIPMENT_CHANGE_TYPE.equals(order.getInventoryChangeType())
                        || !order.isShipmentRetryUnresolved()) {
                    throw new SalesOrderStatusConflictException("출고 결과를 확인 중입니다. 먼저 출고 처리를 다시 시도해 주세요.");
                }
                requireStockChangeClient();
                ShipmentProgress progress = readShipmentProgress(order.getInventoryRequest());
                InventoryStockChangeRequest firstRequest = readFirstShipmentRequest(order, progress);
                // 차단 요청이 뒤늦게 도착해도 일반 출고를 다시 시작하지 못하도록 먼저 커밋한다.
                order.markShipmentCancellationPending();
                return Optional.of(new PreparedShipment(firstRequest, progress, true));
            });

            if (cancellation.isEmpty()) {
                return SalesOrderStatus.CANCELED;
            }

            PreparedShipment prepared = cancellation.get();
            InventoryStockChangeClient client = requireStockChangeClient();
            InventoryStockChangeResultResponse result = client.findResult(soNumber, SalesOrder.SHIPMENT_CHANGE_TYPE);
            if (result.status() == Status.NOT_APPLIED) {
                result = client.voidChange(soNumber, SalesOrder.SHIPMENT_CHANGE_TYPE);
            }
            if (result.status() == Status.APPLIED) {
                try {
                    finishRecoveredShipment(transaction, client, prepared, result.result());
                } catch (StockChangeRejectedException rejection) {
                    throw new StockChangeUnavailableException("Inventory 최초 출고 처리를 확인할 수 없습니다.", rejection);
                }
                throw new SalesOrderStatusConflictException("이미 출고된 발주는 취소할 수 없습니다.");
            }

            return finishVoidedShipmentCancellation(transaction, prepared, actor);
        } finally {
            activeShipmentOrders.remove(soNumber);
        }
    }

    private SalesOrder lockOrderForCancellation(
            String soNumber, String canceledBy, String branchWarehouseCode, boolean branchStaff
    ) {
        Optional<SalesOrder> lockedOrder = branchStaff
                ? salesOrderRepository.findForUpdateBySoNumberAndToWarehouseCodeAndRequestedBy(
                        soNumber, branchWarehouseCode, canceledBy)
                : salesOrderRepository.findForUpdateBySoNumberAndToWarehouseCode(soNumber, branchWarehouseCode);

        if (branchStaff && lockedOrder.isEmpty()
                && salesOrderRepository.findBySoNumberAndToWarehouseCode(soNumber, branchWarehouseCode).isPresent()) {
            throw new AccessDeniedException("본인이 작성한 발주만 취소할 수 있습니다.");
        }

        SalesOrder order = lockedOrder.orElseThrow(SalesOrderNotFoundException::new);
        if (order.getStatus() != SalesOrderStatus.APPROVED) {
            throw new SalesOrderStatusConflictException("승인 상태의 발주만 취소할 수 있습니다.");
        }
        return order;
    }

    private SalesOrderStatus finishVoidedShipmentCancellation(
            TransactionTemplate transaction, PreparedShipment prepared, InventoryStockChangeRequest.Actor actor
    ) {
        return transaction.execute(status -> {
            SalesOrder order = salesOrderRepository.findForUpdateBySoNumber(prepared.firstRequest().orderNo())
                    .orElseThrow(SalesOrderNotFoundException::new);
            if (order.getStatus() == SalesOrderStatus.CANCELED) {
                return order.getStatus();
            }

            ShipmentProgress progress = requireSameShipmentProgress(order, prepared);
            if (!order.isShipmentCancellationPending()) {
                throw new SalesOrderStatusConflictException("출고 미반영 확정 정보가 변경되었습니다.");
            }
            if (progress.legacyUncertain()) {
                shipmentDraftProgressRepository.clearRetryStarted(order.getId());
            }
            order.clearStockChangeProgress();
            order.cancel(actor.employeeNumber(), actor.name(), LocalDateTime.now(SEOUL_ZONE));
            return order.getStatus();
        });
    }

    public SalesOrderStatus shipSalesOrder(
            String soNumber,
            SalesOrderShipRequest request,
            InventoryStockChangeRequest.Actor actor
    ) {
        LocalDate shippedDate = request.shippedDate();
        validateShipmentDate(shippedDate);

        if (!activeShipmentOrders.add(soNumber)) {
            throw new SalesOrderStatusConflictException("이미 출고 처리 중인 발주입니다.");
        }

        try {
            TransactionTemplate transaction = new TransactionTemplate(transactionManager);
            transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

            PreparedShipment prepared = prepareShipment(transaction, soNumber, shippedDate, actor);
            InventoryStockChangeClient client = requireStockChangeClient();

            try {
                return applyPreparedShipment(transaction, client, prepared);
            } catch (StockChangeRejectedException rejection) {
                if (isStockChangeVoided(rejection)) {
                    throw stockChangeVoidedConflict("출고");
                }
                if (isStockChangeKeyMismatch(rejection)) {
                    logShipmentKeyMismatch(client, prepared.firstRequest());
                }
                throw rejection;
            }
        } finally {
            activeShipmentOrders.remove(soNumber);
        }
    }

    private InventoryStockChangeClient requireStockChangeClient() {
        return inventoryStockChangeClient.orElseThrow(
                () -> new StockChangeUnavailableException("Inventory 재고 변경 설정을 확인해 주세요."));
    }

    private PreparedShipment prepareShipment(
            TransactionTemplate transaction, String soNumber, LocalDate shippedDate,
            InventoryStockChangeRequest.Actor actor
    ) {
        return transaction.execute(status -> {
            SalesOrder order = lockApprovedShipmentOrder(soNumber);
            requireShipmentCancellationNotPending(order);
            if (order.getInventoryChangeType() != null) {
                String requestJson = order.getInventoryRequest();
                if (!SalesOrder.SHIPMENT_CHANGE_TYPE.equals(order.getInventoryChangeType()) || requestJson == null) {
                    throw new SalesOrderStatusConflictException("다른 재고 처리가 진행 중인 발주입니다.");
                }

                ShipmentProgress progress = readShipmentProgress(requestJson);
                InventoryStockChangeRequest firstRequest = readFirstShipmentRequest(order, progress);
                if (!shippedDate.equals(firstRequest.businessDate())) {
                    throw new SalesOrderStatusConflictException(
                            "최초 출고일(%s)과 같은 날짜를 입력해 주세요.".formatted(firstRequest.businessDate()));
                }
                return new PreparedShipment(firstRequest, progress, true);
            }

            if (!shipmentStartEnabled) {
                throw new SalesOrderStatusConflictException("신규 출고가 일시 중지되었습니다.");
            }

            List<SalesOrderLine> orderLines =
                    salesOrderLineRepository.findAllBySoIdOrderByLineNoAsc(order.getId());
            InventoryStockChangeRequest firstRequest = createShipmentStockRequest(order, shippedDate, orderLines, actor);
            ShipmentProgress progress = new ShipmentProgress(
                    jsonMapper.writeValueAsString(firstRequest), UUID.randomUUID().toString(), Set.of(), false);
            return new PreparedShipment(firstRequest, progress, false);
        });
    }

    private InventoryStockChangeRequest readFirstShipmentRequest(SalesOrder order, ShipmentProgress progress) {
        InventoryStockChangeRequest firstRequest = jsonMapper.readValue(progress.requestJson(), InventoryStockChangeRequest.class);
        if (!order.getSoNumber().equals(firstRequest.orderNo())
                || !SalesOrder.SHIPMENT_CHANGE_TYPE.equals(firstRequest.changeType())) {
            throw new SalesOrderStatusConflictException("출고 진행 정보가 발주와 일치하지 않습니다.");
        }
        return firstRequest;
    }

    private SalesOrderStatus applyPreparedShipment(
            TransactionTemplate transaction, InventoryStockChangeClient client, PreparedShipment prepared
    ) {
        InventoryStockChangeRequest firstRequest = prepared.firstRequest();
        if (prepared.alreadyPending()) {
            InventoryStockChangeResultResponse previous =
                    client.findResult(firstRequest.orderNo(), firstRequest.changeType());
            requireStockChangeNotVoided(previous, "출고");
            if (previous.status() == Status.APPLIED) {
                return finishRecoveredShipment(transaction, client, prepared, previous.result());
            }
        }

        Supplier<InventoryStockChangeResponse> sendShipment = client.prepareChange(prepared.progress().requestJson());
        ShipmentAttempt attempt = prepared.alreadyPending() ? ShipmentAttempt.RETRY : ShipmentAttempt.FIRST_SEND;
        String attemptId = recordShipmentAttempt(transaction, prepared, attempt);

        InventoryStockChangeResponse result;
        try {
            result = sendShipment.get();
        } catch (StockChangeRejectedException rejection) {
            if (isDefinitiveShipmentRejection(rejection)
                    && !recordRejectedShipmentAttempt(transaction, prepared, attemptId)) {
                throw new StockChangeUnavailableException("이전 출고 결과를 아직 확인할 수 없습니다.", rejection);
            }
            throw rejection;
        } catch (StockChangeUnavailableException failure) {
            InventoryStockChangeResultResponse lookup;
            try {
                lookup = client.findResult(firstRequest.orderNo(), firstRequest.changeType());
            } catch (StockChangeUnavailableException lookupFailure) {
                if (prepared.alreadyPending()) {
                    recordUnresolvedShipmentRetry(transaction, prepared);
                }
                throw lookupFailure;
            }
            requireStockChangeNotVoided(lookup, "출고");
            if (lookup.status() == Status.APPLIED) {
                return finishRecoveredShipment(transaction, client, prepared, lookup.result());
            }
            if (prepared.alreadyPending()) {
                recordUnresolvedShipmentRetry(transaction, prepared);
            }
            throw failure;
        }

        return finishShipment(prepared, result);
    }

    private SalesOrderStatus finishRecoveredShipment(
            TransactionTemplate transaction, InventoryStockChangeClient client, PreparedShipment prepared,
            InventoryStockChangeResponse lookupResult
    ) {
        validateShipmentResult(prepared.firstRequest(), lookupResult);
        Supplier<InventoryStockChangeResponse> sendShipment = client.prepareChange(prepared.progress().requestJson());
        recordShipmentAttempt(transaction, prepared, ShipmentAttempt.APPLIED_VERIFICATION);

        InventoryStockChangeResponse replay;
        try {
            replay = sendShipment.get();
        } catch (StockChangeRejectedException rejection) {
            if (isStockChangeKeyMismatch(rejection)) {
                throw rejection;
            }
            throw new StockChangeUnavailableException("Inventory 최초 출고 처리를 확인할 수 없습니다.", rejection);
        }
        validateShipmentResult(prepared.firstRequest(), replay);
        if (!Boolean.TRUE.equals(replay.replayed())) {
            throw new StockChangeUnavailableException("Inventory 최초 출고 처리를 확인할 수 없습니다.");
        }
        return finishShipment(prepared, replay);
    }

    private enum ShipmentAttempt {
        FIRST_SEND, RETRY, APPLIED_VERIFICATION
    }

    private String recordShipmentAttempt(
            TransactionTemplate transaction, PreparedShipment prepared, ShipmentAttempt attempt
    ) {
        String attemptId = UUID.randomUUID().toString();
        transaction.executeWithoutResult(status -> {
            SalesOrder order = lockApprovedShipmentOrder(prepared.firstRequest().orderNo());
            if (attempt != ShipmentAttempt.APPLIED_VERIFICATION) {
                requireShipmentCancellationNotPending(order);
            }
            boolean startNewShipment = attempt == ShipmentAttempt.FIRST_SEND;
            if (startNewShipment && order.getInventoryChangeType() != null) {
                throw new SalesOrderStatusConflictException("이미 진행 중인 출고 요청이 있습니다.");
            }
            ShipmentProgress current = startNewShipment
                    ? prepared.progress()
                    : requireSameShipmentProgress(order, prepared);
            if (current.legacyUncertain()) {
                // A draft instance can only recover shipments stored as the original Inventory request.
                if (!current.requestJson().equals(order.getInventoryRequest())) {
                    order.saveShipmentProgress(current.requestJson());
                }
                shipmentDraftProgressRepository.markRetryStarted(order.getId());
                return;
            }
            order.saveShipmentProgress(jsonMapper.writeValueAsString(current.withAttempt(attemptId)));
        });
        return attemptId;
    }

    private static void requireShipmentCancellationNotPending(SalesOrder order) {
        if (order.isShipmentCancellationPending()) {
            throw new SalesOrderStatusConflictException("출고 미반영 확정이 진행 중인 발주입니다.");
        }
    }

    private boolean recordRejectedShipmentAttempt(
            TransactionTemplate transaction, PreparedShipment prepared, String attemptId
    ) {
        return Boolean.TRUE.equals(transaction.execute(status -> {
            SalesOrder order = lockApprovedShipmentOrder(prepared.firstRequest().orderNo());
            ShipmentProgress current = requireSameShipmentProgress(order, prepared);
            if (current.legacyUncertain()) {
                if (prepared.alreadyPending()) {
                    order.markShipmentRetryUnresolved();
                }
                return false;
            }

            ShipmentProgress remaining = current.withoutAttempt(attemptId);
            if (remaining.pendingAttempts().isEmpty() && !order.isShipmentCancellationPending()) {
                order.clearStockChangeProgress();
                return true;
            }
            if (prepared.alreadyPending()) {
                // 재시도가 거절돼도 먼저 보낸 출고 요청의 결과는 여전히 불명확하다.
                order.markShipmentRetryUnresolved();
            }
            order.saveShipmentProgress(jsonMapper.writeValueAsString(remaining));
            return false;
        }));
    }

    private void recordUnresolvedShipmentRetry(TransactionTemplate transaction, PreparedShipment prepared) {
        transaction.executeWithoutResult(status -> {
            SalesOrder order = salesOrderRepository.findForUpdateBySoNumber(prepared.firstRequest().orderNo())
                    .orElseThrow(SalesOrderNotFoundException::new);
            if (order.getStatus() == SalesOrderStatus.SHIPPED || order.getStatus() == SalesOrderStatus.RECEIVED
                    || order.getStatus() == SalesOrderStatus.CANCELED) {
                return;
            }
            requireSameShipmentProgress(order, prepared);
            order.markShipmentRetryUnresolved();
        });
    }

    private static boolean isDefinitiveShipmentRejection(StockChangeRejectedException rejection) {
        return isDefinitiveStockChangeRejection(rejection)
                || (rejection.getHttpStatus() == 409
                && "STOCK_INSUFFICIENT".equals(rejection.getError().code()));
    }

    private static boolean isDefinitiveStockChangeRejection(StockChangeRejectedException rejection) {
        String code = rejection.getError().code();
        return switch (rejection.getHttpStatus()) {
            case 400 -> switch (code) {
                case "WAREHOUSE_INACTIVE", "WAREHOUSE_TYPE_MISMATCH", "VALIDATION_ERROR" -> true;
                default -> false;
            };
            case 404 -> "WAREHOUSE_NOT_FOUND".equals(code) || "ITEM_NOT_FOUND".equals(code);
            default -> false;
        };
    }

    private static boolean isStockChangeKeyMismatch(StockChangeRejectedException rejection) {
        return rejection.getHttpStatus() == 422 && "STOCK_CHANGE_KEY_MISMATCH".equals(rejection.getError().code());
    }

    private static boolean isStockChangeVoided(StockChangeRejectedException rejection) {
        return rejection.getHttpStatus() == 409 && "STOCK_CHANGE_VOIDED".equals(rejection.getError().code());
    }

    private static void requireStockChangeNotVoided(InventoryStockChangeResultResponse result, String operation) {
        if (result.status() == Status.VOIDED) {
            throw stockChangeVoidedConflict(operation);
        }
    }

    private static SalesOrderStatusConflictException stockChangeVoidedConflict(String operation) {
        return new SalesOrderStatusConflictException(
                operation + " 재고 미반영이 확정되어 같은 발주의 재고 변경을 다시 실행할 수 없습니다.");
    }

    private void logShipmentKeyMismatch(InventoryStockChangeClient client, InventoryStockChangeRequest firstRequest) {
        try {
            InventoryStockChangeResultResponse lookup =
                    client.findResult(firstRequest.orderNo(), firstRequest.changeType());
            log.warn("Inventory 출고 본문 충돌. 주문번호={}, 결과 조회={}", firstRequest.orderNo(), lookup.status());
        } catch (StockChangeUnavailableException failure) {
            log.warn("Inventory 출고 본문 충돌 후 결과 조회 실패. 주문번호={}", firstRequest.orderNo());
        }
    }

    private SalesOrder lockApprovedShipmentOrder(String soNumber) {
        SalesOrder order = salesOrderRepository.findForUpdateBySoNumber(soNumber)
                .orElseThrow(SalesOrderNotFoundException::new);
        if (order.getStatus() != SalesOrderStatus.APPROVED) {
            throw new SalesOrderStatusConflictException("승인 상태의 발주만 출고할 수 있습니다.");
        }
        return order;
    }

    private record PreparedShipment(
            InventoryStockChangeRequest firstRequest,
            ShipmentProgress progress,
            boolean alreadyPending
    ) {
    }

    private record ShipmentProgress(
            String requestJson, String generation, Set<String> pendingAttempts, boolean legacyUncertain
    ) {
        private ShipmentProgress withAttempt(String attemptId) {
            Set<String> attempts = new HashSet<>(pendingAttempts);
            attempts.add(attemptId);
            return new ShipmentProgress(requestJson, generation, Set.copyOf(attempts), legacyUncertain);
        }

        private ShipmentProgress withoutAttempt(String attemptId) {
            Set<String> attempts = new HashSet<>(pendingAttempts);
            if (!attempts.remove(attemptId)) {
                throw new SalesOrderStatusConflictException("출고 시도 정보가 변경되었습니다.");
            }
            return new ShipmentProgress(requestJson, generation, Set.copyOf(attempts), legacyUncertain);
        }
    }

    private ShipmentProgress readShipmentProgress(String savedJson) {
        var document = jsonMapper.readTree(savedJson);
        if (document.has("requestJson")) {
            return jsonMapper.treeToValue(document, ShipmentProgress.class);
        }
        // 도입 전에 저장한 본문은 어떤 전송이 종료됐는지 확인할 수 없다.
        return new ShipmentProgress(savedJson, "legacy", Set.of(), true);
    }

    private SalesOrderStatus finishShipment(
            PreparedShipment prepared,
            InventoryStockChangeResponse result
    ) {
        InventoryStockChangeRequest firstRequest = prepared.firstRequest();
        validateShipmentResult(firstRequest, result);

        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        return transaction.execute(status -> {
            SalesOrder order = salesOrderRepository.findForUpdateBySoNumber(firstRequest.orderNo())
                    .orElseThrow(SalesOrderNotFoundException::new);
            ShipmentProgress progress = requireSameShipmentProgress(order, prepared);

            SalesDelivery delivery = salesDeliveryRepository.findById(order.getId())
                    .orElseGet(() -> new SalesDelivery(order.getId()));

            if (delivery.getShippedBy() != null || delivery.getShippedDate() != null
                    || delivery.getShippedAt() != null || delivery.getReceivedBy() != null
                    || delivery.getReceivedDate() != null || delivery.getReceivedAt() != null) {
                throw new SalesOrderStatusConflictException("이미 배송 처리 기록이 있는 발주입니다.");
            }

            LocalDateTime processedAt = result.processedAt()
                    .atZoneSameInstant(SEOUL_ZONE).toLocalDateTime();

            delivery.recordShipment(
                    firstRequest.actor().employeeNumber(),
                    firstRequest.actor().name(),
                    firstRequest.businessDate(),
                    processedAt
            );
            salesDeliveryRepository.save(delivery);

            if (progress.legacyUncertain()) {
                shipmentDraftProgressRepository.clearRetryStarted(order.getId());
            }
            order.completeShipment();
            return order.getStatus();
        });
    }

    private ShipmentProgress requireSameShipmentProgress(SalesOrder order, PreparedShipment prepared) {
        String savedRequestJson = order.getInventoryRequest();

        if (order.getStatus() != SalesOrderStatus.APPROVED
                || !SalesOrder.SHIPMENT_CHANGE_TYPE.equals(order.getInventoryChangeType())
                || savedRequestJson == null) {
            throw new SalesOrderStatusConflictException("출고 진행 정보가 변경되었습니다.");
        }

        ShipmentProgress current = readShipmentProgress(savedRequestJson);
        if (!prepared.progress().generation().equals(current.generation())
                || !prepared.progress().requestJson().equals(current.requestJson())) {
            throw new SalesOrderStatusConflictException("출고 진행 정보가 변경되었습니다.");
        }
        return current;
    }

    private static void validateShipmentResult(
            InventoryStockChangeRequest firstRequest,
            InventoryStockChangeResponse result
    ) {
        validateStockChangeResult(firstRequest, result, "출고");
    }

    private static void validateStockChangeResult(
            InventoryStockChangeRequest firstRequest,
            InventoryStockChangeResponse result,
            String operation
    ) {
        if (result == null
                || !firstRequest.changeType().equals(result.changeType())
                || !firstRequest.orderNo().equals(result.orderNo())
                || !firstRequest.warehouseCode().equals(result.warehouseCode())
                || !Objects.equals(firstRequest.destinationWarehouseCode(), result.destinationWarehouseCode())
                || !firstRequest.businessDate().equals(result.businessDate())
                || result.processedAt() == null
                || result.lines() == null
                || firstRequest.lines().size() != result.lines().size()) {
            throw new StockChangeUnavailableException("Inventory " + operation + " 결과가 최초 요청과 일치하지 않습니다.");
        }

        Map<Integer, InventoryStockChangeRequest.Line> remainingLines = new HashMap<>();
        for (InventoryStockChangeRequest.Line line : firstRequest.lines()) {
            remainingLines.put(line.lineNo(), line);
        }

        for (InventoryStockChangeResponse.LineResult applied : result.lines()) {
            InventoryStockChangeRequest.Line expected =
                    applied == null ? null : remainingLines.remove(applied.lineNo());

            if (expected == null || !expected.sku().equals(applied.sku())
                    || expected.quantity() != applied.quantity()) {
                throw new StockChangeUnavailableException("Inventory " + operation + " 품목이 최초 요청과 일치하지 않습니다.");
            }
        }
    }

    private static void validateShipmentDate(LocalDate shippedDate) {
        if (shippedDate == null) {
            throw new InvalidShipmentRequestException("출고일을 입력해 주세요.");
        }

        if (shippedDate.isAfter(LocalDate.now(SEOUL_ZONE))) {
            throw new InvalidShipmentRequestException("출고일은 오늘 또는 과거 날짜여야 합니다.");
        }
    }

    private static void validateNewArrival(
            SalesOrderArrivalRequest request,
            LocalDate shippedDate,
            List<SalesOrderLine> orderLines
    ) {
        LocalDate receivedDate = request.receivedDate();
        if (shippedDate == null) {
            throw new SalesOrderStatusConflictException("저장된 출고일을 확인할 수 없습니다.");
        }
        if (receivedDate == null || receivedDate.isBefore(shippedDate)
                || receivedDate.isAfter(LocalDate.now(SEOUL_ZONE))) {
            throw new InvalidArrivalRequestException(
                    "receivedDate", "실제 도착일은 출고일부터 오늘까지 입력할 수 있습니다.");
        }

        Map<Integer, Integer> remainingShippedQuantities = new HashMap<>();
        for (SalesOrderLine orderLine : orderLines) {
            remainingShippedQuantities.put(orderLine.getLineNo(), orderLine.getOrderedQuantity());
        }

        boolean hasDifference = false;
        List<SalesOrderArrivalRequest.Line> arrivalLines = request.lines();
        for (int index = 0; index < arrivalLines.size(); index++) {
            SalesOrderArrivalRequest.Line line = arrivalLines.get(index);
            String lineField = "lines[" + index + "]";
            Integer shippedQuantity = remainingShippedQuantities.remove(line.lineNo());
            if (shippedQuantity == null) {
                throw new InvalidArrivalRequestException(
                        lineField + ".lineNo", "주문에 없는 품목 줄 번호이거나 중복으로 입력된 줄입니다.");
            }

            Integer receivedQuantity = line.receivedQuantity();
            if (receivedQuantity == null || receivedQuantity < 0 || receivedQuantity > shippedQuantity) {
                throw new InvalidArrivalRequestException(
                        lineField + ".receivedQuantity", "실제 도착 수량은 0 이상, 출고 수량 이하여야 합니다.");
            }
            if (receivedQuantity < shippedQuantity) {
                hasDifference = true;
            }
        }

        if (!remainingShippedQuantities.isEmpty()) {
            throw new InvalidArrivalRequestException("lines", "주문의 모든 품목에 실제 도착 수량을 입력해 주세요.");
        }

        String reasonCode = request.arrivalDifferenceReasonCode();
        if (hasDifference && (reasonCode == null || reasonCode.isBlank())) {
            throw new InvalidArrivalRequestException("arrivalDifferenceReasonCode", "도착 수량이 다르면 차이 사유를 선택해 주세요.");
        }

        String note = request.arrivalDifferenceNote();
        if ("OTHER".equals(reasonCode) && (note == null || note.isBlank())) {
            throw new InvalidArrivalRequestException("arrivalDifferenceNote", "차이 사유가 기타이면 메모를 입력해 주세요.");
        }
    }

    private ArrivalProgress prepareNewArrival(
            TransactionTemplate transaction,
            String soNumber,
            String branchWarehouseCode,
            SalesOrderArrivalRequest request,
            InventoryStockChangeRequest.Actor actor
    ) {
        return transaction.execute(status -> {
            SalesOrder order = lockNewArrivalOrder(soNumber, branchWarehouseCode);
            LocalDate shippedDate = salesDeliveryRepository.findById(order.getId())
                    .map(SalesDelivery::getShippedDate)
                    .orElse(null);
            List<SalesOrderLine> orderLines =
                    salesOrderLineRepository.findAllBySoIdOrderByLineNoAsc(order.getId());
            validateNewArrival(request, shippedDate, orderLines);

            Map<Integer, Integer> receivedQuantities = new HashMap<>();
            for (SalesOrderArrivalRequest.Line line : request.lines()) {
                receivedQuantities.put(line.lineNo(), line.receivedQuantity());
            }
            List<InventoryStockChangeRequest.Line> inventoryLines = orderLines.stream()
                    .map(line -> new InventoryStockChangeRequest.Line(
                            line.getLineNo(), line.getSku(), receivedQuantities.get(line.getLineNo())))
                    .toList();

            InventoryStockChangeRequest firstRequest = new InventoryStockChangeRequest(
                    SalesOrder.ARRIVAL_CHANGE_TYPE,
                    order.getSoNumber(),
                    order.getToWarehouseCode(),
                    null,
                    request.receivedDate(),
                    actor,
                    inventoryLines
            );
            return new ArrivalProgress(
                    jsonMapper.writeValueAsString(firstRequest),
                    request.arrivalDifferenceReasonCode(),
                    request.arrivalDifferenceNote(),
                    UUID.randomUUID().toString(),
                    Set.of(),
                    null
            );
        });
    }

    private String recordFirstArrivalAttempt(
            TransactionTemplate transaction, String soNumber, String branchWarehouseCode, ArrivalProgress prepared
    ) {
        String attemptId = UUID.randomUUID().toString();
        transaction.executeWithoutResult(status -> {
            SalesOrder order = lockNewArrivalOrder(soNumber, branchWarehouseCode);
            order.saveArrivalProgress(jsonMapper.writeValueAsString(prepared.withAttempt(attemptId)));
        });
        return attemptId;
    }

    private SalesOrder lockNewArrivalOrder(String soNumber, String branchWarehouseCode) {
        SalesOrder order = salesOrderRepository.findForUpdateBySoNumberAndToWarehouseCode(soNumber, branchWarehouseCode)
                .orElseThrow(SalesOrderNotFoundException::new);
        if (order.getStatus() != SalesOrderStatus.SHIPPED) {
            throw new SalesOrderStatusConflictException("출고 완료 상태의 발주만 도착을 확정할 수 있습니다.");
        }
        if (order.getInventoryChangeType() != null) {
            throw new SalesOrderStatusConflictException("이미 재고 처리가 진행 중인 발주입니다.");
        }
        return order;
    }

    private record ArrivalProgress(
            String requestJson, String reasonCode, String note, String generation, Set<String> pendingAttempts,
            ApiResponse.ErrorBody keyMismatch
    ) {
        private ArrivalProgress withAttempt(String attemptId) {
            Set<String> attempts = new HashSet<>(pendingAttempts);
            attempts.add(attemptId);
            return new ArrivalProgress(requestJson, reasonCode, note, generation, Set.copyOf(attempts), keyMismatch);
        }

        private ArrivalProgress withKeyMismatch(ApiResponse.ErrorBody error) {
            return new ArrivalProgress(requestJson, reasonCode, note, generation, pendingAttempts, error);
        }
    }

    private ArrivalDispatch dispatchFirstArrival(
            TransactionTemplate transaction,
            InventoryStockChangeClient client,
            String soNumber,
            String branchWarehouseCode,
            SalesOrderArrivalRequest request,
            InventoryStockChangeRequest.Actor actor
    ) {
        ArrivalProgress prepared = prepareNewArrival(transaction, soNumber, branchWarehouseCode, request, actor);
        Supplier<InventoryStockChangeResponse> sendArrival = client.prepareChange(prepared.requestJson());

        String attemptId = recordFirstArrivalAttempt(transaction, soNumber, branchWarehouseCode, prepared);
        try {
            return new ArrivalDispatch(prepared, attemptId, sendArrivalWithLookup(client, soNumber, sendArrival));
        } catch (StockChangeRejectedException rejection) {
            if (isDefinitiveStockChangeRejection(rejection)) {
                clearRejectedFirstArrival(transaction, soNumber, branchWarehouseCode, prepared, attemptId);
            }
            throw rejection;
        }
    }

    private InventoryStockChangeResponse sendArrivalWithLookup(
            InventoryStockChangeClient client, String soNumber, Supplier<InventoryStockChangeResponse> sendArrival
    ) {
        try {
            InventoryStockChangeResponse response = sendArrival.get();
            if (response.replayed() == null) {
                throw new StockChangeUnavailableException("Inventory 최초 도착 처리를 확인할 수 없습니다.");
            }
            return response;
        } catch (StockChangeUnavailableException failure) {
            return lookupAppliedArrival(client, soNumber).orElseThrow(() -> failure);
        }
    }

    private void clearRejectedFirstArrival(
            TransactionTemplate transaction, String soNumber, String branchWarehouseCode,
            ArrivalProgress prepared, String attemptId
    ) {
        transaction.executeWithoutResult(status -> {
            SalesOrder order = salesOrderRepository
                    .findForUpdateBySoNumberAndToWarehouseCode(soNumber, branchWarehouseCode)
                    .orElseThrow(SalesOrderNotFoundException::new);
            ArrivalProgress saved = requireSameArrivalProgress(order, prepared);
            if (!saved.pendingAttempts().equals(Set.of(attemptId))) {
                throw new StockChangeUnavailableException("이전 도착 결과를 아직 확인할 수 없습니다.");
            }
            order.clearStockChangeProgress();
        });
    }

    private record ArrivalDispatch(
            ArrivalProgress progress,
            String attemptId,
            InventoryStockChangeResponse result
    ) {
    }

    private SalesOrderStatus finishArrival(ArrivalDispatch dispatch) {
        ArrivalProgress prepared = dispatch.progress();
        InventoryStockChangeRequest firstRequest =
                jsonMapper.readValue(prepared.requestJson(), InventoryStockChangeRequest.class);
        InventoryStockChangeResponse result = dispatch.result();
        validateStockChangeResult(firstRequest, result, "도착");

        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return transaction.execute(status -> {
            SalesOrder order = salesOrderRepository.findForUpdateBySoNumberAndToWarehouseCode(
                            firstRequest.orderNo(), firstRequest.warehouseCode())
                    .orElseThrow(SalesOrderNotFoundException::new);
            ArrivalProgress saved = requireSameArrivalProgress(order, dispatch.progress());
            if (!saved.pendingAttempts().contains(dispatch.attemptId())) {
                throw new SalesOrderStatusConflictException("도착 시도 정보가 변경되었습니다.");
            }

            SalesDelivery delivery = salesDeliveryRepository.findById(order.getId())
                    .orElseThrow(() -> new SalesOrderStatusConflictException("출고 기록을 찾을 수 없습니다."));
            if (delivery.getShippedDate() == null || delivery.getReceivedDate() != null
                    || delivery.getReceivedBy() != null || delivery.getReceivedAt() != null) {
                throw new SalesOrderStatusConflictException("도착을 확정할 수 없는 배송 기록입니다.");
            }

            applyArrivalQuantities(order, firstRequest.lines());
            LocalDateTime receivedAt = result.processedAt().atZoneSameInstant(SEOUL_ZONE).toLocalDateTime();
            delivery.recordArrival(firstRequest.actor().employeeNumber(), firstRequest.actor().name(),
                    firstRequest.businessDate(),
                    receivedAt, saved.reasonCode(), saved.note());
            order.completeArrival();
            return order.getStatus();
        });
    }

    private ArrivalProgress requireSameArrivalProgress(SalesOrder order, ArrivalProgress expected) {
        String savedJson = order.getInventoryRequest();
        if (order.getStatus() != SalesOrderStatus.SHIPPED || savedJson == null
                || !SalesOrder.ARRIVAL_CHANGE_TYPE.equals(order.getInventoryChangeType())) {
            throw new SalesOrderStatusConflictException("도착 진행 정보가 변경되었습니다.");
        }

        ArrivalProgress saved = jsonMapper.readValue(savedJson, ArrivalProgress.class);
        if (!expected.generation().equals(saved.generation())
                || !expected.requestJson().equals(saved.requestJson())
                || !Objects.equals(expected.reasonCode(), saved.reasonCode())
                || !Objects.equals(expected.note(), saved.note())
                || !Objects.equals(expected.keyMismatch(), saved.keyMismatch())
                || saved.pendingAttempts() == null) {
            throw new SalesOrderStatusConflictException("도착 진행 정보가 변경되었습니다.");
        }
        return saved;
    }

    private void applyArrivalQuantities(SalesOrder order, List<InventoryStockChangeRequest.Line> firstLines) {
        Map<Integer, InventoryStockChangeRequest.Line> remaining = new HashMap<>();
        for (InventoryStockChangeRequest.Line line : firstLines) {
            remaining.put(line.lineNo(), line);
        }
        for (SalesOrderLine orderLine : salesOrderLineRepository.findAllBySoIdOrderByLineNoAsc(order.getId())) {
            InventoryStockChangeRequest.Line received = remaining.remove(orderLine.getLineNo());
            if (received == null || !orderLine.getSku().equals(received.sku())
                    || received.quantity() < 0 || received.quantity() > orderLine.getOrderedQuantity()) {
                throw new SalesOrderStatusConflictException("저장된 주문 품목이 최초 도착 요청과 일치하지 않습니다.");
            }
            orderLine.recordArrival(received.quantity());
        }
        if (!remaining.isEmpty()) {
            throw new SalesOrderStatusConflictException("저장된 주문 품목이 최초 도착 요청과 일치하지 않습니다.");
        }
    }

    private Optional<PendingArrival> findPendingArrival(
            TransactionTemplate transaction, String soNumber, String branchWarehouseCode,
            SalesOrderArrivalRequest request
    ) {
        return transaction.execute(status -> {
            SalesOrder order = salesOrderRepository
                    .findForUpdateBySoNumberAndToWarehouseCode(soNumber, branchWarehouseCode)
                    .orElseThrow(SalesOrderNotFoundException::new);

            if (order.getStatus() != SalesOrderStatus.SHIPPED) {
                throw new SalesOrderStatusConflictException("출고 완료 상태의 발주만 도착을 확정할 수 있습니다.");
            }

            String changeType = order.getInventoryChangeType();
            String progressJson = order.getInventoryRequest();
            if (changeType == null && progressJson == null) {
                return Optional.empty();
            }
            if (!SalesOrder.ARRIVAL_CHANGE_TYPE.equals(changeType) || progressJson == null) {
                throw new SalesOrderStatusConflictException("도착 진행 정보를 확인할 수 없습니다.");
            }

            ArrivalProgress progress = jsonMapper.readValue(progressJson, ArrivalProgress.class);
            if (progress.pendingAttempts() == null || progress.pendingAttempts().isEmpty()) {
                throw new SalesOrderStatusConflictException("도착 시도 정보를 확인할 수 없습니다.");
            }
            InventoryStockChangeRequest firstRequest =
                    jsonMapper.readValue(progress.requestJson(), InventoryStockChangeRequest.class);
            requireSameArrivalInput(request, progress, firstRequest);
            if (progress.keyMismatch() != null) {
                throw new StockChangeRejectedException(422, progress.keyMismatch());
            }
            return Optional.of(new PendingArrival(progress, firstRequest));
        });
    }

    private void requireSameArrivalInput(
            SalesOrderArrivalRequest request, ArrivalProgress progress,
            InventoryStockChangeRequest firstRequest
    ) {
        if (!Objects.equals(request.receivedDate(), firstRequest.businessDate())
                || !Objects.equals(request.arrivalDifferenceReasonCode(), progress.reasonCode())
                || !Objects.equals(request.arrivalDifferenceNote(), progress.note())) {
            throw new SalesOrderStatusConflictException("최초 도착 요청과 같은 날짜와 차이 정보를 입력해 주세요.");
        }

        Map<Integer, Integer> firstQuantities = new HashMap<>();
        for (InventoryStockChangeRequest.Line line : firstRequest.lines()) {
            firstQuantities.put(line.lineNo(), line.quantity());
        }

        for (SalesOrderArrivalRequest.Line line : request.lines()) {
            Integer firstQuantity = firstQuantities.remove(line.lineNo());
            if (firstQuantity == null || !firstQuantity.equals(line.receivedQuantity())) {
                throw new SalesOrderStatusConflictException("최초 도착 요청과 같은 품목과 수량을 입력해 주세요.");
            }
        }
        if (!firstQuantities.isEmpty()) {
            throw new SalesOrderStatusConflictException("최초 도착 요청의 모든 품목을 입력해 주세요.");
        }
    }

    private Optional<InventoryStockChangeResponse> lookupAppliedArrival(
            InventoryStockChangeClient client, String soNumber
    ) {
        InventoryStockChangeResultResponse lookup =
                client.findResult(soNumber, SalesOrder.ARRIVAL_CHANGE_TYPE);
        requireStockChangeNotVoided(lookup, "도착");
        return lookup.status() == Status.APPLIED
                ? Optional.of(lookup.result()) : Optional.empty();
    }

    public SalesOrderStatus arriveSalesOrder(
            String soNumber, String branchWarehouseCode, SalesOrderArrivalRequest request,
            InventoryStockChangeRequest.Actor actor
    ) {
        salesOrderRepository.findBySoNumberAndToWarehouseCode(soNumber, branchWarehouseCode)
                .orElseThrow(SalesOrderNotFoundException::new);

        return withArrivalLock(soNumber, () -> {
            TransactionTemplate transaction = new TransactionTemplate(transactionManager);
            transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

            Optional<PendingArrival> pending = findPendingArrival(transaction, soNumber, branchWarehouseCode, request);
            InventoryStockChangeClient client = requireStockChangeClient();
            try {
                if (pending.isEmpty()) {
                    return finishArrival(dispatchFirstArrival(
                            transaction, client, soNumber, branchWarehouseCode, request, actor));
                }
                return recoverArrival(transaction, client, pending.get());
            } catch (StockChangeRejectedException rejection) {
                if (isStockChangeVoided(rejection)) {
                    throw stockChangeVoidedConflict("도착");
                }
                if (isStockChangeKeyMismatch(rejection)) {
                    recordArrivalKeyMismatch(transaction, soNumber, branchWarehouseCode, rejection.getError());
                    logArrivalKeyMismatch(client, soNumber);
                }
                throw rejection;
            }
        });
    }

    private SalesOrderStatus withArrivalLock(String soNumber, Supplier<SalesOrderStatus> action) {
        String sql = "SELECT pg_try_advisory_lock(hashtextextended(?, 0))";
        Connection connection = null;
        try {
            connection = DriverManager.getConnection(
                    arrivalLockDataSource.determineUrl(),
                    arrivalLockDataSource.determineUsername(),
                    arrivalLockDataSource.determinePassword());
            try (var statement = connection.prepareStatement(sql)) {
                statement.setString(1, "sales:arrival:" + soNumber);
                statement.setQueryTimeout(5);
                try (var result = statement.executeQuery()) {
                    if (!result.next() || !result.getBoolean(1)) {
                        throw new SalesOrderStatusConflictException("이미 도착 처리 중인 발주입니다.");
                    }
                }
            }
            return action.get();
        } catch (SQLException error) {
            throw new IllegalStateException("도착 처리 잠금을 확인할 수 없습니다.", error);
        } finally {
            if (connection != null) {
                try {
                    connection.close();
                } catch (SQLException error) {
                    log.warn("도착 잠금 연결 정리 실패. 주문번호={}", soNumber, error);
                }
            }
        }
    }

    private SalesOrderStatus recoverArrival(
            TransactionTemplate transaction, InventoryStockChangeClient client, PendingArrival pending
    ) {
        String soNumber = pending.firstRequest().orderNo();
        Optional<InventoryStockChangeResponse> applied = lookupAppliedArrival(client, soNumber);
        if (applied.isPresent()) {
            String previousAttemptId = pending.progress().pendingAttempts().iterator().next();
            return finishArrival(new ArrivalDispatch(pending.progress(), previousAttemptId, applied.get()));
        }

        Supplier<InventoryStockChangeResponse> resend = client.prepareChange(pending.progress().requestJson());
        String attemptId = recordArrivalRetry(transaction, pending);
        InventoryStockChangeResponse result;
        try {
            result = sendArrivalWithLookup(client, soNumber, resend);
        } catch (StockChangeRejectedException rejection) {
            if (isStockChangeKeyMismatch(rejection) || isStockChangeVoided(rejection)) {
                throw rejection;
            }
            throw new StockChangeUnavailableException("이전 도착 결과를 아직 확인할 수 없습니다.", rejection);
        }
        return finishArrival(new ArrivalDispatch(pending.progress(), attemptId, result));
    }

    private String recordArrivalRetry(TransactionTemplate transaction, PendingArrival pending) {
        String attemptId = UUID.randomUUID().toString();
        transaction.executeWithoutResult(status -> {
            InventoryStockChangeRequest request = pending.firstRequest();
            SalesOrder order = salesOrderRepository
                    .findForUpdateBySoNumberAndToWarehouseCode(request.orderNo(), request.warehouseCode())
                    .orElseThrow(SalesOrderNotFoundException::new);
            ArrivalProgress saved = requireSameArrivalProgress(order, pending.progress());

            order.saveArrivalProgress(jsonMapper.writeValueAsString(saved.withAttempt(attemptId)));
        });
        return attemptId;
    }

    private void recordArrivalKeyMismatch(
            TransactionTemplate transaction, String soNumber, String branchWarehouseCode, ApiResponse.ErrorBody error
    ) {
        transaction.executeWithoutResult(status -> {
            SalesOrder order = salesOrderRepository.findForUpdateBySoNumberAndToWarehouseCode(
                            soNumber, branchWarehouseCode)
                    .orElseThrow(SalesOrderNotFoundException::new);
            if (order.getStatus() != SalesOrderStatus.SHIPPED
                    || !SalesOrder.ARRIVAL_CHANGE_TYPE.equals(order.getInventoryChangeType())
                    || order.getInventoryRequest() == null) {
                throw new SalesOrderStatusConflictException("도착 진행 정보가 변경되었습니다.");
            }

            ArrivalProgress saved = jsonMapper.readValue(order.getInventoryRequest(), ArrivalProgress.class);
            // The result lookup cannot verify differences in the original actor.
            order.saveArrivalProgress(jsonMapper.writeValueAsString(saved.withKeyMismatch(error)));
        });
    }

    private void logArrivalKeyMismatch(InventoryStockChangeClient client, String soNumber) {
        try {
            var lookup = client.findResult(soNumber, SalesOrder.ARRIVAL_CHANGE_TYPE);
            log.warn("Inventory 도착 본문 충돌. 주문번호={}, 결과 조회={}", soNumber, lookup.status());
        } catch (StockChangeUnavailableException error) {
            log.warn("Inventory 도착 본문 충돌 후 결과 조회 실패. 주문번호={}", soNumber);
        }
    }

    private record PendingArrival(ArrivalProgress progress, InventoryStockChangeRequest firstRequest) {
    }

    public static class InvalidArrivalRequestException extends IllegalArgumentException {
        private final String field;

        public InvalidArrivalRequestException(String field, String message) {
            super(message);
            this.field = field;
        }

        public String getField() {
            return field;
        }
    }

    private static InventoryStockChangeRequest createShipmentStockRequest(
            SalesOrder order,
            LocalDate shippedDate,
            List<SalesOrderLine> orderLines,
            InventoryStockChangeRequest.Actor actor
    ) {
        List<InventoryStockChangeRequest.Line> lines = orderLines.stream()
                .map(line -> new InventoryStockChangeRequest.Line(
                        line.getLineNo(),
                        line.getSku(),
                        line.getOrderedQuantity()
                ))
                .toList();

        return new InventoryStockChangeRequest(
                SalesOrder.SHIPMENT_CHANGE_TYPE,
                order.getSoNumber(),
                order.getFromWarehouseCode(),
                order.getToWarehouseCode(),
                shippedDate,
                actor,
                lines
        );
    }

    public static class InvalidShipmentRequestException extends IllegalArgumentException {

        public InvalidShipmentRequestException(String message) {
            super(message);
        }
    }

    @Transactional(readOnly = true)
    public WarehouseOutboundStatusResponse getWarehouseOutboundStatus(String warehouseCode) {
        SalesOrderRepository.BranchShipmentStatus shipmentStatus =
                salesOrderRepository.findBranchShipmentStatus(warehouseCode);

        return new WarehouseOutboundStatusResponse(
                shipmentStatus.getHasShippedOrders(),
                shipmentStatus.getHasUnresolvedShipment()
        );
    }

    public SalesOrderDetailResponse getSalesOrder(String soNumber) {
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        transaction.setReadOnly(true);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        SalesOrderDetail detail = transaction.execute(status -> readOrderDetail(findSalesOrder(soNumber)));

        Map<String, Integer> availableQuantities =
                findAvailableQuantities(detail.order().getFromWarehouseCode(), detail.lines());
        return toDetailResponse(detail, availableQuantities);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public SalesOrderDetailResponse getBranchSalesOrder(String soNumber, String branchWarehouseCode) {
        SalesOrder order = salesOrderRepository.findBySoNumberAndToWarehouseCode(soNumber, branchWarehouseCode)
                .orElseThrow(SalesOrderNotFoundException::new);
        return toDetailResponse(readOrderDetail(order), Map.of());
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
            String keyword,
            boolean delayed
    ) {
        return findList(request, startDate, endDate, statuses,
                normalize(warehouseCode), keyword, HQ_SORTS, true, delayed);
    }

    public PageResponse<SalesOrderListItemResponse> listBranchSalesOrders(
            SalesOrderListRequest request,
            LocalDate startDate,
            LocalDate endDate,
            List<SalesOrderStatus> statuses,
            String branchWarehouseCode,
            String keyword,
            boolean delayed
    ) {
        if (branchWarehouseCode == null || !branchWarehouseCode.startsWith("WH-BR-")) {
            throw new AccessDeniedException("지점 소속을 확인할 수 없습니다.");
        }
        return findList(request, startDate, endDate, statuses,
                branchWarehouseCode, keyword, BRANCH_SORTS, false, delayed);
    }

    private PageResponse<SalesOrderListItemResponse> findList(
            SalesOrderListRequest request,
            LocalDate startDate,
            LocalDate endDate,
            List<SalesOrderStatus> requestedStatuses,
            String warehouseCode,
            String keyword,
            Set<String> allowedSorts,
            boolean headquartersView,
            boolean delayed
    ) {
        validateDate("startDate", startDate);
        validateDate("endDate", endDate);

        LocalDate today = LocalDate.now(SEOUL_ZONE);
        LocalDate end = endDate == null ? today : endDate;
        LocalDate requestedStart = startDate == null ? end.minusDays(DEFAULT_PERIOD_DAYS - 1L) : startDate;
        LocalDate start = requestedStart.isBefore(MIN_LIST_DATE) ? MIN_LIST_DATE : requestedStart;
        String rangeField = endDate == null ? "startDate" : "endDate";
        if (start.isAfter(end)) {
            throw new InvalidListRequestException(rangeField, "시작일은 종료일보다 늦을 수 없습니다.");
        }
        long periodDays = ChronoUnit.DAYS.between(start, end) + 1;
        if (periodDays > MAX_LIST_PERIOD_DAYS) {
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
        String[] matchingWarehouseCodes = findMatchingWarehouseCodes(search, headquartersView);

        int pageSize = Integer.parseInt(request.size());
        long offset = (request.page() - 1L) * pageSize;

        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        transaction.setReadOnly(true);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        return transaction.execute(status -> {
            long totalCount = salesOrderRepository.countListRows(
                    start, end, statusNames, warehouseCode, headquartersView, search, matchingWarehouseCodes,
                    delayed, today);
            int totalPages = Math.toIntExact(totalCount / pageSize + (totalCount % pageSize == 0 ? 0 : 1));
            if (offset >= totalCount) {
                return new PageResponse<>(List.of(), totalCount, totalPages);
            }

            List<SalesOrderListRow> rows = salesOrderRepository.findListRows(
                    start, end, statusNames, warehouseCode, headquartersView, search, matchingWarehouseCodes,
                    delayed, today, sort, request.direction(), pageSize, offset);
            List<SalesOrderListItemResponse> items = rows.stream()
                    .map(row -> new SalesOrderListItemResponse(
                            row.getSoNumber(),
                            row.getRequestedDate(),
                            row.getRequestedDeliveryDate(),
                            Math.toIntExact(row.getLineCount()),
                            row.getTotalQuantity(),
                            row.getTotalQuantityUnit(),
                            SalesOrderStatus.valueOf(row.getStatus()),
                            row.getBranchCode(),
                            row.getTotalAmount(),
                            row.getRequesterEmployeeNumber(),
                            headquartersView ? row.getRequesterName() : null,
                            headquartersView ? row.getRequesterRole() : null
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

    private String requireActiveSupplyWarehouse(String branchWarehouseCode) {
        WarehouseDetails branch = inventoryWarehouseClient
                .orElseThrow(() -> new WarehouseLookupUnavailableException("Inventory 창고 조회가 설정되지 않았습니다."))
                .findByCode(branchWarehouseCode)
                .orElseThrow(() -> new InvalidCreateRequestException("warehouseCode", "소속 지점 창고를 찾을 수 없습니다."));

        if (!"BRANCH".equals(branch.type()) || !Boolean.TRUE.equals(branch.active())) {
            throw new InvalidCreateRequestException("warehouseCode", "활성 지점에서만 발주를 제출할 수 있습니다.");
        }

        SupplyWarehouse supply = branch.supplyWarehouse();
        if (supply == null || !supply.code().startsWith("WH-HQ-") || !Boolean.TRUE.equals(supply.active())) {
            throw new InvalidCreateRequestException("warehouseCode", "지점의 활성 담당 본사 창고를 확인해 주세요.");
        }

        return supply.code();
    }

    private SalesOrder findSalesOrder(String soNumber) {
        return salesOrderRepository.findBySoNumber(soNumber)
                .orElseThrow(SalesOrderNotFoundException::new);
    }

    private static void requireRequested(SalesOrder order, String message) {
        if (order.getStatus() != SalesOrderStatus.REQUESTED) {
            throw new SalesOrderStatusConflictException(message);
        }
    }

    private void validateApprovalWarehouses(SalesOrder order) {
        InventoryWarehouseClient inventory = inventoryWarehouseClient
                .orElseThrow(() -> new WarehouseLookupUnavailableException("Inventory 창고 조회가 설정되지 않았습니다."));

        requireActiveApprovalWarehouse(inventory, order.getToWarehouseCode(), "BRANCH");
        requireActiveApprovalWarehouse(inventory, order.getFromWarehouseCode(), "HQ");
    }

    private void requireActiveApprovalWarehouse(
            InventoryWarehouseClient inventory, String warehouseCode, String expectedType
    ) {
        WarehouseDetails warehouse = inventory.findByCode(warehouseCode)
                .orElseThrow(() -> new ApprovalPrerequisiteException("WAREHOUSE_NOT_FOUND",
                        "주문에 지정된 창고를 찾을 수 없습니다."));

        if (!expectedType.equals(warehouse.type())) {
            throw new ApprovalPrerequisiteException("VALIDATION_ERROR",
                    "주문에 지정된 창고의 유형을 확인해 주세요.");
        }
        if (!Boolean.TRUE.equals(warehouse.active())) {
            throw new ApprovalWarehouseInactiveException("주문에 지정된 창고가 비활성 상태입니다.");
        }
    }

    private void validateApprovalItems(List<SalesOrderLine> orderLines) {
        List<String> skus = orderLines.stream()
                .map(SalesOrderLine::getSku)
                .distinct()
                .toList();
        Map<String, LookupItem> itemsBySku = lookupItemsBySku(skus);

        for (String sku : skus) {
            LookupItem item = itemsBySku.get(sku);
            if (item == null) {
                throw new ApprovalPrerequisiteException("ITEM_NOT_FOUND", "존재하지 않는 부품입니다. " + sku);
            }
            if (!item.active()) {
                throw new ApprovalPrerequisiteException("ITEM_INACTIVE", "비활성 부품은 승인할 수 없습니다. " + sku);
            }
        }
    }

    private List<PreparedCreateLine> prepareCreateLines(SalesOrderCreateRequest request) {
        List<SalesOrderCreateRequest.Line> lines = normalizeCreateLines(request.lines());
        List<String> skus = lines.stream()
                .map(SalesOrderCreateRequest.Line::sku)
                .toList();

        Map<String, LookupItem> itemsBySku = lookupItemsBySku(skus);

        List<PreparedCreateLine> preparedLines = new ArrayList<>(lines.size());
        for (int index = 0; index < lines.size(); index++) {
            SalesOrderCreateRequest.Line line = lines.get(index);
            LookupItem item = itemsBySku.get(line.sku());
            String field = "lines[" + index + "].sku";

            if (item == null) {
                throw new InvalidCreateRequestException(field, "존재하지 않는 부품 코드입니다.");
            }
            if (!item.active()) {
                throw new InvalidCreateRequestException(field, "활성 부품만 발주할 수 있습니다.");
            }
            preparedLines.add(snapshotCreateLine(item, line.quantity()));
        }
        return List.copyOf(preparedLines);
    }

    static PreparedCreateLine snapshotCreateLine(LookupItem item, int quantity) {
        if (item.name() == null || item.name().isBlank() || item.name().length() > 200
                || item.unit() == null || item.unit().isBlank() || item.unit().length() > 8
                || item.unitPrice() == null || item.unitPrice() < 0) {
            throw new ItemLookupUnavailableException("Item 응답에 저장할 부품 정보가 올바르지 않습니다.");
        }

        return new PreparedCreateLine(
                item.sku(), quantity, item.name(), item.unit(), BigDecimal.valueOf(item.unitPrice())
        );
    }

    Map<String, LookupItem> lookupItemsBySku(List<String> skus) {
        ItemLookupResponse result = itemLookupClient
                .orElseThrow(() -> new ItemLookupUnavailableException("Item 서비스 조회가 설정되지 않았습니다."))
                .lookup(skus);

        Set<String> remainingSkus = new HashSet<>(skus);
        Map<String, LookupItem> itemsBySku = new HashMap<>();
        for (LookupItem item : result.items()) {
            if (item == null || item.active() == null || !remainingSkus.remove(item.sku())) {
                throw new ItemLookupUnavailableException("Item의 부품 조회 응답이 올바르지 않습니다.");
            }
            itemsBySku.put(item.sku(), item);
        }
        for (String missingSku : result.missingSkus()) {
            if (!remainingSkus.remove(missingSku)) {
                throw new ItemLookupUnavailableException("Item의 미등록 부품 응답이 올바르지 않습니다.");
            }
        }
        if (!remainingSkus.isEmpty()) {
            throw new ItemLookupUnavailableException("Item 응답에 요청한 SKU가 빠져 있습니다.");
        }
        return itemsBySku;
    }

    public record Requester(String employeeNumber, String name, String role) {
    }

    record PreparedCreateLine(String sku, int quantity, String name, String unit, BigDecimal unitPrice) {
    }

    private static List<SalesOrderCreateRequest.Line> normalizeCreateLines(
            List<SalesOrderCreateRequest.Line> lines
    ) {
        Set<String> seenSkus = new HashSet<>();
        List<SalesOrderCreateRequest.Line> normalizedLines = new ArrayList<>(lines.size());

        for (int index = 0; index < lines.size(); index++) {
            SalesOrderCreateRequest.Line line = lines.get(index);
            String sku = normalize(line.sku()).toUpperCase(Locale.ROOT);
            String field = "lines[" + index + "].sku";

            if (!CREATE_SKU_PATTERN.matcher(sku).matches()) {
                throw new InvalidCreateRequestException(field,
                        "부품 코드는 영문자, 숫자, 하이픈으로 1~50자여야 합니다.");
            }

            if (!seenSkus.add(sku)) {
                throw new InvalidCreateRequestException(field, "같은 부품은 한 번만 추가해 주세요.");
            }

            normalizedLines.add(new SalesOrderCreateRequest.Line(sku, line.quantity()));
        }

        return List.copyOf(normalizedLines);
    }

    public static class InvalidCreateRequestException extends IllegalArgumentException {

        private final String field;

        public InvalidCreateRequestException(String field, String message) {
            super(message);
            this.field = field;
        }

        public String getField() {
            return field;
        }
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

    private Map<String, Integer> findAvailableQuantities(
            String warehouseCode, List<SalesOrderLine> orderLines
    ) {
        if (inventoryWarehouseClient.isEmpty() || orderLines.isEmpty()) {
            return Map.of();
        }

        try {
            return quantitiesBySku(loadStockAvailability(warehouseCode, orderLines));
        } catch (StockLookupUnavailableException exception) {
            log.warn("발주 상세의 가용재고를 조회하지 못했습니다. warehouseCode={}, reason={}",
                    warehouseCode, exception.getMessage());
            return Map.of();
        }
    }

    private StockAvailability loadStockAvailability(
            String warehouseCode, List<SalesOrderLine> orderLines
    ) {
        List<String> skus = orderLines.stream()
                .map(SalesOrderLine::getSku)
                .distinct()
                .toList();

        return inventoryWarehouseClient
                .orElseThrow(() -> new StockLookupUnavailableException("가용재고 조회가 설정되지 않았습니다."))
                .getStockAvailability(warehouseCode, skus);
    }

    private static Map<String, Integer> quantitiesBySku(StockAvailability stock) {
        Map<String, Integer> quantities = new HashMap<>();

        for (var item : stock.items()) {
            quantities.put(item.sku(), item.availableQuantity());
        }

        return quantities;
    }

    private void validateApprovalStock(SalesOrder order, List<SalesOrderLine> orderLines) {
        StockAvailability stock = loadStockAvailability(order.getFromWarehouseCode(), orderLines);

        if (!Boolean.TRUE.equals(stock.warehouseActive())) {
            throw new ApprovalWarehouseInactiveException();
        }

        Map<String, Integer> quantities = quantitiesBySku(stock);
        List<ApprovalStockShortage> shortages = new ArrayList<>();

        for (SalesOrderLine line : orderLines) {
            Integer availableQuantity = quantities.get(line.getSku());

            if (availableQuantity == null) {
                throw new InventoryWarehouseClient.StockLookupUnavailableException("주문 품목의 가용재고를 확인할 수 없습니다.");
            }

            int requestedQuantity = line.getOrderedQuantity();
            if (requestedQuantity > availableQuantity) {
                shortages.add(new ApprovalStockShortage(
                        line.getSku(), requestedQuantity, availableQuantity));
            }
        }

        if (!shortages.isEmpty()) {
            throw new ApprovalStockInsufficientException(shortages);
        }
    }

    public record ApprovalStockShortage(
            String sku, int requestedQuantity, int availableQuantity
    ) {
    }

    public static class ApprovalStockInsufficientException extends RuntimeException {

        private final List<ApprovalStockShortage> items;

        public ApprovalStockInsufficientException(List<ApprovalStockShortage> items) {
            super("가용재고가 부족한 품목이 있습니다.");
            this.items = List.copyOf(items);
        }

        public List<ApprovalStockShortage> getItems() {
            return items;
        }
    }

    public static class ApprovalWarehouseInactiveException extends RuntimeException {

        public ApprovalWarehouseInactiveException() {
            super("출고 창고가 비활성 상태입니다.");
        }

        public ApprovalWarehouseInactiveException(String message) {
            super(message);
        }
    }

    public static class SalesOrderStatusConflictException extends RuntimeException {

        public SalesOrderStatusConflictException(String message) {
            super(message);
        }
    }

    public static class RejectionMemoRequiredException extends RuntimeException {

        public RejectionMemoRequiredException() {
            super("반려 사유가 기타일 때는 메모를 입력해 주세요.");
        }
    }

    public static class ApprovalPrerequisiteException extends RuntimeException {

        private final String code;

        public ApprovalPrerequisiteException(String code, String message) {
            super(message);
            this.code = code;
        }

        public String getCode() {
            return code;
        }
    }

    private SalesOrderDetail readOrderDetail(SalesOrder order) {
        List<SalesOrderLine> orderLines = salesOrderLineRepository.findAllBySoIdOrderByLineNoAsc(order.getId());
        Optional<SalesDelivery> delivery = salesDeliveryRepository.findById(order.getId());
        return new SalesOrderDetail(order, orderLines, delivery);
    }

    private SalesOrderDetailResponse toDetailResponse(
            SalesOrderDetail detail, Map<String, Integer> availableQuantities
    ) {
        SalesOrder order = detail.order();
        Optional<SalesDelivery> delivery = detail.delivery();
        boolean arrivalConfirmed = order.getStatus() == SalesOrderStatus.RECEIVED;

        List<SalesOrderLineResponse> lines = new ArrayList<>();
        BigDecimal totalAmount = BigDecimal.ZERO;

        for (SalesOrderLine line : detail.lines()) {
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
                    availableQuantities.get(line.getSku()),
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
                order.getRequesterNameSnapshot(),
                order.getRequestedDate(),
                order.getRequestedAt(),
                order.getRequestedDeliveryDate(),
                order.getNote(),
                order.getApprovedBy(),
                order.getApprovedByNameSnapshot(),
                order.getApprovedDate(),
                order.getApprovedAt(),
                order.getRejectionReasonCode(),
                order.getRejectionNote(),
                order.getCanceledBy(),
                order.getCanceledByNameSnapshot(),
                order.getCanceledAt(),
                delivery.map(SalesDelivery::getShippedBy).orElse(null),
                delivery.map(SalesDelivery::getShippedByNameSnapshot).orElse(null),
                delivery.map(SalesDelivery::getShippedDate).orElse(null),
                delivery.map(SalesDelivery::getShippedAt).orElse(null),
                delivery.map(SalesDelivery::getReceivedBy).orElse(null),
                delivery.map(SalesDelivery::getReceivedByNameSnapshot).orElse(null),
                delivery.map(SalesDelivery::getReceivedDate).orElse(null),
                delivery.map(SalesDelivery::getReceivedAt).orElse(null),
                delivery.map(SalesDelivery::getArrivalDifferenceReasonCode).orElse(null),
                delivery.map(SalesDelivery::getArrivalDifferenceNote).orElse(null),
                totalAmount,
                lines
        );
    }

    private record SalesOrderDetail(
            SalesOrder order, List<SalesOrderLine> lines, Optional<SalesDelivery> delivery
    ) {
    }
}
