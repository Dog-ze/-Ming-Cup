package com.example.backend.record.dto;

import com.example.backend.common.GlobalExceptionHandler;
import com.example.backend.record.TeaRecordController;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class TeaRecordSaveRequestValidationTest {

    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    private final MockMvc mockMvc = MockMvcBuilders
            .standaloneSetup(new TeaRecordController(null))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

    @Test
    void acceptsNullPriceBecausePriceIsOptional() {
        assertThat(validator.validate(request(null))).isEmpty();
    }

    @Test
    void acceptsMissingOperationIdForLegacyClients() {
        assertThat(validator.validate(request(null, null))).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "12345678", "record_12345678", "record-12345678", "ABCDEFGH",
            "record_123456789012345678901234567890123456789012345678901234"
    })
    void acceptsOperationIdWithAllowedCharactersAndLength(String operationId) {
        assertThat(operationId).hasSizeBetween(8, 64);
        assertThat(validator.validate(request(null, operationId))).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "", "1234567", "record id 123", "record/id/123", "record.id.123",
            "品茶记录123456", "record_123\n", " record_123", "record_123 "
    })
    void rejectsOperationIdWithInvalidLengthCharacterOrWhitespace(String operationId) {
        assertThat(validator.validate(request(null, operationId)))
                .extracting(violation -> violation.getMessage())
                .containsExactly("幂等标识应为 8 到 64 位字母、数字、下划线或连字符");
    }

    @Test
    void rejectsOverlongOperationId() {
        assertThat(validator.validate(request(null, "a".repeat(65))))
                .extracting(violation -> violation.getMessage())
                .containsExactly("幂等标识应为 8 到 64 位字母、数字、下划线或连字符");
    }

    @Test
    void rejectsMalformedOperationIdBeforeControllerEntersService() throws Exception {
        for (String path : List.of("/api/records", "/api/records/1")) {
            String body = """
                    {
                      "teaName": "西湖龙井",
                      "category": "绿茶",
                      "acquisitionMethod": "线上购买",
                      "rating": 5,
                      "operationId": "bad id"
                    }
                    """;
            var request = path.equals("/api/records") ? post(path) : put(path);
            mockMvc.perform(request
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(400))
                    .andExpect(jsonPath("$.msg").value("幂等标识应为 8 到 64 位字母、数字、下划线或连字符"));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "0.00", "12.50", "99999999.99"})
    void acceptsPriceWithinDecimal10_2Boundary(String price) {
        assertThat(validator.validate(request(new BigDecimal(price)))).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"-0.01", "-1"})
    void rejectsNegativePrice(String price) {
        assertThat(validator.validate(request(new BigDecimal(price))))
                .extracting(violation -> violation.getMessage())
                .containsExactly("价格不能小于 0");
    }

    @ParameterizedTest
    @ValueSource(strings = {"12.345", "12.500", "100000000", "100000000.00", "999999999.99"})
    void rejectsPriceBeyondEightIntegerOrTwoFractionDigits(String price) {
        assertThat(validator.validate(request(new BigDecimal(price))))
                .extracting(violation -> violation.getMessage())
                .containsExactly("价格最多 8 位整数、2 位小数");
    }

    @Test
    void rejectsTooManyFractionDigitsThroughCreateEndpointWithoutRounding() throws Exception {
        mockMvc.perform(post("/api/records")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody("12.345")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.msg").value("价格最多 8 位整数、2 位小数"));
    }

    @Test
    void rejectsTooLargePriceThroughUpdateEndpointBeforeDatabase() throws Exception {
        mockMvc.perform(put("/api/records/1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody("100000000")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.msg").value("价格最多 8 位整数、2 位小数"));
    }

    @Test
    void rejectsMalformedPriceAndWrongJsonTypeAsRequestParameterErrors() throws Exception {
        for (String priceLiteral : List.of("\"abc\"", "{}")) {
            mockMvc.perform(post("/api/records")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(requestBody(priceLiteral)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(400))
                    .andExpect(jsonPath("$.msg").value("请求参数格式不正确"));
        }
    }

    private TeaRecordSaveRequest request(BigDecimal price) {
        return request(price, null);
    }

    private TeaRecordSaveRequest request(BigDecimal price, String operationId) {
        return new TeaRecordSaveRequest(
                "西湖龙井", "绿茶", null, "线上购买",
                price, null, 5, null, null, operationId
        );
    }

    private String requestBody(String priceLiteral) {
        return """
                {
                  "teaName": "西湖龙井",
                  "category": "绿茶",
                  "acquisitionMethod": "线上购买",
                  "price": %s
                }
                """.formatted(priceLiteral);
    }
}
