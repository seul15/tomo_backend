package com.tomo.notification.service.model;

import com.tomo.notification.entity.Notification;
import com.tomo.notification.entity.NotificationType;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

/**
 * 알림 목록 조회 결과.
 *
 * @param notifications 알림 목록
 * @param page 페이지 번호
 * @param size 페이지 크기
 * @param totalElements 전체 결과 수
 * @param suppressTodoNotification 즉시 노출 제한 여부
 */
public record NotificationListResult(
    List<NotificationItemResult> notifications,
    int page,
    int size,
    long totalElements,
    boolean suppressTodoNotification) {
  /**
   * 조회 목록을 불변으로 보관한다.
   *
   * @param notifications 알림 목록
   * @param page 페이지 번호
   * @param size 페이지 크기
   * @param totalElements 전체 결과 수
   * @param suppressTodoNotification 즉시 노출 제한 여부
   */
  public NotificationListResult {
    notifications = List.copyOf(notifications);
  }

  /**
   * 단건 알림 조회 결과.
   *
   * @param notificationId 알림 ID
   * @param type 알림 유형
   * @param title 제목
   * @param body 본문
   * @param todoId 관련 To-do ID
   * @param read 읽음 여부
   * @param createdAt UTC 생성 시각
   */
  public record NotificationItemResult(
      Long notificationId,
      NotificationType type,
      String title,
      String body,
      Long todoId,
      boolean read,
      OffsetDateTime createdAt) {
    /**
     * 저장된 알림을 조회 모델로 변환한다.
     *
     * @param notification 저장된 알림
     * @return 불변 조회 결과
     */
    public static NotificationItemResult from(Notification notification) {
      return new NotificationItemResult(
          notification.getId(),
          notification.getType(),
          notification.getTitle(),
          notification.getBody(),
          notification.getTodoId(),
          notification.getReadAt() != null,
          notification.getCreatedAt().atOffset(ZoneOffset.UTC));
    }
  }
}
