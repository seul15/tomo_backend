package com.tomo.focus.repository;

import java.time.LocalDateTime;

/**
 * 선택한 통계 기간에 겹치는 확정 집중 구간의 시작·종료 시각 조회 프로젝션.
 *
 * <p>엔티티와 회차 목록을 적재하지 않고 차트 분배에 필요한 두 시각만 조회한다. 시작 시각은 정수 초 계산의 기준점이므로 기간 경계로 잘라내지 않는다.
 */
public interface FocusIntervalStatisticsProjection {
  /**
   * 원본 집중 구간의 시작 시각을 반환한다.
   *
   * @return 구간 시작 시각(UTC)
   */
  LocalDateTime getStartedAt();

  /**
   * 확정된 집중 구간의 종료 시각을 반환한다.
   *
   * @return 구간 종료 시각(UTC). 조회 조건에 따라 null이 아니며 시작 시각보다 늦다
   */
  LocalDateTime getEndedAt();
}
