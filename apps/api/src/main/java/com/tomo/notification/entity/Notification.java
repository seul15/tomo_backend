package com.tomo.notification.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.LocalDateTime;

/** 사용자별 알림 데이터와 읽음·만료 시각을 매핑한다. */
@Entity
@Table(
    name = "notifications",
    uniqueConstraints =
        @UniqueConstraint(
            name = "uk_notifications_user_todo_schedule",
            columnNames = {"users_id", "todo_id", "scheduled_for"}))
public class Notification {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  @Column(name = "notification_id")
  private Long id;

  @Column(name = "users_id", nullable = false, length = 36, updatable = false)
  private String userId;

  @Enumerated(EnumType.STRING)
  @Column(name = "type", nullable = false, updatable = false)
  private NotificationType type;

  @Column(name = "title", nullable = false, length = 200)
  private String title;

  @Column(name = "body", nullable = false, columnDefinition = "LONGTEXT")
  private String body;

  @Column(name = "todo_id", updatable = false)
  private Long todoId;

  @Column(name = "scheduled_for", updatable = false)
  private LocalDateTime scheduledFor;

  @Column(name = "created_at", nullable = false, updatable = false)
  private LocalDateTime createdAt;

  @Column(name = "read_at")
  private LocalDateTime readAt;

  @Column(name = "expires_at", nullable = false)
  private LocalDateTime expiresAt;

  protected Notification() {}

  /**
   * 아직 읽지 않은 사용자 알림을 생성한다.
   *
   * @param userId 사용자 ID
   * @param type 알림 유형
   * @param title 알림 제목
   * @param body 알림 본문
   * @param todoId To-do ID. 시스템 알림이면 null
   * @param scheduledFor UTC 예약 시각. 시스템 알림이면 null
   * @param createdAt UTC 생성 시각
   * @param expiresAt UTC 만료 시각
   */
  public Notification(
      String userId,
      NotificationType type,
      String title,
      String body,
      Long todoId,
      LocalDateTime scheduledFor,
      LocalDateTime createdAt,
      LocalDateTime expiresAt) {
    this.userId = userId;
    this.type = type;
    this.title = title;
    this.body = body;
    this.todoId = todoId;
    this.scheduledFor = scheduledFor;
    this.createdAt = createdAt;
    this.expiresAt = expiresAt;
  }

  public Long getId() {
    return id;
  }

  public String getUserId() {
    return userId;
  }

  public NotificationType getType() {
    return type;
  }

  public String getTitle() {
    return title;
  }

  public String getBody() {
    return body;
  }

  public Long getTodoId() {
    return todoId;
  }

  public LocalDateTime getScheduledFor() {
    return scheduledFor;
  }

  public LocalDateTime getCreatedAt() {
    return createdAt;
  }

  public LocalDateTime getReadAt() {
    return readAt;
  }

  public LocalDateTime getExpiresAt() {
    return expiresAt;
  }
}
