package com.tomo.notification.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.tomo.notification.service.model.NotificationListResult;
import com.tomo.notification.service.model.NotificationListResult.NotificationItemResult;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * 알림 목록 응답.
 *
 * @param notification 알림 목록
 * @param page 페이지 번호
 * @param size 페이지 크기
 * @param totalElements 전체 결과 수
 * @param suppressTodoNotification To-do 알림 즉시 노출 제한 여부
 */
@Schema(description = "알림 목록 조회 응답")
public record NotificationListResponse(
    @Schema(description = "알림 목록. 조회 결과가 없으면 빈 배열", requiredMode = Schema.RequiredMode.REQUIRED)
        List<NotificationItemResponse> notification,
    @Schema(
            description = "페이지 번호(0부터 시작)",
            example = "0",
            requiredMode = Schema.RequiredMode.REQUIRED)
        int page,
    @Schema(description = "페이지 크기", example = "20", requiredMode = Schema.RequiredMode.REQUIRED)
        int size,
    @Schema(
            description = "필터 적용 전체 알림 수",
            example = "1",
            requiredMode = Schema.RequiredMode.REQUIRED)
        long totalElements,
    @Schema(
            description = "활성 집중 세션으로 인한 비필수 알림 즉시 노출 제한",
            example = "false",
            requiredMode = Schema.RequiredMode.REQUIRED)
        boolean suppressTodoNotification) {
  /**
   * 목록을 불변으로 보관한다.
   *
   * @param notification 알림 목록
   * @param page 페이지 번호
   * @param size 페이지 크기
   * @param totalElements 전체 결과 수
   * @param suppressTodoNotification 노출 제한 여부
   */
  public NotificationListResponse {
    notification = List.copyOf(notification);
  }

  /**
   * 서비스 결과를 HTTP 응답으로 변환한다.
   *
   * @param result 조회 결과
   * @return 알림 목록 응답
   */
  public static NotificationListResponse from(NotificationListResult result) {
    return new NotificationListResponse(
        result.notifications().stream().map(NotificationItemResponse::from).toList(),
        result.page(),
        result.size(),
        result.totalElements(),
        result.suppressTodoNotification());
  }

  /**
   * 단건 알림 응답.
   *
   * @param notificationId 알림 ID
   * @param type 유형
   * @param title 제목
   * @param body 본문
   * @param todoId To-do ID. SYSTEM이면 null
   * @param read 읽음 여부
   * @param createdAt UTC 생성 시각
   */
  @Schema(description = "알림 객체")
  @JsonInclude(JsonInclude.Include.ALWAYS)
  public record NotificationItemResponse(
      @Schema(description = "알림 ID", example = "1", requiredMode = Schema.RequiredMode.REQUIRED)
          Long notificationId,
      @Schema(
              description = "알림 유형",
              allowableValues = {"TODO", "SYSTEM"},
              example = "TODO",
              requiredMode = Schema.RequiredMode.REQUIRED)
          String type,
      @Schema(
              description = "알림 제목",
              example = "To-do 알림",
              requiredMode = Schema.RequiredMode.REQUIRED)
          String title,
      @Schema(
              description = "알림 본문(일반 텍스트)",
              example = "자료구조 공부 예정 시간입니다.",
              requiredMode = Schema.RequiredMode.REQUIRED)
          String body,
      @Schema(
              description = "관련 To-do ID. 시스템 알림은 null",
              example = "15",
              nullable = true,
              requiredMode = Schema.RequiredMode.REQUIRED)
          Long todoId,
      @Schema(description = "읽음 여부", example = "false", requiredMode = Schema.RequiredMode.REQUIRED)
          boolean read,
      @Schema(
              description = "알림 생성 시각(ISO 8601, UTC)",
              example = "2026-12-05T10:30:00Z",
              requiredMode = Schema.RequiredMode.REQUIRED)
          OffsetDateTime createdAt) {
    /**
     * 단건 서비스 결과를 HTTP 응답으로 변환한다.
     *
     * @param item 단건 조회 결과
     * @return 단건 응답
     */
    public static NotificationItemResponse from(NotificationItemResult item) {
      return new NotificationItemResponse(
          item.notificationId(),
          item.type().getApiName(),
          item.title(),
          item.body(),
          item.todoId(),
          item.read(),
          item.createdAt());
    }
  }
}
