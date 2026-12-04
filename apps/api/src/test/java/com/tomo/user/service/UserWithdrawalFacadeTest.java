package com.tomo.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.tomo.category.service.CategoryWithdrawalService;
import com.tomo.common.exception.BusinessException;
import com.tomo.common.exception.CommonErrorCode;
import com.tomo.focus.service.FocusWithdrawalService;
import com.tomo.retrospective.service.RetrospectiveWithdrawalService;
import com.tomo.todo.service.TodoWithdrawalService;
import com.tomo.user.entity.SocialProvider;
import com.tomo.user.exception.UserErrorCode;
import java.time.LocalDateTime;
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
  @Mock private SocialAccountService socialAccountService;
  @Mock private SocialLoginFacade socialLoginFacade;
  @Mock private LoginSessionService loginSessionService;
  @Mock private LoginSessionFacade loginSessionFacade;
  @Mock private RetrospectiveWithdrawalService retrospectiveWithdrawalService;
  @Mock private FocusWithdrawalService focusWithdrawalService;
  @Mock private TodoWithdrawalService todoWithdrawalService;
  @Mock private CategoryWithdrawalService categoryWithdrawalService;
  @Mock private RedissonClient redissonClient;
  @Mock private RLock lock;
  @Mock private PlatformTransactionManager transactionManager;
  @Mock private TransactionStatus transactionStatus;
  private UserWithdrawalFacade facade;

  @BeforeEach
  void setUp() {
    facade =
        new UserWithdrawalFacade(
            userCommandService,
            socialAccountService,
            socialLoginFacade,
            loginSessionService,
            loginSessionFacade,
            retrospectiveWithdrawalService,
            focusWithdrawalService,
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
                new LoginSessionService.DeletedSession(SESSION_ID, EXPIRES_AT),
                new LoginSessionService.DeletedSession(20L, EXPIRES_AT)));
    when(focusWithdrawalService.findSessionIdsForWithdrawal(USER_ID))
        .thenReturn(List.of("session_1"));

    // when
    facade.withdraw(USER_ID, SESSION_ID, "code", null);

    // then
    InOrder order =
        inOrder(
            socialLoginFacade,
            transactionManager,
            userCommandService,
            loginSessionService,
            retrospectiveWithdrawalService,
            focusWithdrawalService,
            todoWithdrawalService,
            categoryWithdrawalService,
            socialAccountService,
            loginSessionFacade);
    order.verify(socialLoginFacade).verifyAndDisconnect(SocialProvider.KAKAO, "123", "code", null);
    order.verify(transactionManager).getTransaction(any(TransactionDefinition.class));
    order.verify(userCommandService).prepareWithdrawal(USER_ID, IDENTITY);
    order.verify(loginSessionService).invalidateAllForWithdrawal(USER_ID, SESSION_ID);
    order.verify(focusWithdrawalService).findSessionIdsForWithdrawal(USER_ID);
    order.verify(retrospectiveWithdrawalService).deleteBySessionIds(List.of("session_1"));
    order.verify(focusWithdrawalService).deleteAllByUserId(USER_ID);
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
        .verifyAndDisconnect(SocialProvider.KAKAO, "123", "code", null);

    // when
    Throwable thrown = catchThrowable(() -> facade.withdraw(USER_ID, SESSION_ID, "code", null));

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
    Throwable thrown = catchThrowable(() -> facade.withdraw(USER_ID, SESSION_ID, "code", null));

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
    Throwable thrown = catchThrowable(() -> facade.withdraw(USER_ID, SESSION_ID, "code", null));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(CommonErrorCode.CONCURRENT_REQUEST_CONFLICT));
    verifyNoInteractions(socialLoginFacade, userCommandService, transactionManager);
  }

  private void prepareAuthenticatedWithdrawal() throws InterruptedException {
    when(redissonClient.getLock(LOCK_KEY)).thenReturn(lock);
    when(lock.tryLock(0, TimeUnit.SECONDS)).thenReturn(true);
    when(lock.isHeldByCurrentThread()).thenReturn(true);
    when(loginSessionService.isValidAccessSession(USER_ID, SESSION_ID)).thenReturn(true);
    when(userCommandService.getWithdrawalIdentity(USER_ID)).thenReturn(IDENTITY);
  }
}
