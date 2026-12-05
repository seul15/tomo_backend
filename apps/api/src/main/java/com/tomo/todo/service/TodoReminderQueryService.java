package com.tomo.todo.service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/** 알림 도메인이 사용하는 To-do 예약 조회 계약. */
public interface TodoReminderQueryService {
  /**
   * 현재 예약 시각 범위의 유효한 후보를 정렬하여 조회한다.
   *
   * @param from UTC 하한(포함)
   * @param to UTC 상한(포함)
   * @param afterAt 직전 후보의 예약 시각. 최초 조회는 null
   * @param afterId 직전 후보 ID. 최초 조회는 null
   * @param limit 최대 조회 건수
   * @return 후보 목록
   */
  List<ReminderCandidate> findReminderCandidates(
      LocalDateTime from, LocalDateTime to, LocalDateTime afterAt, Long afterId, int limit);

  /**
   * 사용자 행 잠금 이후 현재 To-do 예약의 상태를 다시 확인한다.
   *
   * @param userId 사용자 ID
   * @param todoId To-do ID
   * @param from UTC 하한(포함)
   * @param to UTC 상한(포함)
   * @return 유효한 현재 예약
   */
  Optional<ReminderCandidate> findEligibleReminder(
      String userId, Long todoId, LocalDateTime from, LocalDateTime to);

  /**
   * 예약 알림에 필요한 불변 후보 정보.
   *
   * @param todoId To-do ID
   * @param userId 사용자 ID
   * @param title 현재 제목
   * @param reminderAt UTC 예약 시각
   * @param activatedAt UTC 활성화 시각
   */
  record ReminderCandidate(
      Long todoId,
      String userId,
      String title,
      LocalDateTime reminderAt,
      LocalDateTime activatedAt) {}
}
