package com.tomo.notification.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;

/** 사용자별 To-do 및 브라우저 푸시 수신 설정을 매핑한다. */
@Entity
@Table(name = "notification_settings")
public class NotificationSettings {
  @Id
  @Column(name = "users_id", nullable = false, length = 36, updatable = false)
  private String userId;

  @Column(name = "todo_enabled_yn", nullable = false, length = 1, columnDefinition = "CHAR(1)")
  private String todoEnabledYn;

  @Column(name = "updated_at", nullable = false)
  private LocalDateTime updatedAt;

  @Column(name = "push_enabled_at")
  private LocalDateTime pushEnabledAt;

  protected NotificationSettings() {}

  /**
   * 사용자별 To-do 수신 설정 행을 생성한다. 브라우저 푸시는 기본적으로 비활성화한다.
   *
   * @param userId 사용자 ID
   * @param todoEnabledYn DB 저장값 1 또는 0
   * @param updatedAt UTC 설정 시각
   */
  public NotificationSettings(String userId, String todoEnabledYn, LocalDateTime updatedAt) {
    this.userId = userId;
    this.todoEnabledYn = todoEnabledYn;
    this.updatedAt = updatedAt;
  }

  public String getUserId() {
    return userId;
  }

  public String getTodoEnabledYn() {
    return todoEnabledYn;
  }

  public LocalDateTime getUpdatedAt() {
    return updatedAt;
  }

  public LocalDateTime getPushEnabledAt() {
    return pushEnabledAt;
  }
}
