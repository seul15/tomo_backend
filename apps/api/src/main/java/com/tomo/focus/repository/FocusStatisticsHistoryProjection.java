package com.tomo.focus.repository;

/** 선택 기간 시작 전의 누적 순공시간과 직전 기간 순공시간 집계 프로젝션. */
public interface FocusStatisticsHistoryProjection {
  /**
   * 직전 기간에 배정된 순공시간을 반환한다.
   *
   * @return 직전 일·주·월의 정수 초 합계. 대상 기록이 없으면 0
   */
  long getPreviousFocusSeconds();

  /**
   * 선택 기간의 시작 시각 직전까지 누적된 순공시간을 반환한다.
   *
   * @return 선택 기간 시작 전의 정수 초 합계. 현재 기간 합계를 더하면 기간 종료 시점까지의 누적값이 된다
   */
  long getFocusSecondsBeforePeriod();
}
