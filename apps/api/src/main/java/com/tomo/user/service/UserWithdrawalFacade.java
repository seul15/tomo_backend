package com.tomo.user.service;

import com.tomo.category.service.CategoryWithdrawalService;
import com.tomo.common.auth.exception.AuthErrorCode;
import com.tomo.common.exception.BusinessException;
import com.tomo.common.exception.CommonErrorCode;
import com.tomo.focus.service.FocusWithdrawalService;
import com.tomo.notification.service.NotificationWithdrawalService;
import com.tomo.retrospective.service.RetrospectiveWithdrawalService;
import com.tomo.todo.service.TodoWithdrawalService;
import com.tomo.user.entity.SocialProvider;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** OAuth 본인 확인과 MVP 연관 데이터 삭제, 커밋 후 외부 정리를 조정한다. */
@Service
public class UserWithdrawalFacade {
  private static final Logger LOG = LoggerFactory.getLogger(UserWithdrawalFacade.class);
  private static final String WITHDRAWAL_LOCK_PREFIX = "tomo:user:withdrawal:";
  private final UserCommandService userCommandService;
  private final SocialAccountService socialAccountService;
  private final SocialLoginFacade socialLoginFacade;
  private final LoginSessionService loginSessionService;
  private final LoginSessionFacade loginSessionFacade;
  private final RetrospectiveWithdrawalService retrospectiveWithdrawalService;
  private final FocusWithdrawalService focusWithdrawalService;
  private final NotificationWithdrawalService notificationWithdrawalService;
  private final TodoWithdrawalService todoWithdrawalService;
  private final CategoryWithdrawalService categoryWithdrawalService;
  private final RedissonClient redissonClient;
  private final TransactionTemplate transactionTemplate;

  /**
   * 기존 회원 서비스와 다른 도메인의 공개 삭제 계약을 주입받는다.
   *
   * @param userCommandService 회원 변경 서비스
   * @param socialAccountService 기존 소셜 계정 서비스
   * @param socialLoginFacade 기존 OAuth 인증 흐름
   * @param loginSessionService 로그인 세션 서비스
   * @param loginSessionFacade 커밋 후 기존 Redis 폐기 로직
   * @param retrospectiveWithdrawalService 집중 회고 삭제 계약
   * @param focusWithdrawalService 집중 세션 삭제 계약
   * @param notificationWithdrawalService 알림·설정 삭제 계약
   * @param todoWithdrawalService To-do 삭제 계약
   * @param categoryWithdrawalService 공부 카테고리 삭제 계약
   * @param redissonClient 중복 탈퇴 요청 제어
   * @param transactionManager 전체 DB 탈퇴의 트랜잭션 관리자
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "Spring이 관리하는 빈과 공개 서비스 계약을 공유 의존성으로 주입받는다.")
  public UserWithdrawalFacade(
      UserCommandService userCommandService,
      SocialAccountService socialAccountService,
      SocialLoginFacade socialLoginFacade,
      LoginSessionService loginSessionService,
      LoginSessionFacade loginSessionFacade,
      RetrospectiveWithdrawalService retrospectiveWithdrawalService,
      FocusWithdrawalService focusWithdrawalService,
      NotificationWithdrawalService notificationWithdrawalService,
      TodoWithdrawalService todoWithdrawalService,
      CategoryWithdrawalService categoryWithdrawalService,
      RedissonClient redissonClient,
      PlatformTransactionManager transactionManager) {
    this.userCommandService = userCommandService;
    this.socialAccountService = socialAccountService;
    this.socialLoginFacade = socialLoginFacade;
    this.loginSessionService = loginSessionService;
    this.loginSessionFacade = loginSessionFacade;
    this.retrospectiveWithdrawalService = retrospectiveWithdrawalService;
    this.focusWithdrawalService = focusWithdrawalService;
    this.notificationWithdrawalService = notificationWithdrawalService;
    this.todoWithdrawalService = todoWithdrawalService;
    this.categoryWithdrawalService = categoryWithdrawalService;
    this.redissonClient = redissonClient;
    this.transactionTemplate = new TransactionTemplate(transactionManager);
    this.transactionTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
  }

  /**
   * 소셜 OAuth 본인 확인을 완료한 회원의 계정과 연관 데이터를 삭제한다.
   *
   * <p>사용자별 분산 락으로 동일 회원의 중복 탈퇴 요청을 방지한다. 현재 로그인 세션과 소셜 계정 정보를 확인한 뒤 Google 또는 Kakao의 인가 코드를 검증하고
   * 연결을 해제한다.
   *
   * <p>외부 OAuth 요청은 DB 트랜잭션 밖에서 수행한다. 회원 행 잠금 아래 로그인 세션, 학습 기록, 소셜 연결 및 약관 동의 이력을 삭제하고 회원 상태를
   * DELETE로 전환한다.
   *
   * <p>필수 DB 처리 실패 시 전체 트랜잭션을 롤백한다. 단, 이미 완료된 소셜 연결 해제는 DB 롤백으로 복원되지 않는다.
   *
   * <p>DB 커밋 후 Redis Refresh Token 폐기와 기존 프로필 이미지 정리를 수행한다. 집중 세션의 Redis 데이터는 기존 Outbox를 통해 정리한다.
   *
   * <p>잠금 해제 실패는 별도 로그로 기록하며, 이미 확정된 업무 처리 결과를 변경하지 않는다.
   *
   * @param userId 인증된 사용자 ID
   * @param sessionId Access Token의 로그인 세션 ID
   * @param authorizationCode 탈퇴 인증에서 새로 발급받은 일회성 인가 코드
   * @param codeVerifier Google PKCE 원본 검증값. Kakao는 null
   * @param redirectUri 인가 요청에 사용한 전체 URI
   * @throws BusinessException 인증 실패, 탈퇴 권한 없음, 중복 요청 또는 데이터 처리 실패
   * @throws IllegalStateException 트랜잭션 결과가 없는 경우
   */
  public void withdraw(
      String userId,
      long sessionId,
      String authorizationCode,
      String codeVerifier,
      String redirectUri) {
    if (userId == null || userId.isBlank() || sessionId <= 0) {
      throw new BusinessException(AuthErrorCode.INVALID_ACCESS_TOKEN);
    }
    if (authorizationCode == null || authorizationCode.isBlank()) {
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }
    RLock lock = redissonClient.getLock(WITHDRAWAL_LOCK_PREFIX + userId);
    boolean acquired;
    try {
      acquired = lock.tryLock(0, TimeUnit.SECONDS);
    } catch (InterruptedException exception) {
      Thread.currentThread().interrupt();
      throw new BusinessException(CommonErrorCode.INTERNAL_SERVER_ERROR);
    }
    if (!acquired) {
      throw new BusinessException(CommonErrorCode.CONCURRENT_REQUEST_CONFLICT);
    }
    try {
      if (!loginSessionService.isValidAccessSession(userId, sessionId)) {
        throw new BusinessException(AuthErrorCode.INVALID_ACCESS_TOKEN);
      }
      UserCommandService.WithdrawalIdentity identity =
          userCommandService.getWithdrawalIdentity(userId);
      if (identity.provider() == SocialProvider.KAKAO && codeVerifier != null) {
        throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
      }
      socialLoginFacade.verifyAndDisconnect(
          identity.provider(), identity.subject(), authorizationCode, codeVerifier, redirectUri);
      WithdrawalResult result;
      try {
        result =
            transactionTemplate.execute(
                status -> withdrawInTransaction(userId, sessionId, identity));
        if (result == null) {
          throw new IllegalStateException("회원 탈퇴 트랜잭션 결과가 없습니다.");
        }
      } catch (RuntimeException exception) {
        // OAuth 연결 해제는 DB 롤백으로 복원되지 않는다. 인증 정보 원문을 기록하지 않는다.
        LOG.error("소셜 연결 해제 후 회원 DB 탈퇴 실패. provider={}", identity.provider());
        throw exception;
      }
      for (LoginSessionService.DeletedSession session : result.sessions()) {
        loginSessionFacade.revokeAfterCommittedDeletion(session.id(), session.expiresAt());
      }
      userCommandService.deleteUnreferencedImage(result.publicId());
      LOG.info("회원 탈퇴 완료. provider={}", identity.provider());
    } finally {
      // 잠금 해제 실패가 이미 커밋된 탈퇴 결과나 원래 업무 예외를 덮지 않도록 한다.
      try {
        if (lock.isHeldByCurrentThread()) {
          lock.unlock();
        }
      } catch (RuntimeException exception) {
        LOG.error("회원 탈퇴 분산 락 해제 실패. type={}", exception.getClass().getSimpleName());
      }
    }
  }

