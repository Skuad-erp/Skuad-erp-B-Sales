package com.skuad.sales.dto;

import jakarta.validation.constraints.NotNull;

import java.time.LocalDate;

public record SalesOrderShipRequest(
        @NotNull(message = "실제 출고일을 입력해 주세요.")
        LocalDate shippedDate
) {
}