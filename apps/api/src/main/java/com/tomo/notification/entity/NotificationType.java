package com.tomo.notification.entity;

/** DB 알림 유형과 HTTP 명세의 유형 이름을 연결한다. */
public enum NotificationType {
  /** To-do 예약 알림. */
  TODO_REMINDER("TODO"),
  /** 필수 시스템 알림. */
  SYSTEM("SYSTEM");

  private final String apiName;

  NotificationType(String apiName) {
    this.apiName = apiName;
  }

  public String getApiName() {
    return apiName;
  }
}
