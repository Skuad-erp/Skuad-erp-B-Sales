package com.skuad.sales.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record SalesOrderRejectRequest(
        @NotBlank(message = "반려 사유를 선택해 주세요.")
        @Pattern(
                regexp = "OUT_OF_STOCK|POLICY_VIOLATION|DUPLICATE_REQUEST|OTHER",
                message = "허용된 반려 사유를 선택해 주세요."
        )
        String reasonCode,

        @Size(max = 500, message = "반려 메모는 500자 이하여야 합니다.")
        String memo
) {
}