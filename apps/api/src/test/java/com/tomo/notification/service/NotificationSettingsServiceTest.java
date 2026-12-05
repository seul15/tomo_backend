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
import com.tomo.notification.entity.NotificationSettings;
import com.tomo.notification.repository.NotificationSettingsRepository;
import com.tomo.notification.service.NotificationSettingsAccessService.Settings;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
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
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class NotificationSettingsServiceTest {
  private static final String USER_ID = "user-id";
  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-12-05T10:30:00Z"), ZoneOffset.UTC);
  private static final LocalDateTime NOW = LocalDateTime.now(CLOCK);
  @Mock private NotificationSettingsRepository repository;
  @Mock private ActiveUserWriteLock activeUserWriteLock;
  private NotificationSettingsService service;

  @BeforeEach
  void setUp() {
    service = new NotificationSettingsService(repository, activeUserWriteLock, CLOCK);
  }

  @Test
  @DisplayName("가입 시 누락된 수신 설정은 기본 ON으로 초기화한다")
  void initializesDefaultEnabled() {
    // when
    service.initialize(USER_ID);

    // then
    ArgumentCaptor<NotificationSettings> captor =
        ArgumentCaptor.forClass(NotificationSettings.class);
    verify(repository).saveAndFlush(captor.capture());
    assertThat(captor.getValue().getTodoEnabledYn()).isEqualTo("1");
    assertThat(captor.getValue().getUpdatedAt()).isEqualTo(NOW);
    assertThat(captor.getValue().getPushEnabledAt()).isNull();
  }

  @Test
  @DisplayName("기존 설정이 있으면 초기화 과정에서 덮어쓰지 않는다")
  void keepsExistingSettings() {
    // given
    when(repository.existsById(USER_ID)).thenReturn(true);

    // when
    service.initialize(USER_ID);

    // then
    verify(repository, never()).saveAndFlush(any(NotificationSettings.class));
  }

  @Test
  @DisplayName("수신 설정을 변경하면 사용자 행 잠금 이후 변경값과 UTC 시각을 저장한다")
  void changesSettings() {
    // given
    when(repository.findById(USER_ID))
        .thenReturn(Optional.of(new NotificationSettings(USER_ID, "1", NOW.minusMinutes(1))));
    when(repository.updateEnabled(USER_ID, "0", NOW)).thenReturn(1);

    // when
    service.updateSettings(USER_ID, false, null);

    // then
    verify(activeUserWriteLock).requireActiveUser(USER_ID);
    verify(repository).updateEnabled(USER_ID, "0", NOW);
  }

  @Test
  @DisplayName("수신 설정의 회원 잠금 경합은 409로 변환하고 설정 조회를 수행하지 않는다")
  void rejectsSettingsUserLockConflict() {
    // given
    doThrow(new CannotAcquireLockException("lock conflict"))
        .when(activeUserWriteLock)
        .requireActiveUser(USER_ID);

    // when
    Throwable thrown = catchThrowable(() -> service.updateSettings(USER_ID, false, null));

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
  @DisplayName("두 설정 변경 중 푸시 갱신의 잠금 경합은 성공 응답으로 처리하지 않는다")
  void rejectsPushUpdateLockConflict() {
    // given
    when(repository.findById(USER_ID))
        .thenReturn(Optional.of(new NotificationSettings(USER_ID, "1", NOW.minusMinutes(1))));
    when(repository.updateEnabled(USER_ID, "0", NOW)).thenReturn(1);
    when(repository.updatePushEnabledAt(USER_ID, NOW))
        .thenThrow(new CannotAcquireLockException("lock conflict"));

    // when
    Throwable thrown = catchThrowable(() -> service.updateSettings(USER_ID, false, true));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(CommonErrorCode.CONCURRENT_REQUEST_CONFLICT));
    verify(repository).updateEnabled(USER_ID, "0", NOW);
    verify(repository).updatePushEnabledAt(USER_ID, NOW);
  }

  @Test
  @DisplayName("같은 수신 설정을 다시 요청하면 수정 시각을 갱신하지 않는다")
  void sameSettingIsIdempotent() {
    // given
    when(repository.findById(USER_ID))
        .thenReturn(Optional.of(new NotificationSettings(USER_ID, "1", NOW.minusMinutes(1))));

    // when
    service.updateSettings(USER_ID, true, null);

    // then
    verify(repository, never()).updateEnabled(any(), any(), any());
  }

  @ParameterizedTest
  @CsvSource({"1,-1,true", "1,0,false", "1,1,false", "0,-1,false"})
  @DisplayName("예약 시각 이전부터 수신 ON을 유지한 경우에만 발송한다")
  void checksReminderEligibility(String enabled, int seconds, boolean expected) {
    // given
    when(repository.findById(USER_ID))
        .thenReturn(
            Optional.of(new NotificationSettings(USER_ID, enabled, NOW.plusSeconds(seconds))));

    // when
    Settings eligible = service.getReminderSettings(USER_ID, NOW);

    // then
    assertThat(eligible.notificationEnabled()).isEqualTo(expected);
    assertThat(eligible.pushEnabled()).isFalse();
  }

  @Test
  @DisplayName("필수 설정 행 누락을 임의의 기본값으로 숨기지 않는다")
  void rejectsMissingSettings() {
    // given
    when(repository.findById(USER_ID)).thenReturn(Optional.empty());

    // when
    Throwable thrown = catchThrowable(() -> service.getSettings(USER_ID));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(CommonErrorCode.INTERNAL_SERVER_ERROR));
  }

  @Test
  @DisplayName("푸시 설정만 변경할 때 기존 To-do 설정 시각과 값은 수정하지 않는다")
  void updatesOnlyPushSetting() {
    // given
    when(repository.findById(USER_ID))
        .thenReturn(Optional.of(new NotificationSettings(USER_ID, "1", NOW.minusMinutes(1))));
    when(repository.updatePushEnabledAt(USER_ID, NOW)).thenReturn(1);

    // when
    service.updateSettings(USER_ID, null, true);

    // then
    verify(activeUserWriteLock).requireActiveUser(USER_ID);
    verify(repository).updatePushEnabledAt(USER_ID, NOW);
    verify(repository, never()).updateEnabled(any(), any(), any());
  }

  @Test
  @DisplayName("두 수신 설정을 생략하면 잘못된 요청으로 거부한다")
  void rejectsEmptySettings() {
    // when
    Throwable thrown = catchThrowable(() -> service.updateSettings(USER_ID, null, null));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_REQUEST));
  }

  @ParameterizedTest
  @CsvSource({"-1,true", "0,false", "1,false"})
  @DisplayName("웹 푸시는 예약 시각 이전에 활성화된 설정만 허용한다")
  void checksPushActivationBoundary(int seconds, boolean expected) {
    // given
    NotificationSettings settings = new NotificationSettings(USER_ID, "1", NOW.minusHours(1));
    ReflectionTestUtils.setField(settings, "pushEnabledAt", NOW.plusSeconds(seconds));
    when(repository.findById(USER_ID)).thenReturn(Optional.of(settings));

    // when
    Settings eligible = service.getReminderSettings(USER_ID, NOW);

    // then
    assertThat(eligible.notificationEnabled()).isTrue();
    assertThat(eligible.pushEnabled()).isEqualTo(expected);
    verify(repository).findById(USER_ID);
  }

  @Test
  @DisplayName("두 설정을 동시에 변경하면 각각의 변경 시각을 같은 트랜잭션에서 저장한다")
  void updatesBothSettings() {
    // given
    when(repository.findById(USER_ID))
        .thenReturn(Optional.of(new NotificationSettings(USER_ID, "1", NOW.minusMinutes(1))));
    when(repository.updateEnabled(USER_ID, "0", NOW)).thenReturn(1);
    when(repository.updatePushEnabledAt(USER_ID, NOW)).thenReturn(1);

    // when
    service.updateSettings(USER_ID, false, true);

    // then
    verify(activeUserWriteLock).requireActiveUser(USER_ID);
    verify(repository).updateEnabled(USER_ID, "0", NOW);
    verify(repository).updatePushEnabledAt(USER_ID, NOW);
  }
}
