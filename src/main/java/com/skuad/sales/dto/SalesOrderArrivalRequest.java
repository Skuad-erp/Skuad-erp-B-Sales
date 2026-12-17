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

public record SalesOrderArrivalRequest(
        @NotNull(message = "실제 도착일을 입력해 주세요.")
        @JsonDeserialize(using = ArrivalDateDeserializer.class)
        LocalDate receivedDate,

        @Pattern(regexp = "MISSING_INBOUND|DAMAGED|OTHER", message = "허용된 도착 차이 사유를 선택해 주세요.")
        String arrivalDifferenceReasonCode,

        @Size(max = 500, message = "도착 차이 메모는 500자 이하여야 합니다.")
        @Pattern(regexp = "[^\\x00]*", message = "도착 차이 메모에 사용할 수 없는 문자가 포함되어 있습니다.")
        String arrivalDifferenceNote,

        @NotEmpty(message = "도착 품목을 입력해 주세요.")
        @Size(max = 100, message = "도착 품목은 최대 100줄까지 입력할 수 있습니다.")
        List<@NotNull(message = "빈 품목은 입력할 수 없습니다.") @Valid Line> lines
) {
    public record Line(
            @NotNull(message = "품목 줄 번호를 입력해 주세요.")
            @Positive(message = "품목 줄 번호는 1 이상이어야 합니다.")
            @JsonDeserialize(using = ArrivalIntegerDeserializer.class)
            Integer lineNo,

            @NotNull(message = "실제 도착 수량을 입력해 주세요.")
            @PositiveOrZero(message = "실제 도착 수량은 0 이상이어야 합니다.")
            @JsonDeserialize(using = ArrivalIntegerDeserializer.class)
            Integer receivedQuantity
    ) {
    }

    public static final class ArrivalDateDeserializer extends ValueDeserializer<LocalDate> {
        @Override
        public LocalDate deserialize(JsonParser parser, DeserializationContext context) {
            if (!parser.hasToken(JsonToken.VALUE_STRING)) {
                return context.reportInputMismatch(LocalDate.class, "실제 도착일은 yyyy-MM-dd 형식이어야 합니다.");
            }
            try {
                return LocalDate.parse(parser.getString());
            } catch (DateTimeParseException exception) {
                return context.reportInputMismatch(LocalDate.class, "실제 도착일은 yyyy-MM-dd 형식이어야 합니다.");
            }
        }
    }

    public static final class ArrivalIntegerDeserializer extends ValueDeserializer<Integer> {
        @Override
        public Integer deserialize(JsonParser parser, DeserializationContext context) {
            if (!parser.hasToken(JsonToken.VALUE_NUMBER_INT)) {
                return context.reportInputMismatch(Integer.class, "품목 줄 번호와 실제 도착 수량은 정수여야 합니다.");
            }
            return parser.getIntValue();
        }
    }
}