  /**
   * 탈퇴 트랜잭션에서 세션을 무효화하고 FK 제약에 맞춰 회원 관련 데이터를 삭제한다.
   *
   * <p>To-do를 참조하는 알림과 집중 관련 데이터를 먼저 삭제한 뒤 To-do를 삭제한다.
   *
   * @param userId 탈퇴 회원 ID
   * @param sessionId 현재 로그인 세션 ID
   * @param identity 본인 확인에 사용한 소셜 인증 정보
   * @return 커밋 이후 후속 처리에 필요한 탈퇴 전 식별자와 삭제 세션 정보
   */
  private WithdrawalResult withdrawInTransaction(
      String userId, long sessionId, UserCommandService.WithdrawalIdentity identity) {
    String previousPublicId = userCommandService.prepareWithdrawal(userId, identity);
    List<LoginSessionService.DeletedSession> sessions =
        loginSessionService.invalidateAllForWithdrawal(userId, sessionId);
    List<String> sessionIds = focusWithdrawalService.findSessionIdsForWithdrawal(userId);
    // FK 제약에 따라 회고와 방해요소를 먼저 삭제하고,
    // 집중 세션의 하위 기록과 세션을 삭제한 뒤 To-do를 삭제한다.
    retrospectiveWithdrawalService.deleteBySessionIds(sessionIds);
    focusWithdrawalService.deleteAllByUserId(userId);
    // 알림은 To-do의 복합 FK를 참조하므로 To-do보다 먼저 삭제한다.
    notificationWithdrawalService.deleteAllByUserId(userId);
    todoWithdrawalService.deleteAllByUserId(userId);
    categoryWithdrawalService.deleteAllByUserId(userId);
    socialAccountService.removeForWithdrawal(userId);
    userCommandService.completeWithdrawal(userId);
    return new WithdrawalResult(previousPublicId, sessions);
  }

  private record WithdrawalResult(
      String publicId, List<LoginSessionService.DeletedSession> sessions) {
    /** 삭제된 세션 정보를 불변 목록으로 보관한다. */
    private WithdrawalResult {
      sessions = List.copyOf(sessions);
    }
  }
}
