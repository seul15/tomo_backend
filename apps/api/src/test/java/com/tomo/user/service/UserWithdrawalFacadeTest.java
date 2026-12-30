package com.tomo.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.tomo.category.service.CategoryWithdrawalService;
import com.tomo.common.auth.exception.AuthErrorCode;
import com.tomo.common.auth.token.AccessTokenProvider;
import com.tomo.common.exception.BusinessException;
import com.tomo.common.exception.CommonErrorCode;
import com.tomo.focus.service.FocusWithdrawalService;
import com.tomo.integration.redis.RedisStringClient;
import com.tomo.notification.service.NotificationWithdrawalService;
import com.tomo.retrospective.service.RetrospectiveWithdrawalService;
import com.tomo.todo.service.TodoWithdrawalService;
import com.tomo.user.entity.SocialProvider;
import com.tomo.user.exception.UserErrorCode;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;

@ExtendWith(MockitoExtension.class)
class UserWithdrawalFacadeTest {
  private static final String USER_ID = "user-id";
  private static final long SESSION_ID = 10L;
  private static final String LOCK_KEY = "tomo:user:withdrawal:" + USER_ID;
  private static final UserCommandService.WithdrawalIdentity IDENTITY =
      new UserCommandService.WithdrawalIdentity(SocialProvider.KAKAO, "123");
  private static final LocalDateTime EXPIRES_AT = LocalDateTime.of(2026, 12, 5, 0, 0);

  @Mock private UserCommandService userCommandService;
  @Mock private FirebaseInstallationDeletionService installationDeletionService;
  @Mock private SocialAccountService socialAccountService;
  @Mock private SocialLoginFacade socialLoginFacade;
  @Mock private LoginSessionService loginSessionService;
  @Mock private LoginSessionFacade loginSessionFacade;
  @Mock private RetrospectiveWithdrawalService retrospectiveWithdrawalService;
  @Mock private FocusWithdrawalService focusWithdrawalService;
  @Mock private NotificationWithdrawalService notificationWithdrawalService;
  @Mock private TodoWithdrawalService todoWithdrawalService;
  @Mock private CategoryWithdrawalService categoryWithdrawalService;
  @Mock private RedissonClient redissonClient;
  @Mock private RLock lock;
  @Mock private PlatformTransactionManager transactionManager;
  @Mock private TransactionStatus transactionStatus;
  @Mock private StringRedisTemplate redis;
  @Mock private ValueOperations<String, String> values;
  private UserWithdrawalFacade facade;

  @BeforeEach
  void setUp() {
    facade = withdrawalFacade(loginSessionFacade);
  }

  private UserWithdrawalFacade withdrawalFacade(LoginSessionFacade sessions) {
    return new UserWithdrawalFacade(
        userCommandService,
        installationDeletionService,
        socialAccountService,
        socialLoginFacade,
        loginSessionService,
        sessions,
        retrospectiveWithdrawalService,
        focusWithdrawalService,
        notificationWithdrawalService,
        todoWithdrawalService,
        categoryWithdrawalService,
        redissonClient,
        transactionManager);
  }

  @Test
  @DisplayName("본인 확인 후 하나의 트랜잭션에서 FK 순서로 삭제하고 커밋 후 토큰과 이미지를 정리한다")
  void withdrawsAndCleansExternalDataAfterCommit() throws Exception {
    // given
    prepareAuthenticatedWithdrawal();
    when(transactionManager.getTransaction(any(TransactionDefinition.class)))
        .thenReturn(transactionStatus);
    when(userCommandService.prepareWithdrawal(USER_ID, IDENTITY)).thenReturn("old-image");
    when(loginSessionService.invalidateAllForWithdrawal(USER_ID, SESSION_ID))
        .thenReturn(
            List.of(
                new LoginSessionService.DeletedSession(
                    SESSION_ID, EXPIRES_AT, "c123456789012345678901"),
                new LoginSessionService.DeletedSession(20L, EXPIRES_AT, "d123456789012345678901")));
    when(focusWithdrawalService.findSessionIdsForWithdrawal(USER_ID))
        .thenReturn(List.of("session_1"));

    // when
    facade.withdraw(USER_ID, SESSION_ID, "code", null, "http://localhost:5173");

    // then
    InOrder order =
        inOrder(
            socialLoginFacade,
            transactionManager,
            userCommandService,
            loginSessionService,
            installationDeletionService,
            retrospectiveWithdrawalService,
            focusWithdrawalService,
            notificationWithdrawalService,
            todoWithdrawalService,
            categoryWithdrawalService,
            socialAccountService,
            loginSessionFacade);
    order
        .verify(socialLoginFacade)
        .verifyAndDisconnect(SocialProvider.KAKAO, "123", "code", null, "http://localhost:5173");
    order.verify(transactionManager).getTransaction(any(TransactionDefinition.class));
    order.verify(userCommandService).prepareWithdrawal(USER_ID, IDENTITY);
    order.verify(loginSessionService).invalidateAllForWithdrawal(USER_ID, SESSION_ID);
    order
        .verify(installationDeletionService)
        .enqueueForWithdrawal(USER_ID, List.of("c123456789012345678901", "d123456789012345678901"));
    order.verify(focusWithdrawalService).findSessionIdsForWithdrawal(USER_ID);
    order.verify(retrospectiveWithdrawalService).deleteBySessionIds(List.of("session_1"));
    order.verify(focusWithdrawalService).deleteAllByUserId(USER_ID);
    order.verify(notificationWithdrawalService).deleteAllByUserId(USER_ID);
    order.verify(todoWithdrawalService).deleteAllByUserId(USER_ID);
    order.verify(categoryWithdrawalService).deleteAllByUserId(USER_ID);
    order.verify(socialAccountService).removeForWithdrawal(USER_ID);
    order.verify(userCommandService).completeWithdrawal(USER_ID);
    order.verify(transactionManager).commit(transactionStatus);
    order.verify(loginSessionFacade).revokeAfterCommittedDeletion(SESSION_ID, EXPIRES_AT);
    order.verify(loginSessionFacade).revokeAfterCommittedDeletion(20L, EXPIRES_AT);
    order.verify(userCommandService).deleteUnreferencedImage("old-image");
    verify(lock).unlock();
  }

