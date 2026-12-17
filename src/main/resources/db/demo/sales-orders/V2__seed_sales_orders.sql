-- 팀 데모 CSV의 날짜는 업무일로 보존하고, 기록이 없는 처리 시각은 비워 둔다.
INSERT INTO sales_orders (
    so_number, from_warehouse_code, to_warehouse_code, status,
    requested_by, requested_date, approved_by, approved_date, note
)
VALUES
    ('SO-2026-0001', 'WH-HQ-001', 'WH-BR-001', 'RECEIVED',
     'BR003', DATE '2026-04-20', 'HQ001', DATE '2026-04-21', '정상 도착 완료'),
    ('SO-2026-0002', 'WH-HQ-001', 'WH-BR-001', 'APPROVED',
     'BR003', DATE '2026-05-15', 'HQ001', DATE '2026-05-16', '도착 확인 대기'),
    ('SO-2026-0003', 'WH-HQ-001', 'WH-BR-001', 'APPROVED',
     'BR002', DATE '2026-05-22', 'HQ001', DATE '2026-05-23', '정민수 정비사 모바일 등록 · 도착 확인 대기'),
    ('SO-2026-0004', 'WH-HQ-001', 'WH-BR-001', 'REQUESTED',
     'BR003', DATE '2026-05-25', NULL, NULL, '본사 검토 대기'),
    ('SO-2026-0005', 'WH-HQ-002', 'WH-BR-038', 'REQUESTED',
     'BR004', DATE '2026-05-26', NULL, NULL, '부산 창고 브레이크 패드 가용 재고 부족 — 승인 거부 시연용'),
    ('SO-2026-0006', 'WH-HQ-003', 'WH-BR-053', 'APPROVED',
     'BR005', DATE '2026-05-24', 'HQ001', DATE '2026-05-25', '광주 창고 → 상무지점 · 도착 확인 대기');

INSERT INTO sales_order_lines (
    so_id, line_no, sku, name_snapshot, unit_snapshot,
    unit_price_snapshot, ordered_quantity, received_quantity
)
SELECT so.id, line.line_no, line.sku, line.item_name, line.unit,
       line.unit_price, line.ordered_quantity, line.received_quantity
FROM (
    VALUES
        ('SO-2026-0001', 1, 'OIL-FLT-001', '오일필터', 'EA', 3200, 50, 50),
        ('SO-2026-0001', 2, 'AIR-FLT-002', '에어필터', 'EA', 4500, 30, 30),
        ('SO-2026-0001', 3, 'WPR-BLD-24', '와이퍼 블레이드 24인치', 'EA', 12000, 20, 20),
        ('SO-2026-0002', 1, 'BRK-PAD-RR-001', '브레이크 패드 (후륜)', 'SET', 35000, 15, 0),
        ('SO-2026-0002', 2, 'BRK-FLU-DOT4-1L', '브레이크 액 DOT4 1L', 'EA', 6500, 10, 0),
        ('SO-2026-0003', 1, 'BAT-12V-60', '배터리 12V 60Ah', 'EA', 95000, 10, 0),
        ('SO-2026-0003', 2, 'BRK-PAD-FR-001', '브레이크 패드 (전륜)', 'SET', 38500, 8, 0),
        ('SO-2026-0004', 1, 'ENG-OIL-5W30-1L', '엔진오일 5W-30 1L', 'EA', 8500, 30, 0),
        ('SO-2026-0005', 1, 'BRK-PAD-FR-001', '브레이크 패드 (전륜)', 'SET', 38500, 10, 0),
        ('SO-2026-0005', 2, 'OIL-FLT-001', '오일필터', 'EA', 3200, 30, 0),
        ('SO-2026-0006', 1, 'BAT-12V-60', '배터리 12V 60Ah', 'EA', 95000, 6, 0),
        ('SO-2026-0006', 2, 'WSH-FLU-2L', '워셔액 2L', 'EA', 4500, 20, 0)
) AS line(so_number, line_no, sku, item_name, unit, unit_price, ordered_quantity, received_quantity)
JOIN sales_orders AS so ON so.so_number = line.so_number;

INSERT INTO sales_deliveries (so_id, received_date)
SELECT id, DATE '2026-04-22'
FROM sales_orders
WHERE so_number = 'SO-2026-0001';
