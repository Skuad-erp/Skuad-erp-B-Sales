package com.skuad.sales.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import tools.jackson.databind.annotation.JsonDeserialize;

public record SalesOrderAutoReplenishRequest(
        @NotNull(message = "현장 사용 번호를 입력해 주세요.")
        @Pattern(regexp = "USE-[0-9]{4}-[0-9]{4}", message = "현장 사용 번호는 USE-YYYY-NNNN 형식이어야 합니다.")
        String usageNo,

        @NotBlank(message = "수령 지점 창고 코드를 입력해 주세요.")
        @Size(max = 20, message = "창고 코드는 20자 이하여야 합니다.")
        String warehouseCode,

        @NotNull(message = "부품 코드를 입력해 주세요.")
        @Pattern(regexp = "[A-Z0-9-]{1,50}", message = "부품 코드는 대문자 영문, 숫자, 하이픈으로 1~50자여야 합니다.")
        String sku,

        @NotNull(message = "발주 수량을 입력해 주세요.")
        @Positive(message = "발주 수량은 1 이상이어야 합니다.")
        @JsonDeserialize(using = SalesOrderCreateRequest.QuantityDeserializer.class)
        Integer quantity,

        @NotNull(message = "현장 사용 등록자를 입력해 주세요.")
        @Valid
        RequestedBy requestedBy
) {
    public record RequestedBy(
            @NotBlank(message = "현장 사용 등록자 사번을 입력해 주세요.")
            @Size(max = 32, message = "사번은 32자 이하여야 합니다.")
            String employeeNumber,

            @NotBlank(message = "현장 사용 등록자 이름을 입력해 주세요.")
            String name
    ) {
    }
}