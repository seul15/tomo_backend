package com.tomo.notification.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.tomo.common.auth.session.ActiveUserWriteLock;
import com.tomo.common.exception.BusinessException;
import com.tomo.common.exception.CommonErrorCode;
import com.tomo.notification.entity.Notification;
import com.tomo.notification.entity.NotificationType;
import com.tomo.notification.exception.NotificationErrorCode;
import com.tomo.notification.repository.NotificationRepository;
import com.tomo.notification.service.model.NotificationListResult;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class NotificationServiceTest {
  private static final String USER_ID = "user-id";
  private static final Long ID = 1L;
  private static final Long TODO_ID = 15L;
  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-12-05T10:30:00Z"), ZoneOffset.UTC);
  private static final LocalDateTime NOW = LocalDateTime.now(CLOCK);

  @Mock private NotificationRepository repository;
  @Mock private ActiveUserWriteLock activeUserWriteLock;
  private NotificationService service;

  @BeforeEach
  void setUp() {
    service = new NotificationService(repository, activeUserWriteLock, CLOCK);
  }

  @Test
  @DisplayName("알림 목록은 본인·유형·읽음·페이지 조건 및 UTC 생성 시각을 사용한다")
  void returnsFilteredPage() {
    // given
    Notification notification = notification(NOW.plusDays(30));
    PageRequest pageable = PageRequest.of(0, 1);
    when(repository.findNotifications(
            USER_ID, NotificationType.TODO_REMINDER, false, NOW, pageable))
        .thenReturn(new PageImpl<>(List.of(notification), pageable, 3));

    // when
    NotificationListResult result =
        service.getNotifications(USER_ID, NotificationType.TODO_REMINDER, false, 0, 1, NOW, true);

    // then
    assertThat(result.totalElements()).isEqualTo(3);
    assertThat(result.suppressTodoNotification()).isTrue();
    assertThat(result.notifications())
        .singleElement()
        .satisfies(
            item -> {
              assertThat(item.todoId()).isEqualTo(TODO_ID);
              assertThat(item.read()).isFalse();
              assertThat(item.createdAt()).isEqualTo(NOW.minusMinutes(1).atOffset(ZoneOffset.UTC));
            });
  }

  @ParameterizedTest
  @CsvSource({"-1,20", "0,0", "0,101", "2147483647,100"})
  @DisplayName("음수 페이지·크기 경계·OFFSET 초과 요청은 거부한다")
  void rejectsInvalidPage(int page, int size) {
    // when
    Throwable thrown =
        catchThrowable(() -> NotificationService.validateListQuery(USER_ID, page, size));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_REQUEST));
    verifyNoInteractions(repository);
  }

  @Test
  @DisplayName("본인 유효 알림의 최초 읽음 시각을 기록한다")
  void marksOwnNotificationRead() {
    // given
    when(repository.findOwnedForUpdate(ID, USER_ID))
        .thenReturn(Optional.of(notification(NOW.plusDays(30))));
    when(repository.markRead(ID, USER_ID, NOW)).thenReturn(1);

    // when
    service.markRead(USER_ID, ID);

    // then
    verify(activeUserWriteLock).requireActiveUser(USER_ID);
    verify(repository).markRead(ID, USER_ID, NOW);
  }

  @Test
  @DisplayName("이미 읽은 알림은 기존 읽음 시각을 유지한다")
  void keepsFirstReadAt() {
    // given
    Notification notification = notification(NOW.plusDays(30));
    org.springframework.test.util.ReflectionTestUtils.setField(
        notification, "readAt", NOW.minusSeconds(1));
    when(repository.findOwnedForUpdate(ID, USER_ID)).thenReturn(Optional.of(notification));

    // when
    service.markRead(USER_ID, ID);

    // then
    verify(repository, never()).markRead(any(), any(), any());
  }

  @Test
  @DisplayName("정확히 만료된 알림은 읽음 처리 대상에서 제외한다")
  void rejectsExpiredNotification() {
    // given
    when(repository.findOwnedForUpdate(ID, USER_ID)).thenReturn(Optional.of(notification(NOW)));

    // when
    Throwable thrown = catchThrowable(() -> service.markRead(USER_ID, ID));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(NotificationErrorCode.NOTIFICATION_NOT_FOUND));
    verify(repository, never()).markRead(any(), any(), any());
  }

  @Test
  @DisplayName("본인 알림이 없고 타인의 유효 알림만 존재하면 403을 반환한다")
  void rejectsForeignNotification() {
    // given
    when(repository.findOwnedForUpdate(ID, USER_ID)).thenReturn(Optional.empty());
    when(repository.existsByIdAndExpiresAtAfter(ID, NOW)).thenReturn(true);

    // when
    Throwable thrown = catchThrowable(() -> service.markRead(USER_ID, ID));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(NotificationErrorCode.NOTIFICATION_READ_FORBIDDEN));
  }

  @Test
  @DisplayName("존재하지 않는 알림의 읽음 요청은 404를 반환한다")
  void rejectsMissingNotification() {
    // given
    when(repository.findOwnedForUpdate(ID, USER_ID)).thenReturn(Optional.empty());

    // when
    Throwable thrown = catchThrowable(() -> service.markRead(USER_ID, ID));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(NotificationErrorCode.NOTIFICATION_NOT_FOUND));
  }

  @Test
  @DisplayName("0 이하 알림 ID는 저장소 접근 전에 거부한다")
  void rejectsInvalidId() {
    // when
    Throwable thrown = catchThrowable(() -> service.markRead(USER_ID, 0L));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(NotificationErrorCode.INVALID_NOTIFICATION_ID));
    verifyNoInteractions(repository, activeUserWriteLock);
  }

  @Test
  @DisplayName("전체 읽음은 빈 결과여도 본인의 유효 알림만 한 번에 갱신한다")
  void marksAllRead() {
    // when
    service.markAllRead(USER_ID);

    // then
    verify(activeUserWriteLock).requireActiveUser(USER_ID);
    verify(repository).markAllRead(USER_ID, NOW);
  }

  @Test
  @DisplayName("개별 읽음의 회원 잠금 경합은 409로 변환하고 알림 조회를 수행하지 않는다")
  void rejectsReadUserLockConflict() {
    // given
    doThrow(new CannotAcquireLockException("lock conflict"))
        .when(activeUserWriteLock)
        .requireActiveUser(USER_ID);

    // when
    Throwable thrown = catchThrowable(() -> service.markRead(USER_ID, ID));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(CommonErrorCode.CONCURRENT_REQUEST_CONFLICT));
    verifyNoInteractions(repository);
  }

  @Test
  @DisplayName("개별 알림의 잠금 조회가 실패해도 동시 요청 충돌로 반환한다")
  void rejectsNotificationLockConflict() {
    // given
    when(repository.findOwnedForUpdate(ID, USER_ID))
        .thenThrow(new CannotAcquireLockException("lock conflict"));

    // when
    Throwable thrown = catchThrowable(() -> service.markRead(USER_ID, ID));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(CommonErrorCode.CONCURRENT_REQUEST_CONFLICT));
    verify(repository, never()).markRead(any(), any(), any());
  }

  @Test
  @DisplayName("전체 읽음 갱신의 DB 잠금 경합도 동시 요청 충돌로 반환한다")
  void rejectsReadAllLockConflict() {
    // given
    when(repository.markAllRead(USER_ID, NOW))
        .thenThrow(new CannotAcquireLockException("lock conflict"));

    // when
    Throwable thrown = catchThrowable(() -> service.markAllRead(USER_ID));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(CommonErrorCode.CONCURRENT_REQUEST_CONFLICT));
  }

  @Test
  @DisplayName("예약 알림의 생성 시각부터 30일 보관하고 제목은 DB 최대 길이를 넘지 않는다")
  void createsReminderWithRetention() {
    // given
    String longTitle = "학".repeat(200);
    when(repository.saveAndFlush(any(Notification.class)))
        .thenAnswer(
            invocation -> {
              Notification saved = invocation.getArgument(0);
              ReflectionTestUtils.setField(saved, "id", ID);
              return saved;
            });

    // when
    Optional<Long> created =
        service.createReminder(USER_ID, TODO_ID, longTitle, NOW.minusMinutes(1), NOW);

    // then
    ArgumentCaptor<Notification> captor = ArgumentCaptor.forClass(Notification.class);
    verify(repository).saveAndFlush(captor.capture());
    Notification saved = captor.getValue();
    assertThat(created).contains(ID);
    assertThat(saved.getTitle()).hasSizeLessThanOrEqualTo(200);
    assertThat(saved.getBody()).contains(longTitle);
    assertThat(saved.getExpiresAt()).isEqualTo(NOW.plusDays(30));
    assertThat(saved.getScheduledFor()).isEqualTo(NOW.minusMinutes(1));
    assertThat(saved.getReadAt()).isNull();
  }

  @Test
  @DisplayName("동일 예약의 알림이 존재하면 재생성하지 않는다")
  void skipsExistingReminder() {
    // given
    when(repository.existsByUserIdAndTodoIdAndScheduledFor(USER_ID, TODO_ID, NOW)).thenReturn(true);

    // when
    Optional<Long> created = service.createReminder(USER_ID, TODO_ID, "학습", NOW, NOW);

    // then
    assertThat(created).isEmpty();
    verify(repository, never()).saveAndFlush(any(Notification.class));
  }

  private static Notification notification(LocalDateTime expiresAt) {
    return new Notification(
        USER_ID,
        NotificationType.TODO_REMINDER,
        "To-do 알림",
        "학습 예정 시간입니다.",
        TODO_ID,
        NOW.minusMinutes(2),
        NOW.minusMinutes(1),
        expiresAt);
  }

  @Test
  @DisplayName("발송 전 이미 읽었거나 다른 사용자의 알림은 제외한다")
  void excludesReadAndForeignNotifications() {
    // given
    Notification existing = notification(NOW.plusDays(30));
    ReflectionTestUtils.setField(existing, "readAt", NOW);
    when(repository.findById(ID)).thenReturn(Optional.of(existing));

    // when & then
    assertThat(service.isUnreadReminder(USER_ID, ID, TODO_ID, NOW.minusMinutes(2), NOW)).isFalse();
    assertThat(service.isUnreadReminder("other-user", ID, TODO_ID, NOW.minusMinutes(2), NOW))
        .isFalse();
  }
}
