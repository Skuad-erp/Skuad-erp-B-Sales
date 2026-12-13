package com.skuad.sales.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.annotation.JsonDeserialize;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;

public record SalesOrderCreateRequest(
        @NotNull(message = "도착 희망일을 입력해 주세요.")
        @JsonDeserialize(using = DesiredArrivalDateDeserializer.class)
        LocalDate desiredArrivalDate,

        @Pattern(regexp = "NORMAL|URGENT", message = "긴급도는 NORMAL 또는 URGENT여야 합니다.")
        String urgency,

        @Size(max = 500, message = "메모는 500자 이하여야 합니다.")
        String memo,

        @NotNull(message = "발주 품목을 입력해 주세요.")
        @Size(min = 1, max = 100, message = "품목은 1줄 이상 100줄 이하로 입력해 주세요.")
        List<@NotNull(message = "빈 품목은 입력할 수 없습니다.") @Valid Line> lines
) {
    public record Line(
            @NotBlank(message = "부품 코드를 입력해 주세요.")
            @Size(max = 64, message = "부품 코드는 64자 이하여야 합니다.")
            String sku,

            @JsonDeserialize(using = QuantityDeserializer.class)
            @NotNull(message = "요청 수량을 입력해 주세요.")
            @Positive(message = "요청 수량은 1 이상이어야 합니다.")
            Integer quantity
    ) {
    }

    public static final class DesiredArrivalDateDeserializer extends ValueDeserializer<LocalDate> {

        @Override
        public LocalDate deserialize(JsonParser parser, DeserializationContext context) {
            if (!parser.hasToken(JsonToken.VALUE_STRING)) {
                return context.reportInputMismatch(LocalDate.class, "도착 희망일은 yyyy-MM-dd 형식이어야 합니다.");
            }
            try {
                return LocalDate.parse(parser.getString());
            } catch (DateTimeParseException exception) {
                return context.reportInputMismatch(LocalDate.class, "도착 희망일은 yyyy-MM-dd 형식이어야 합니다.");
            }
        }
    }

    public static final class QuantityDeserializer extends ValueDeserializer<Integer> {

        @Override
        public Integer deserialize(JsonParser parser, DeserializationContext context) {
            if (!parser.hasToken(JsonToken.VALUE_NUMBER_INT)) {
                return context.reportInputMismatch(Integer.class, "요청 수량은 정수여야 합니다.");
            }
            return parser.getIntValue();
        }
    }
}