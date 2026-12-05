package com.tomo.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.tomo.common.auth.exception.AuthErrorCode;
import com.tomo.common.auth.session.PushRegistrationAccessService.Registration;
import com.tomo.common.exception.BusinessException;
import com.tomo.common.exception.CommonErrorCode;
import com.tomo.user.entity.AccountStatus;
import com.tomo.user.entity.LoginSession;
import com.tomo.user.entity.User;
import com.tomo.user.repository.LoginSessionRepository;
import com.tomo.user.repository.UserRepository;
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
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.CannotAcquireLockException;

@ExtendWith(MockitoExtension.class)
class LoginSessionServiceTest {
  private static final String USER_ID = "user-id";
  private static final long SESSION_ID = 10L;
  private static final Instant NOW = Instant.parse("2026-11-06T00:00:00Z");

  @Mock private UserRepository userRepository;
  @Mock private LoginSessionRepository loginSessionRepository;
  @Mock private User user;
  @Mock private LoginSession session;

  private LoginSessionService service;

  @BeforeEach
  void setUp() {
    service =
        new LoginSessionService(
            userRepository, loginSessionRepository, Clock.fixed(NOW, ZoneOffset.UTC));
  }

  @Test
  @DisplayName("활성 사용자 본인의 만료되지 않은 세션은 유효하다")
  void acceptsValidSession() {
    // given
    when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user));
    when(user.getAccountStatus()).thenReturn(AccountStatus.ACTIVE);
    when(loginSessionRepository.findById(SESSION_ID)).thenReturn(Optional.of(session));
    when(session.getUserId()).thenReturn(USER_ID);
    when(session.getExpiresAt())
        .thenReturn(LocalDateTime.ofInstant(NOW.plusSeconds(60), ZoneOffset.UTC));

    // when
    boolean valid = service.isValidAccessSession(USER_ID, SESSION_ID);

    // then
    assertThat(valid).isTrue();
  }

  @Test
  @DisplayName("가입 대기 사용자는 일반 Access 인증을 할 수 없다")
  void rejectsPendingUser() {
    // given
    when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user));
    when(user.getAccountStatus()).thenReturn(AccountStatus.PENDING);

    // when
    boolean valid = service.isValidAccessSession(USER_ID, SESSION_ID);

    // then
    assertThat(valid).isFalse();
  }

  @Test
  @DisplayName("다른 사용자에게 속한 로그인 세션은 사용할 수 없다")
  void rejectsOtherUsersSession() {
    // given
    when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user));
    when(user.getAccountStatus()).thenReturn(AccountStatus.ACTIVE);
    when(loginSessionRepository.findById(SESSION_ID)).thenReturn(Optional.of(session));
    when(session.getUserId()).thenReturn("another-user");

    // when
    boolean valid = service.isValidAccessSession(USER_ID, SESSION_ID);

    // then
    assertThat(valid).isFalse();
  }

  @Test
  @DisplayName("만료된 로그인 세션은 사용할 수 없다")
  void rejectsExpiredSession() {
    // given
    when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user));
    when(user.getAccountStatus()).thenReturn(AccountStatus.ACTIVE);
    when(loginSessionRepository.findById(SESSION_ID)).thenReturn(Optional.of(session));
    when(session.getUserId()).thenReturn(USER_ID);
    when(session.getExpiresAt())
        .thenReturn(LocalDateTime.ofInstant(NOW.minusSeconds(1), ZoneOffset.UTC));

    // when
    boolean valid = service.isValidAccessSession(USER_ID, SESSION_ID);

    // then
    assertThat(valid).isFalse();
  }

  @Test
  @DisplayName("본인 로그인 세션은 삭제할 수 있다")
  void invalidatesOwnedSession() {
    // given
    when(loginSessionRepository.deleteByIdAndUserId(SESSION_ID, USER_ID)).thenReturn(1L);

    // when
    boolean invalidated = service.invalidateOwnedSession(USER_ID, SESSION_ID);

    // then
    assertThat(invalidated).isTrue();
    verify(loginSessionRepository).deleteByIdAndUserId(SESSION_ID, USER_ID);
  }

  @Test
  @DisplayName("다른 사용자에게 속한 로그인 세션은 삭제할 수 없다")
  void rejectsOtherUsersSessionDeletion() {
    // given
    when(loginSessionRepository.deleteByIdAndUserId(SESSION_ID, USER_ID)).thenReturn(0L);

    // when
    boolean invalidated = service.invalidateOwnedSession(USER_ID, SESSION_ID);

    // then
    assertThat(invalidated).isFalse();
    verify(loginSessionRepository).deleteByIdAndUserId(SESSION_ID, USER_ID);
  }

  @Test
  @DisplayName("잘못된 사용자 ID로는 로그인 세션 삭제를 시도하지 않는다")
  void rejectsInvalidUserIdForDeletion() {
    // when
    boolean invalidated = service.invalidateOwnedSession("", SESSION_ID);

    // then
    assertThat(invalidated).isFalse();
    verifyNoInteractions(loginSessionRepository);
  }

  @Test
  @DisplayName("재발급용 로그인 세션 조회는 비관적 잠금 조회를 사용한다")
  void locksRefreshSession() {
    // given
    when(loginSessionRepository.findByIdForUpdate(SESSION_ID)).thenReturn(Optional.of(session));
    when(session.getExpiresAt())
        .thenReturn(LocalDateTime.ofInstant(NOW.plusSeconds(60), ZoneOffset.UTC));

    // when
    LoginSession result = service.requireRefreshSessionForUpdate(SESSION_ID);

    // then
    assertThat(result).isSameAs(session);
    verify(loginSessionRepository).findByIdForUpdate(SESSION_ID);
  }

  @Test
  @DisplayName("재발급 요청의 세션이 만료됐으면 INVALID_REFRESH_TOKEN을 반환한다")
  void rejectsExpiredRefreshSession() {
    // given
    when(loginSessionRepository.findByIdForUpdate(SESSION_ID)).thenReturn(Optional.of(session));
    when(session.getExpiresAt())
        .thenReturn(LocalDateTime.ofInstant(NOW.minusSeconds(1), ZoneOffset.UTC));

    // when
    // then
    assertThatThrownBy(() -> service.requireRefreshSessionForUpdate(SESSION_ID))
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(AuthErrorCode.INVALID_REFRESH_TOKEN));
  }

  @Test
  @DisplayName("로그아웃할 세션을 소유자 확인과 함께 쓰기 잠금으로 조회한다")
  void locksOwnedLogoutSession() {
    // given
    when(loginSessionRepository.findByIdForUpdate(SESSION_ID)).thenReturn(Optional.of(session));
    when(session.getUserId()).thenReturn(USER_ID);
    when(session.getExpiresAt())
        .thenReturn(LocalDateTime.ofInstant(NOW.plusSeconds(60), ZoneOffset.UTC));

    // when
    LoginSession result = service.requireOwnedSession(USER_ID, SESSION_ID);

    // then
    assertThat(result).isSameAs(session);
    verify(loginSessionRepository).findByIdForUpdate(SESSION_ID);
  }

  @Test
  @DisplayName("만료시간 변경은 Entity 메서드 대신 Repository UPDATE를 호출한다")
  void updatesSessionExpirationWithRepository() {
    // given
    LocalDateTime newExpiresAt = LocalDateTime.ofInstant(NOW.plusSeconds(604800), ZoneOffset.UTC);
    when(loginSessionRepository.updateExpiresAt(SESSION_ID, newExpiresAt)).thenReturn(1);

    // when
    service.extendExpiration(SESSION_ID, newExpiresAt);

    // then
    verify(loginSessionRepository).updateExpiresAt(SESSION_ID, newExpiresAt);
  }

  @Test
  @DisplayName("ACTIVE 계정만 재발급 대상 사용자로 인정한다")
  void checksActiveAccountForRefresh() {
    // given
    when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user));
    when(user.getAccountStatus()).thenReturn(AccountStatus.ACTIVE);

    // when
    boolean active = service.isActiveUser(USER_ID);

    // then
    assertThat(active).isTrue();
  }

  @Test
  @DisplayName("다른 사용자의 로그인 세션에는 접근할 수 없다")
  void rejectsOtherUsersLogoutSession() {
    // given
    when(loginSessionRepository.findByIdForUpdate(SESSION_ID)).thenReturn(Optional.of(session));
    when(session.getUserId()).thenReturn("other-user");

    // when
    // then
    assertThatThrownBy(() -> service.requireOwnedSession(USER_ID, SESSION_ID))
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(AuthErrorCode.INVALID_ACCESS_TOKEN));
  }

  @Test
  @DisplayName("ACTIVE 계정은 잠금 조회 후 새 로그인 세션을 생성한다")
  void createsSessionForActiveUser() {
    // given
    LocalDateTime expiresAt = LocalDateTime.ofInstant(NOW.plusSeconds(604800), ZoneOffset.UTC);

    when(userRepository.findByIdForUpdate(USER_ID)).thenReturn(Optional.of(user));
    when(user.getAccountStatus()).thenReturn(AccountStatus.ACTIVE);
    when(loginSessionRepository.saveAndFlush(any(LoginSession.class))).thenReturn(session);

    // when
    LoginSession result = service.createForActiveUser(USER_ID, expiresAt);

    // then
    assertThat(result).isSameAs(session);
    verify(userRepository).findByIdForUpdate(USER_ID);
    verify(loginSessionRepository).saveAndFlush(any(LoginSession.class));
  }

  @Test
  @DisplayName("PENDING 계정은 최초 로그인 세션을 생성할 수 없다")
  void rejectsPendingUserOnSessionCreation() {
    // given
    LocalDateTime expiresAt = LocalDateTime.ofInstant(NOW.plusSeconds(604800), ZoneOffset.UTC);

    when(userRepository.findByIdForUpdate(USER_ID)).thenReturn(Optional.of(user));
    when(user.getAccountStatus()).thenReturn(AccountStatus.PENDING);

    // when
    // then
    assertThatThrownBy(() -> service.createForActiveUser(USER_ID, expiresAt))
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(AuthErrorCode.SOCIAL_LOGIN_FORBIDDEN));

    verifyNoInteractions(loginSessionRepository);
  }

  @Test
  @DisplayName("세션 만료 시각이 발급 시각보다 이후가 아니면 생성하지 않는다")
  void rejectsInvalidSessionExpiration() {
    // given
    LocalDateTime now = LocalDateTime.ofInstant(NOW, ZoneOffset.UTC);

    // when & then
    assertThatThrownBy(() -> service.createForActiveUser(USER_ID, now))
        .isInstanceOf(IllegalArgumentException.class);

    assertThatThrownBy(() -> service.createForActiveUser(USER_ID, now.minusSeconds(1)))
        .isInstanceOf(IllegalArgumentException.class);

    verifyNoInteractions(userRepository, loginSessionRepository);
  }

  @Test
  @DisplayName("사용자와 로그인 세션의 유효성을 잠금 확인하고 설치 등록을 저장한다")
  void registersInstallationForOwnedSession() {
    // given
    String fid = "c123456789012345678901";
    LocalDateTime now = LocalDateTime.ofInstant(NOW, ZoneOffset.UTC);
    when(userRepository.findByIdForUpdate(USER_ID)).thenReturn(Optional.of(user));
    when(user.getAccountStatus()).thenReturn(AccountStatus.ACTIVE);
    when(loginSessionRepository.findByIdForUpdate(SESSION_ID)).thenReturn(Optional.of(session));
    when(session.getUserId()).thenReturn(USER_ID);
    when(session.getExpiresAt()).thenReturn(now.plusDays(1));
    when(loginSessionRepository.updatePushRegistration(SESSION_ID, fid, now)).thenReturn(1);

    // when
    String version = service.updatePushRegistration(USER_ID, SESSION_ID, fid, null);

    // then
    assertThat(version).isEqualTo(now.atOffset(ZoneOffset.UTC).toString());
    verify(loginSessionRepository).updatePushRegistration(SESSION_ID, fid, now);
  }

  @Test
  @DisplayName("오래된 버전으로 새로운 등록을 해제할 수 없다")
  void rejectsStaleRegistrationUpdate() {
    // given
    LocalDateTime now = LocalDateTime.ofInstant(NOW, ZoneOffset.UTC);
    when(userRepository.findByIdForUpdate(USER_ID)).thenReturn(Optional.of(user));
    when(user.getAccountStatus()).thenReturn(AccountStatus.ACTIVE);
    when(loginSessionRepository.findByIdForUpdate(SESSION_ID)).thenReturn(Optional.of(session));
    when(session.getUserId()).thenReturn(USER_ID);
    when(session.getExpiresAt()).thenReturn(now.plusDays(1));
    when(session.getPushFid()).thenReturn("c123456789012345678901");
    when(session.getPushRegistrationUpdatedAt()).thenReturn(now);

    // when & then
    assertThatThrownBy(() -> service.updatePushRegistration(USER_ID, SESSION_ID, null, null))
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(CommonErrorCode.CONCURRENT_REQUEST_CONFLICT));
    verify(loginSessionRepository, never())
        .updatePushRegistration(anyLong(), nullable(String.class), any());
  }

  @Test
  @DisplayName("무효 설치 해제는 발송 당시 세션·설치·버전이 일치할 때만 수행한다")
  void clearsMatchingRegistrationOnly() {
    // given
    LocalDateTime now = LocalDateTime.ofInstant(NOW, ZoneOffset.UTC);
    Registration registration = new Registration(SESSION_ID, "c123456789012345678901", now);

    // when
    service.clearInvalidRegistration(registration);

    // then
    verify(loginSessionRepository)
        .clearMatchingPushRegistration(SESSION_ID, registration.fid(), now, now.plusNanos(1000));
  }

  @Test
  @DisplayName("발송 대상은 활성 회원의 만료되지 않은 등록 세션만 조회한다")
  void selectsActiveRegistrations() {
    // given
    LocalDateTime now = LocalDateTime.ofInstant(NOW, ZoneOffset.UTC);
    when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user));
    when(user.getAccountStatus()).thenReturn(AccountStatus.ACTIVE);
    when(loginSessionRepository.findByUserIdAndExpiresAtAfterAndPushFidIsNotNullOrderByIdAsc(
            USER_ID, now))
        .thenReturn(List.of(session));
    when(session.getId()).thenReturn(SESSION_ID);
    when(session.getPushFid()).thenReturn("c123456789012345678901");
    when(session.getPushRegistrationUpdatedAt()).thenReturn(now);

    // when
    List<Registration> registrations = service.findActiveRegistrations(USER_ID);

    // then
    assertThat(registrations)
        .containsExactly(new Registration(SESSION_ID, "c123456789012345678901", now));
  }

  @Test
  @DisplayName("형식에 맞지 않는 FID는 저장소 접근 없이 거부한다")
  void rejectsInvalidFid() {
    // when & then
    assertThatThrownBy(() -> service.updatePushRegistration(USER_ID, SESSION_ID, "invalid", null))
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_REQUEST));
    verifyNoInteractions(userRepository, loginSessionRepository);
  }

  @Test
  @DisplayName("등록 해제 직후 최신 버전으로 새 FID를 즉시 등록할 수 있다")
  void registersImmediatelyAfterUnregistration() {
    // given
    LocalDateTime now = LocalDateTime.ofInstant(NOW, ZoneOffset.UTC);
    String fid = "c123456789012345678901";
    String version = now.atOffset(ZoneOffset.UTC).toString();
    LocalDateTime next = now.plusNanos(1000);
    when(userRepository.findByIdForUpdate(USER_ID)).thenReturn(Optional.of(user));
    when(user.getAccountStatus()).thenReturn(AccountStatus.ACTIVE);
    when(loginSessionRepository.findByIdForUpdate(SESSION_ID)).thenReturn(Optional.of(session));
    when(session.getUserId()).thenReturn(USER_ID);
    when(session.getExpiresAt()).thenReturn(now.plusDays(1));
    when(session.getPushRegistrationUpdatedAt()).thenReturn(now);
    when(loginSessionRepository.updatePushRegistration(SESSION_ID, fid, next)).thenReturn(1);

    // when
    String actual = service.updatePushRegistration(USER_ID, SESSION_ID, fid, version);

    // then
    assertThat(actual).isEqualTo(next.atOffset(ZoneOffset.UTC).toString());
    verify(loginSessionRepository).updatePushRegistration(SESSION_ID, fid, next);
  }

  @Test
  @DisplayName("최신 버전의 동일 FID 재확인은 1초 이내에는 수정하지 않는다")
  void preservesRecentIdenticalRegistration() {
    // given
    LocalDateTime now = LocalDateTime.ofInstant(NOW, ZoneOffset.UTC);
    String fid = "c123456789012345678901";
    String version = now.atOffset(ZoneOffset.UTC).toString();
    when(userRepository.findByIdForUpdate(USER_ID)).thenReturn(Optional.of(user));
    when(user.getAccountStatus()).thenReturn(AccountStatus.ACTIVE);
    when(loginSessionRepository.findByIdForUpdate(SESSION_ID)).thenReturn(Optional.of(session));
    when(session.getUserId()).thenReturn(USER_ID);
    when(session.getExpiresAt()).thenReturn(now.plusDays(1));
    when(session.getPushFid()).thenReturn(fid);
    when(session.getPushRegistrationUpdatedAt()).thenReturn(now);

    // when
    String actual = service.updatePushRegistration(USER_ID, SESSION_ID, fid, version);

    // then
    assertThat(actual).isEqualTo(version);
    verify(loginSessionRepository, never())
        .updatePushRegistration(anyLong(), nullable(String.class), any());
  }

  @Test
  @DisplayName("이전 버전의 동일 상태 재전송은 최신 버전을 반환하고 상태를 덮어쓰지 않는다")
  void acceptsSameStateRetryWithoutMutation() {
    // given
    LocalDateTime now = LocalDateTime.ofInstant(NOW, ZoneOffset.UTC);
    String fid = "c123456789012345678901";
    when(userRepository.findByIdForUpdate(USER_ID)).thenReturn(Optional.of(user));
    when(user.getAccountStatus()).thenReturn(AccountStatus.ACTIVE);
    when(loginSessionRepository.findByIdForUpdate(SESSION_ID)).thenReturn(Optional.of(session));
    when(session.getUserId()).thenReturn(USER_ID);
    when(session.getExpiresAt()).thenReturn(now.plusDays(1));
    when(session.getPushFid()).thenReturn(fid);
    when(session.getPushRegistrationUpdatedAt()).thenReturn(now);

    // when
    String actual = service.updatePushRegistration(USER_ID, SESSION_ID, fid, null);

    // then
    assertThat(actual).isEqualTo(now.atOffset(ZoneOffset.UTC).toString());
    verify(loginSessionRepository, never())
        .updatePushRegistration(anyLong(), nullable(String.class), any());
  }

  @Test
  @DisplayName("푸시 등록의 사용자 행 잠금 획득 실패는 공통 409 오류로 변환한다")
  void mapsRegistrationLockFailureToConflict() {
    // given
    when(userRepository.findByIdForUpdate(USER_ID))
        .thenThrow(new CannotAcquireLockException("lock contention"));

    // when
    Throwable thrown =
        org.assertj.core.api.Assertions.catchThrowable(
            () -> service.updatePushRegistration(USER_ID, SESSION_ID, null, null));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(CommonErrorCode.CONCURRENT_REQUEST_CONFLICT));
    verifyNoInteractions(loginSessionRepository);
  }
}
