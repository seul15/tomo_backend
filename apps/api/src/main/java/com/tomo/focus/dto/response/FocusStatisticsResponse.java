package com.tomo.focus.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.tomo.focus.service.model.FocusSessionPeriod;
import com.tomo.focus.service.model.FocusStatisticsResult;
import com.tomo.focus.service.model.FocusStatisticsResult.ChartPointResult;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDate;
import java.util.List;

/**
 * 기간별 집중 통계 조회 응답.
 *
 * @param period 적용한 조회 단위
 * @param range 한국 시간 기준 조회 기간
 * @param hasRecords 선택 기간에 정수 초로 집계되는 순공시간이 있는지 여부
 * @param summary 선택 기간·하루 평균·누적 순공시간
 * @param comparison 직전 기간과의 비교
 * @param chart 시간·날짜별 집중 시간 그래프
 */
@Schema(description = "인증된 사용자 본인의 기간별 집중 통계")
public record FocusStatisticsResponse(
    @Schema(
            description =
                """
                적용한 조회 단위
                - `DAY`: 일간
                - `WEEK`: 월요일부터 일요일까지
                - `MONTH`: 해당 월 전체
                """,
            example = "WEEK",
            requiredMode = Schema.RequiredMode.REQUIRED)
        FocusSessionPeriod period,
    @Schema(
            description =
                """
                Asia/Seoul 기준 조회 기간
                - 시작일과 종료일을 모두 포함
                """,
            requiredMode = Schema.RequiredMode.REQUIRED)
        RangeResponse range,
    @Schema(
            description =
                """
                선택 기간의 순공시간 존재 여부
                - 선택 기간의 `focusSeconds`가 0보다 크면 `true`
                - 과거 누적 기록만 있는 경우 `false`
                """,
            example = "true",
            requiredMode = Schema.RequiredMode.REQUIRED)
        boolean hasRecords,
    @Schema(
            description =
                """
                순공시간 요약
                - 모든 시간은 정수 초 단위
                """,
            requiredMode = Schema.RequiredMode.REQUIRED)
        SummaryResponse summary,
    @Schema(description = "직전 일·주·월 전체 기간과의 순공시간 비교", requiredMode = Schema.RequiredMode.REQUIRED)
        ComparisonResponse comparison,
    @Schema(
            description = "미기록 구간을 0으로 채운 시간·날짜 오름차순 그래프",
            requiredMode = Schema.RequiredMode.REQUIRED)
        ChartResponse chart) {
  /**
   * 통계 서비스에서 계산한 결과를 HTTP 응답의 중첩 구조로 변환한다.
   *
   * @param result 기간별 집중 통계 조회 결과
   * @return 기간 요약·비교·그래프 응답
   */
  public static FocusStatisticsResponse from(FocusStatisticsResult result) {
    return new FocusStatisticsResponse(
        result.period(),
        new RangeResponse(result.startDate(), result.endDate()),
        result.hasRecords(),
        new SummaryResponse(
            result.focusSeconds(), result.dailyAverageSeconds(), result.cumulativeFocusSeconds()),
        new ComparisonResponse(result.previousFocusSeconds(), result.differenceSeconds()),
        new ChartResponse(
            result.granularity().name(),
            result.points().stream().map(ChartPointResponse::from).toList()));
  }

  /**
   * 통계의 한국 시간 기준 날짜 범위.
   *
   * @param startDate 조회 기간 첫 날짜, 포함
   * @param endDate 조회 기간 마지막 날짜, 포함
   */
  @Schema(name = "FocusStatisticsRangeResponse", description = "Asia/Seoul 기준 조회 기간")
  public record RangeResponse(
      @Schema(
              description =
                  """
                  기간 첫 날짜(포함)
                  - `DAY`: 기준일
                  - `WEEK`: 기준일이 속한 주의 월요일
                  - `MONTH`: 해당 월 1일
                  """,
              example = "2026-10-12",
              requiredMode = Schema.RequiredMode.REQUIRED)
          LocalDate startDate,
      @Schema(
              description =
                  """
                  기간 마지막 날짜(포함)
                  - `DAY`: 기준일
                  - `WEEK`: 일요일
                  - `MONTH`: 해당 월 말일
                  """,
              example = "2026-10-18",
              requiredMode = Schema.RequiredMode.REQUIRED)
          LocalDate endDate) {}

  /**
   * 선택 기간과 누적 순공시간 요약.
   *
   * @param focusSeconds 선택 기간의 순공시간 합계, 초
   * @param dailyAverageSeconds 주·월 전체 날짜 수로 나눈 정수 초. DAY이면 null로 받아 필드를 생략
   * @param cumulativeFocusSeconds 선택 기간 종료 시점까지의 순공시간 합계, 초
   */
  @Schema(name = "FocusStatisticsSummaryResponse", description = "정수 초 단위 순공시간 요약")
  public record SummaryResponse(
      @Schema(
              description =
                  """
                  선택 기간의 확정 순공시간 합계(초)
                  - `chart.points`의 `focusSeconds` 합계와 동일
                  """,
              example = "12600",
              minimum = "0",
              requiredMode = Schema.RequiredMode.REQUIRED)
          long focusSeconds,
      @Schema(
              description =
                  """
                  하루 평균 순공시간(초)
                  - `WEEK`는 7, `MONTH`는 해당 월의 전체 날짜 수로 나누고 소수점 이하를 버림
                  - `DAY`는 필드 자체를 생략
                  """,
              example = "1800",
              minimum = "0",
              requiredMode = Schema.RequiredMode.NOT_REQUIRED)
          @JsonInclude(JsonInclude.Include.NON_NULL)
          Long dailyAverageSeconds,
      @Schema(
              description =
                  """
                  선택 기간 종료 다음 날 00:00 직전까지의 확정 순공시간 합계(초)
                  - 선택 기간의 집중 시간도 포함
                  """,
              example = "360000",
              minimum = "0",
              requiredMode = Schema.RequiredMode.REQUIRED)
          long cumulativeFocusSeconds) {}

  /**
   * 동일 단위의 직전 기간과 선택 기간을 비교한 결과.
   *
   * @param previousFocusSeconds 직전 기간 순공시간 합계, 초
   * @param differenceSeconds 선택 기간 합계에서 직전 기간 합계를 뺀 부호 있는 초
   */
  @Schema(name = "FocusStatisticsComparisonResponse", description = "직전 기간 대비 집중 시간 비교")
  public record ComparisonResponse(
      @Schema(
              description =
                  """
                  직전 기간의 확정 순공시간 합계(초)
                  - 직전 일·주(월요일~일요일)·월 전체 기간을 집계하며 기록이 없으면 `0`
                  """,
              example = "9000",
              minimum = "0",
              requiredMode = Schema.RequiredMode.REQUIRED)
          long previousFocusSeconds,
      @Schema(
              description =
                  """
                  직전 기간 대비 순공시간 증감(초)
                  - 현재 `focusSeconds - previousFocusSeconds` 값이며 감소했으면 음수, 같으면 `0`
                  """,
              example = "3600",
              requiredMode = Schema.RequiredMode.REQUIRED)
          long differenceSeconds) {}

  /**
   * 조회 단위에 따라 고정 개수의 구간을 제공하는 그래프.
   *
   * @param granularity DAY 조회는 HOUR, WEEK·MONTH 조회는 DAY
   * @param points 시간·날짜 오름차순으로 정렬된 불변 구간 목록
   */
  @Schema(name = "FocusStatisticsChartResponse", description = "기간별 집중 시간 그래프")
  public record ChartResponse(
      @Schema(
              description =
                  """
                  그래프 구간 단위
                  - `DAY` 조회: `HOUR`
                  - `WEEK`·`MONTH` 조회: `DAY`
                  """,
              allowableValues = {"HOUR", "DAY"},
              example = "DAY",
              requiredMode = Schema.RequiredMode.REQUIRED)
          String granularity,
      @Schema(
              description =
                  """
                  시간·날짜 오름차순 구간 목록
                  - `DAY` 24개, `WEEK` 월요일부터 일요일까지 7개, `MONTH` 해당 월의 전체 날짜 수에 따라 28개에서 31개
                  - 미기록 구간도 `focusSeconds=0`으로 포함
                  """,
              requiredMode = Schema.RequiredMode.REQUIRED)
          List<ChartPointResponse> points) {
    /**
     * 그래프 구간을 방어적 복사하여 외부 변경으로부터 응답을 보호한다.
     *
     * @param granularity 그래프 구간 단위
     * @param points 시간·날짜 오름차순 구간
     */
    public ChartResponse {
      points = List.copyOf(points);
    }
  }

  /**
   * 그래프의 시간 또는 날짜 구간.
   *
   * @param key 구간 식별자. 시간별은 한국 로컬 ISO 8601 시각, 일별은 날짜
   * @param label 그래프 축 표시값
   * @param focusSeconds 해당 구간에 배분한 순공시간, 초
   * @param isCurrent 실제 현재 한국 날짜 또는 시간 구간인지 여부
   */
  @Schema(name = "FocusStatisticsChartPointResponse", description = "그래프의 시간·날짜 구간")
  public record ChartPointResponse(
      @Schema(
              description =
                  """
                  구간 식별자
                  - `HOUR`: 오프셋 없는 한국 로컬 ISO 8601 시각(예: `2026-10-13T09:00:00`)
                  - `DAY`: `yyyy-MM-dd` 날짜
                  """,
              example = "2026-10-13",
              requiredMode = Schema.RequiredMode.REQUIRED)
          String key,
      @Schema(
              description =
                  """
                  축 표시값
                  - `DAY`: `00~23`
                  - `WEEK`: `월`·`화`·`수`·`목`·`금`·`토`·`일`
                  - `MONTH`: `1~31` 일자 문자열
                  """,
              example = "화",
              requiredMode = Schema.RequiredMode.REQUIRED)
          String label,
      @Schema(
              description =
                  """
                  해당 구간의 확정 순공시간(초)
                  - 미기록 구간은 `0`
                  """,
              example = "5400",
              minimum = "0",
              requiredMode = Schema.RequiredMode.REQUIRED)
          long focusSeconds,
      @Schema(
              description =
                  """
                  현재 Asia/Seoul 구간 여부
                  - 실제 현재 한국 날짜 또는 시간이 이 구간에 속하면 `true`
                  - 요청한 `date` 자체를 현재로 표시하지 않음
                  """,
              example = "true",
              requiredMode = Schema.RequiredMode.REQUIRED)
          boolean isCurrent) {
    /**
     * 서비스에서 생성한 그래프 구간을 응답으로 변환한다.
     *
     * @param point 단일 그래프 구간 조회 결과
     * @return 단일 그래프 구간 응답
     */
    public static ChartPointResponse from(ChartPointResult point) {
      return new ChartPointResponse(
          point.key(), point.label(), point.focusSeconds(), point.isCurrent());
    }
  }
}
