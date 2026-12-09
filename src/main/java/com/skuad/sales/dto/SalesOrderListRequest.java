package com.skuad.sales.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;

public record SalesOrderListRequest(
        @Min(value =1, message = "페이지 번호는 1 이상이어야 합니다.")
        Integer page,

        @Pattern(regexp = "10|20|50", message = "페이지 크기는 10, 20, 50 중 하나여야 합니다.")
        String size,

        String sort,

        @Pattern(regexp = "asc|desc", message = "정렬 방향은 asc 또는 desc여야 합니다.")
        String direction
        ) {
    public SalesOrderListRequest {
        page = page == null ? 1 : page;
        size = size == null ? "20" : size;
        direction = direction == null ? "desc" : direction;
    }
}
