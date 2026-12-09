package com.tomo.focus.service.model;

import java.time.LocalDate;
import java.util.List;

/**
 * 인증된 사용자의 기간별 집중 통계 조회 결과.
 *
 * @param period 적용한 조회 단위
 * @param startDate 한국 시간 기준 조회 시작 날짜(포함)
 * @param endDate 한국 시간 기준 조회 종료 날짜(포함)
 * @param hasRecords 선택 기간에 집계된 정수 초 순공시간이 있는지 여부
 * @param focusSeconds 선택 기간 순공시간 합계(초)
 * @param dailyAverageSeconds 전체 기간의 날짜 수로 나눈 하루 평균(초, 소수점 버림). DAY이면 null
 * @param cumulativeFocusSeconds 선택 기간 종료 시점까지의 누적 순공시간(초)
 * @param previousFocusSeconds 직전 일·주·월 순공시간 합계(초)
 * @param differenceSeconds 선택 기간 합계에서 직전 기간 합계를 뺀 값(초). 음수 가능
 * @param granularity 차트 구간 단위
 * @param points 시간·날짜 오름차순의 차트 구간. 미기록 구간도 0초로 포함
 */
public record FocusStatisticsResult(
    FocusSessionPeriod period,
    LocalDate startDate,
    LocalDate endDate,
    boolean hasRecords,
    long focusSeconds,
    Long dailyAverageSeconds,
    long cumulativeFocusSeconds,
    long previousFocusSeconds,
    long differenceSeconds,
    Granularity granularity,
    List<ChartPointResult> points) {
  /**
   * 조회 결과의 차트 목록을 불변으로 보관한다.
   *
   * @param period 적용한 조회 단위
   * @param startDate 한국 시간 기준 시작 날짜(포함)
   * @param endDate 한국 시간 기준 종료 날짜(포함)
   * @param hasRecords 집계된 순공시간 존재 여부
   * @param focusSeconds 선택 기간 순공시간(초)
   * @param dailyAverageSeconds 하루 평균(초). DAY이면 null
   * @param cumulativeFocusSeconds 기간 종료까지 누적 순공시간(초)
   * @param previousFocusSeconds 직전 기간 순공시간(초)
   * @param differenceSeconds 현재 합계와 직전 합계의 차이(초)
   * @param granularity 차트 구간 단위
   * @param points 차트 구간 목록
   */
  public FocusStatisticsResult {
    points = List.copyOf(points);
  }

  /** 집중 통계 차트의 구간 단위. */
  public enum Granularity {
    /** 한국 현지 시간의 00시부터 23시까지 시간별 구간. */
    HOUR,
    /** 한국 현지 날짜별 구간. */
    DAY
  }

  /**
   * 단일 차트 구간의 집중 통계.
   *
   * @param key 한국 현지 시간의 ISO 8601 날짜·시각(DAY, 오프셋 없음) 또는 날짜(WEEK·MONTH)
   * @param label 축 표시값. DAY는 두 자리 시각, WEEK는 한국어 요일, MONTH는 일자
   * @param focusSeconds 해당 구간에 배정된 순공시간(초)
   * @param isCurrent 조회 시각이 속한 한국 시간·날짜 구간인지 여부
   */
  public record ChartPointResult(String key, String label, long focusSeconds, boolean isCurrent) {}
}
