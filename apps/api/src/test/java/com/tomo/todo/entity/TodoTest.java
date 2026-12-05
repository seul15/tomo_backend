package com.tomo.todo.entity;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.LocalDateTime;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class TodoTest {
  @Test
  @DisplayName("신규 To-do는 미완료·미삭제 상태이며 알림 없이 생성할 수 있다")
  void createsIncompleteTodoWithoutReminder() {
    // given
    LocalDateTime now = LocalDateTime.of(2026, 11, 13, 12, 0);
    // when
    Todo todo =
        new Todo(
            "owner",
            "자료구조",
            "전공",
            TodoPriority.HIGH,
            LocalDate.of(2026, 11, 14),
            60,
            null,
            null,
            now);
    // then
    assertThat(todo.getCompletedAt()).isNull();
    assertThat(todo.getDeletedAt()).isNull();
    assertThat(todo.getReminderAt()).isNull();
    assertThat(todo.getCreatedAt()).isEqualTo(now);
    assertThat(todo.getUpdatedAt()).isEqualTo(now);
  }

  @Test
  @DisplayName("예상 학습시간의 최소 양수인 1분으로 생성할 수 있다")
  void acceptsMinimumPositiveEstimate() {
    // when
    Todo todo =
        new Todo(
            "owner",
            "자료구조",
            "전공",
            TodoPriority.HIGH,
            LocalDate.of(2026, 11, 14),
            1,
            null,
            null,
            LocalDateTime.of(2026, 11, 13, 12, 0));
    // then
    assertThat(todo.getEstimatedMinutes()).isEqualTo(1);
  }
}
