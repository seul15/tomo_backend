package com.tomo.focus.dto.response;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.tomo.common.auth.exception.AuthErrorCode;
import com.tomo.common.exception.CommonErrorCode;
import com.tomo.common.exception.ErrorCode;
import com.tomo.focus.controller.docs.FocusStatisticsApiDocs;
import com.tomo.focus.dto.response.FocusStatisticsResponse.ChartPointResponse;
import com.tomo.focus.dto.response.FocusStatisticsResponse.ChartResponse;
import com.tomo.focus.dto.response.FocusStatisticsResponse.SummaryResponse;
import com.tomo.focus.service.model.FocusSessionPeriod;
import com.tomo.focus.service.model.FocusStatisticsResult;
import com.tomo.focus.service.model.FocusStatisticsResult.ChartPointResult;
import com.tomo.focus.service.model.FocusStatisticsResult.Granularity;
import io.swagger.v3.core.converter.ModelConverters;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.models.media.Schema;
import jakarta.servlet.http.HttpServletRequest;
import java.lang.reflect.Method;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class FocusStatisticsResponseTest {
  private final ObjectMapper objectMapper =
      new ObjectMapper()
          .registerModule(new JavaTimeModule())
          .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

  @Test
  @DisplayName("서비스의 모든 통계 값과 32비트 범위를 넘는 누적 시간을 손실 없이 응답에 매핑한다")
  void mapsStatisticsWithoutNarrowingLongValues() {
    // given
    FocusStatisticsResult result =
        new FocusStatisticsResult(
            FocusSessionPeriod.WEEK,
            LocalDate.of(2026, 10, 12),
            LocalDate.of(2026, 10, 18),
            true,
            5400,
            771L,
            3_000_000_000L,
            7200,
            -1800,
            Granularity.DAY,
            List.of(new ChartPointResult("2026-10-13", "화", 5400, true)));

    // when
    FocusStatisticsResponse response = FocusStatisticsResponse.from(result);
    JsonNode json = objectMapper.valueToTree(response);

    // then
    assertThat(response.period()).isEqualTo(FocusSessionPeriod.WEEK);
    assertThat(response.range().startDate()).isEqualTo(LocalDate.of(2026, 10, 12));
    assertThat(response.range().endDate()).isEqualTo(LocalDate.of(2026, 10, 18));
    assertThat(response.hasRecords()).isTrue();
    assertThat(response.summary()).isEqualTo(new SummaryResponse(5400, 771L, 3_000_000_000L));
    assertThat(response.comparison().previousFocusSeconds()).isEqualTo(7200);
    assertThat(response.comparison().differenceSeconds()).isEqualTo(-1800);
    assertThat(response.chart().granularity()).isEqualTo("DAY");
    assertThat(response.chart().points())
        .containsExactly(new ChartPointResponse("2026-10-13", "화", 5400, true));
    assertThat(json.path("summary").path("cumulativeFocusSeconds").longValue())
        .isEqualTo(3_000_000_000L);
    assertThat(json.path("chart").path("points").get(0).has("isCurrent")).isTrue();
    assertThat(json.path("chart").path("points").get(0).has("current")).isFalse();
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(longs = {0, 1800})
  @DisplayName("평균이 null인 DAY만 필드를 생략하고 주·월 평균 0초는 숫자로 보존한다")
  void omitsOnlyNullDailyAverage(Long average) {
    // given
    SummaryResponse summary = new SummaryResponse(12600, average, 360000);

    // when
    JsonNode json = objectMapper.valueToTree(summary);

    // then
    assertThat(json.has("dailyAverageSeconds")).isEqualTo(average != null);
    if (average != null) {
      assertThat(json.path("dailyAverageSeconds").longValue()).isEqualTo(average.longValue());
      assertThat(json.path("dailyAverageSeconds").isIntegralNumber()).isTrue();
    }
  }

  @Test
  @DisplayName("응답 그래프 목록은 입력 목록 변경과 반환 목록 변경으로부터 보호된다")
  void defensivelyCopiesChartPoints() {
    // given
    ChartPointResponse point = new ChartPointResponse("2026-10-13", "화", 5400, true);
    List<ChartPointResponse> original = new ArrayList<>(List.of(point));

    // when
    ChartResponse response = new ChartResponse("DAY", original);
    original.clear();

    // then
    assertThat(response.points()).containsExactly(point);
    assertThatThrownBy(() -> response.points().clear())
        .isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  @DisplayName("Scalar 응답 스키마의 모든 중첩 필드에 설명과 필수 여부가 있으며 평균 필드만 선택 사항이다")
  void documentsEveryResponseFieldAndOptionalAverage() {
    // given
    Map<String, List<String>> expectedFields =
        Map.of(
            "FocusStatisticsResponse",
            List.of("period", "range", "hasRecords", "summary", "comparison", "chart"),
            "FocusStatisticsRangeResponse",
            List.of("startDate", "endDate"),
            "FocusStatisticsSummaryResponse",
            List.of("focusSeconds", "dailyAverageSeconds", "cumulativeFocusSeconds"),
            "FocusStatisticsComparisonResponse",
            List.of("previousFocusSeconds", "differenceSeconds"),
            "FocusStatisticsChartResponse",
            List.of("granularity", "points"),
            "FocusStatisticsChartPointResponse",
            List.of("key", "label", "focusSeconds", "isCurrent"));

    // when
    Map<String, Schema> schemas =
        ModelConverters.getInstance().readAll(FocusStatisticsResponse.class);

    // then
    for (Map.Entry<String, List<String>> entry : expectedFields.entrySet()) {
      Schema<?> schema = schemas.get(entry.getKey());
      assertThat(schema).as(entry.getKey()).isNotNull();
      assertThat(schema.getDescription()).isNotBlank();
      Map<String, Schema> properties = schema.getProperties();
      assertThat(properties.keySet()).containsExactlyInAnyOrderElementsOf(entry.getValue());
      for (String field : entry.getValue()) {
        Schema<?> property = properties.get(field);
        Schema<?> describedProperty = property;
        if (property.get$ref() != null) {
          assertThat(property.get$ref()).startsWith("#/components/schemas/");
          String referencedName = property.get$ref().substring("#/components/schemas/".length());
          describedProperty = schemas.get(referencedName);
          assertThat(describedProperty).as(referencedName).isNotNull();
        }
        assertThat(describedProperty.getDescription())
            .as(entry.getKey() + "." + field)
            .isNotBlank();
        assertThat(property.getWriteOnly()).isNull();
        if ("dailyAverageSeconds".equals(field)) {
          assertThat(schema.getRequired()).doesNotContain(field);
        } else {
          assertThat(schema.getRequired()).contains(field);
        }
        if (field.endsWith("Seconds")) {
          assertThat(property.getType()).isEqualTo("integer");
          assertThat(property.getFormat()).isEqualTo("int64");
        }
      }
    }
    Schema<?> summary = schemas.get("FocusStatisticsSummaryResponse");
    assertThat(summary.getProperties().get("dailyAverageSeconds").getDescription())
        .contains("전체 날짜 수", "DAY", "생략");
    Schema<?> point = schemas.get("FocusStatisticsChartPointResponse");
    assertThat(point.getProperties().get("key").getDescription()).contains("오프셋을 포함한", "한국 현지");
    assertThat(point.getProperties().get("label").getDescription()).contains("00~23", "1~31");
    assertThat(point.getProperties().get("isCurrent").getDescription()).contains("현재 Asia/Seoul");
  }

  @Test
  @DisplayName("Scalar의 네 성공 예시는 구간 개수·시간 합계·평균·증감·현재 구간과 평균 생략 계약을 만족한다")
  void keepsSuccessExamplesConsistentWithResponseContract() throws Exception {
    // given
    Method method = apiMethod();
    ApiResponse success =
        List.of(method.getAnnotation(ApiResponses.class).value()).stream()
            .filter(response -> "200".equals(response.responseCode()))
            .findFirst()
            .orElseThrow();

    // when
    ExampleObject[] examples = success.content()[0].examples();

    // then
    assertThat(examples).hasSize(4);
    for (ExampleObject example : examples) {
      JsonNode json = objectMapper.readTree(example.value());
      JsonNode statistics = json.path("data");
      JsonNode summary = statistics.path("summary");
      JsonNode comparison = statistics.path("comparison");
      JsonNode points = statistics.path("chart").path("points");
      String period = statistics.path("period").asText();
      LocalDate start = LocalDate.parse(statistics.path("range").path("startDate").asText());
      LocalDate end = LocalDate.parse(statistics.path("range").path("endDate").asText());
      long dayCount = ChronoUnit.DAYS.between(start, end) + 1;
      long expectedCount = "DAY".equals(period) ? 24 : dayCount;
      ZonedDateTime now =
          Instant.parse(json.path("meta").path("timestamp").asText())
              .atZone(ZoneId.of("Asia/Seoul"));
      long total = 0;
      assertThat(points.size()).as(example.name()).isEqualTo((int) expectedCount);
      assertThat(statistics.path("chart").path("granularity").asText())
          .isEqualTo("DAY".equals(period) ? "HOUR" : "DAY");
      for (int index = 0; index < points.size(); index++) {
        JsonNode point = points.get(index);
        long seconds = point.path("focusSeconds").longValue();
        assertThat(seconds).isNotNegative();
        total += seconds;
        boolean current;
        if ("DAY".equals(period)) {
          OffsetDateTime hour = OffsetDateTime.parse(point.path("key").asText());
          assertThat(hour.toLocalDateTime()).isEqualTo(start.atTime(index, 0));
          assertThat(hour.getOffset()).isEqualTo(ZoneOffset.ofHours(9));
          String label = index < 10 ? "0" + index : Integer.toString(index);
          assertThat(point.path("label").asText()).isEqualTo(label);
          current = start.equals(now.toLocalDate()) && hour.getHour() == now.getHour();
        } else {
          LocalDate day = LocalDate.parse(point.path("key").asText());
          assertThat(day).isEqualTo(start.plusDays(index));
          String label =
              "WEEK".equals(period)
                  ? List.of("월", "화", "수", "목", "금", "토", "일").get(index)
                  : Integer.toString(day.getDayOfMonth());
          assertThat(point.path("label").asText()).isEqualTo(label);
          current = day.equals(now.toLocalDate());
        }
        assertThat(point.path("isCurrent").booleanValue()).isEqualTo(current);
      }
      assertThat(summary.path("focusSeconds").longValue()).as(example.name()).isEqualTo(total);
      assertThat(statistics.path("hasRecords").booleanValue()).isEqualTo(total > 0);
      assertThat(summary.path("cumulativeFocusSeconds").longValue())
          .isGreaterThanOrEqualTo(total + comparison.path("previousFocusSeconds").longValue());
      assertThat(comparison.path("differenceSeconds").longValue())
          .isEqualTo(total - comparison.path("previousFocusSeconds").longValue());
      assertThat(summary.has("dailyAverageSeconds")).isEqualTo(!"DAY".equals(period));
      if (!"DAY".equals(period)) {
        assertThat(summary.path("dailyAverageSeconds").longValue()).isEqualTo(total / dayCount);
      }
    }
  }

  @Test
  @DisplayName("Scalar 오류 예시의 상태·설명·이름·코드·메시지는 기존 공통 오류 계약과 일치한다")
  void keepsErrorExamplesConsistentWithExistingErrorCodes() throws Exception {
    // given
    Map<String, ErrorCode> errors =
        Map.of(
            "400", CommonErrorCode.INVALID_REQUEST,
            "401", AuthErrorCode.INVALID_ACCESS_TOKEN,
            "500", CommonErrorCode.INTERNAL_SERVER_ERROR);
    Map<String, String> descriptions =
        Map.of(
            "400", "요청 파라미터가 유효하지 않음",
            "401", "Access Token이 없거나 유효하지 않음",
            "500", "서버 내부 오류");

    // when
    ApiResponse[] responses = apiMethod().getAnnotation(ApiResponses.class).value();

    // then
    assertThat(responses)
        .extracting(ApiResponse::responseCode)
        .containsExactlyInAnyOrder("200", "400", "401", "500");
    for (ApiResponse response : responses) {
      ErrorCode error = errors.get(response.responseCode());
      if (error != null) {
        ExampleObject example = response.content()[0].examples()[0];
        JsonNode json = objectMapper.readTree(example.value());
        assertThat(response.description()).isEqualTo(descriptions.get(response.responseCode()));
        assertThat(example.name()).isEqualTo(error.code());
        assertThat(json.path("success").booleanValue()).isFalse();
        assertThat(json.path("error").path("code").asText()).isEqualTo(error.code());
        assertThat(json.path("error").path("message").asText()).isEqualTo(error.message());
        assertThat(json.path("meta").path("requestId").asText()).isNotBlank();
        assertThat(json.has("data")).isFalse();
      }
    }
  }

  private static Method apiMethod() throws NoSuchMethodException {
    return FocusStatisticsApiDocs.class.getMethod(
        "getFocusStatistics", String.class, String.class, String.class, HttpServletRequest.class);
  }
}
