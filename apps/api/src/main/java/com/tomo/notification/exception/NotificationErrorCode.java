package com.tomo.notification.exception;

import com.tomo.common.exception.ErrorCode;

/** 알림 API 명세에서 사용하는 오류 코드다. */
public enum NotificationErrorCode implements ErrorCode {
  /** 알림 ID 형식이 올바르지 않다. */
  INVALID_NOTIFICATION_ID(400, "notificationId가 올바르지 않거나 유효한 ID 형식이 아닙니다."),
  /** 타인의 알림 읽음 요청을 거부한다. */
  NOTIFICATION_READ_FORBIDDEN(403, "다른 사용자의 알림을 읽음 처리할 권한이 없습니다."),
  /** 알림이 없거나 만료되었다. */
  NOTIFICATION_NOT_FOUND(404, "요청한 알림이 존재하지 않습니다.");

  private final int httpStatus;
  private final String message;

  NotificationErrorCode(int httpStatus, String message) {
    this.httpStatus = httpStatus;
    this.message = message;
  }

  /**
   * 오류 코드 이름을 반환한다.
   *
   * @return 오류 코드
   */
  @Override
  public String code() {
    return name();
  }

  /**
   * 외부 공개 오류 메시지를 반환한다.
   *
   * @return 오류 메시지
   */
  @Override
  public String message() {
    return message;
  }

  /**
   * 오류의 HTTP 상태 코드를 반환한다.
   *
   * @return HTTP 상태
   */
  @Override
  public int httpStatus() {
    return httpStatus;
  }
}
