package com.tomo.focus.service;

import java.time.LocalDateTime;

/** 알림 도메인이 사용하는 읽기 전용 집중 상태 조회 계약. */
public interface FocusNotificationQueryService {
  /**
   * 복구 기한이 지나지 않은 활성 세션의 존재 여부를 조회한다.
   *
   * @param userId 사용자 ID
   * @param now UTC 조회 기준 시각
   * @return 비필수 알림의 즉시 노출을 제한해야 하는 경우 true
   */
  boolean suppressTodoNotification(String userId, LocalDateTime now);
}