  @Test
  @DisplayName("다른 소셜 계정이면 DB 탈퇴 및 외부 정리를 수행하지 않는다")
  void rejectsDifferentAccount() throws Exception {
    // given
    prepareAuthenticatedWithdrawal();
    doThrow(new BusinessException(UserErrorCode.ACCOUNT_DELETION_FORBIDDEN))
        .when(socialLoginFacade)
        .verifyAndDisconnect(SocialProvider.KAKAO, "123", "code", null, null);

    // when
    Throwable thrown =
        catchThrowable(() -> facade.withdraw(USER_ID, SESSION_ID, "code", null, null));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(UserErrorCode.ACCOUNT_DELETION_FORBIDDEN));
    verifyNoInteractions(
        transactionManager,
        focusWithdrawalService,
        retrospectiveWithdrawalService,
        todoWithdrawalService,
        categoryWithdrawalService,
        loginSessionFacade,
        socialAccountService);
    verify(userCommandService, never()).completeWithdrawal(USER_ID);
    verify(userCommandService, never()).deleteUnreferencedImage(any());
    verify(lock).unlock();
  }

  @Test
  @DisplayName("연관 데이터 삭제 실패 시 DB 트랜잭션을 롤백하고 커밋 후 정리를 하지 않는다")
  void rollsBackWhenCleanupFails() throws Exception {
    // given
    prepareAuthenticatedWithdrawal();
    when(transactionManager.getTransaction(any(TransactionDefinition.class)))
        .thenReturn(transactionStatus);
    when(focusWithdrawalService.findSessionIdsForWithdrawal(USER_ID))
        .thenReturn(List.of("session_1"));
    doThrow(new IllegalStateException("DB failure"))
        .when(focusWithdrawalService)
        .deleteAllByUserId(USER_ID);

    // when
    Throwable thrown =
        catchThrowable(() -> facade.withdraw(USER_ID, SESSION_ID, "code", null, null));

    // then
    assertThat(thrown).isInstanceOf(IllegalStateException.class);
    verify(transactionManager).rollback(transactionStatus);
    verifyNoInteractions(
        todoWithdrawalService, categoryWithdrawalService, socialAccountService, loginSessionFacade);
    verify(transactionManager, never()).commit(transactionStatus);
    verify(userCommandService, never()).completeWithdrawal(USER_ID);
    verify(userCommandService, never()).deleteUnreferencedImage(any());
    verify(lock).unlock();
  }

  @Test
  @DisplayName("같은 회원의 동시 탈퇴 요청은 OAuth 호출 전에 충돌로 거부한다")
  void rejectsConcurrentWithdrawal() throws Exception {
    // given
    when(redissonClient.getLock(LOCK_KEY)).thenReturn(lock);
    when(lock.tryLock(0, TimeUnit.SECONDS)).thenReturn(false);

    // when
    Throwable thrown =
        catchThrowable(() -> facade.withdraw(USER_ID, SESSION_ID, "code", null, null));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(CommonErrorCode.CONCURRENT_REQUEST_CONFLICT));
    verifyNoInteractions(socialLoginFacade, userCommandService, transactionManager);
  }

  @Test
  @DisplayName("DB 탈퇴 커밋 후 분산 락 해제에 실패해도 탈퇴 성공을 유지한다")
  void preservesSuccessWhenUnlockFails() throws Exception {
    // given
    prepareAuthenticatedWithdrawal();
    when(transactionManager.getTransaction(any(TransactionDefinition.class)))
        .thenReturn(transactionStatus);
    when(loginSessionService.invalidateAllForWithdrawal(USER_ID, SESSION_ID))
        .thenReturn(
            List.of(
                new LoginSessionService.DeletedSession(
                    SESSION_ID, EXPIRES_AT, "c123456789012345678901")));
    doThrow(new IllegalStateException("Redis unavailable")).when(lock).unlock();

    // when
    Throwable thrown =
        catchThrowable(() -> facade.withdraw(USER_ID, SESSION_ID, "code", null, null));

    // then
    assertThat(thrown).isNull();
    verify(transactionManager).commit(transactionStatus);
    verify(loginSessionFacade).revokeAfterCommittedDeletion(SESSION_ID, EXPIRES_AT);
    verify(lock).unlock();
  }

  @Test
  @DisplayName("분산 락 소유권 조회 실패가 기존 탈퇴 업무 예외를 덮지 않는다")
  void preservesOriginalFailureWhenLockCheckFails() throws Exception {
    // given
    prepareAuthenticatedWithdrawal();
    BusinessException original = new BusinessException(UserErrorCode.ACCOUNT_DELETION_FORBIDDEN);
    doThrow(original)
        .when(socialLoginFacade)
        .verifyAndDisconnect(SocialProvider.KAKAO, "123", "code", null, null);
    when(lock.isHeldByCurrentThread()).thenThrow(new IllegalStateException("Redis unavailable"));

    // when
    Throwable thrown =
        catchThrowable(() -> facade.withdraw(USER_ID, SESSION_ID, "code", null, null));

    // then
    assertThat(thrown).isSameAs(original);
    verifyNoInteractions(transactionManager, loginSessionFacade);
    verify(lock, never()).unlock();
  }

  @Test
  @DisplayName("탈퇴 이후 기존 세션으로 반복 요청하면 OAuth 호출 전에 인증을 거부한다")
  void rejectsWithdrawalWithInvalidSession() throws Exception {
    // given
    when(redissonClient.getLock(LOCK_KEY)).thenReturn(lock);
    when(lock.tryLock(0, TimeUnit.SECONDS)).thenReturn(true);
    when(lock.isHeldByCurrentThread()).thenReturn(true);
    when(loginSessionService.isValidAccessSession(USER_ID, SESSION_ID)).thenReturn(false);

    // when
    Throwable thrown =
        catchThrowable(() -> facade.withdraw(USER_ID, SESSION_ID, "code", null, null));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(AuthErrorCode.INVALID_ACCESS_TOKEN));
    verifyNoInteractions(
        userCommandService, socialLoginFacade, transactionManager, loginSessionFacade);
    verify(lock).unlock();
  }

  private void prepareAuthenticatedWithdrawal() throws InterruptedException {
    when(redissonClient.getLock(LOCK_KEY)).thenReturn(lock);
    when(lock.tryLock(0, TimeUnit.SECONDS)).thenReturn(true);
    when(lock.isHeldByCurrentThread()).thenReturn(true);
    when(loginSessionService.isValidAccessSession(USER_ID, SESSION_ID)).thenReturn(true);
    when(userCommandService.getWithdrawalIdentity(USER_ID)).thenReturn(IDENTITY);
  }

  @Test
  @DisplayName("탈퇴 커밋 후 첫 Redis 쓰기가 실패해도 다음 세션을 폐기하고 이미지 삭제를 요청한다")
  void redisFailureDoesNotSkipImageCleanup() throws Exception {
    // given
    prepareAuthenticatedWithdrawal();
    Clock clock = Clock.fixed(EXPIRES_AT.minusHours(1).toInstant(ZoneOffset.UTC), ZoneOffset.UTC);
    var tokens = new RefreshTokenService(new RedisStringClient(redis), clock);
    var sessions =
        new LoginSessionFacade(
            loginSessionService,
            tokens,
            mock(AccessTokenProvider.class),
            clock,
            transactionManager,
            redissonClient,
            Duration.ofHours(1),
            Duration.ofDays(7));
    when(transactionManager.getTransaction(any(TransactionDefinition.class)))
        .thenReturn(transactionStatus);
    when(userCommandService.prepareWithdrawal(USER_ID, IDENTITY)).thenReturn("old-image");
    when(loginSessionService.invalidateAllForWithdrawal(USER_ID, SESSION_ID))
        .thenReturn(
            List.of(
                new LoginSessionService.DeletedSession(
                    SESSION_ID, EXPIRES_AT, "c123456789012345678901"),
                new LoginSessionService.DeletedSession(20L, EXPIRES_AT, "d123456789012345678901")));
    when(redis.opsForValue()).thenReturn(values);
    Duration ttl = Duration.ofHours(1);
    doThrow(new RedisConnectionFailureException("test"))
        .when(values)
        .set("auth:refresh:session:10", "__REVOKED__", ttl);

    // when
    withdrawalFacade(sessions).withdraw(USER_ID, SESSION_ID, "code", null, "http://localhost:5173");

    // then
    InOrder order = inOrder(transactionManager, values, userCommandService, lock);
    order.verify(transactionManager).commit(transactionStatus);
    order.verify(values).set("auth:refresh:session:10", "__REVOKED__", ttl);
    order.verify(values).set("auth:refresh:session:20", "__REVOKED__", ttl);
    order.verify(userCommandService).deleteUnreferencedImage("old-image");
    order.verify(lock).unlock();
  }
}
