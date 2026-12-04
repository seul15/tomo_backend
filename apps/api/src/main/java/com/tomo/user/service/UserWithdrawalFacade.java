package com.tomo.user.service;

import com.tomo.category.service.CategoryWithdrawalService;
import com.tomo.common.auth.exception.AuthErrorCode;
import com.tomo.common.exception.BusinessException;
import com.tomo.common.exception.CommonErrorCode;
import com.tomo.focus.service.FocusWithdrawalService;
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
    this.todoWithdrawalService = todoWithdrawalService;
    this.categoryWithdrawalService = categoryWithdrawalService;
    this.redissonClient = redissonClient;
    this.transactionTemplate = new TransactionTemplate(transactionManager);
    this.transactionTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
  }

  /**
   * 현재 세션과 소셜 본인 확인이 유효한 회원을 탈퇴 처리한다.
   *
   * <p>OAuth 연결 해제는 DB 트랜잭션 밖에서 실행한다. 연관 데이터의 삭제는 하나의 DB 트랜잭션으로 처리하고, Redis 로그인 토큰 및 업로드 이미지 정리는 DB
   * 커밋 후 실행한다.
   *
   * @param userId 인증된 사용자 ID
   * @param sessionId Access Token의 로그인 세션 ID
   * @param authorizationCode 새 OAuth 인가 코드
   * @param codeVerifier Google PKCE 검증값 또는 null
   * @throws BusinessException 인증 실패, 중복 요청 충돌 또는 데이터 처리 실패
   * @throws IllegalStateException 트랜잭션 결과가 없는 경우
   */
  public void withdraw(
      String userId, long sessionId, String authorizationCode, String codeVerifier) {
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
          identity.provider(), identity.subject(), authorizationCode, codeVerifier);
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
      if (lock.isHeldByCurrentThread()) {
        lock.unlock();
      }
    }
  }

  private WithdrawalResult withdrawInTransaction(
      String userId, long sessionId, UserCommandService.WithdrawalIdentity identity) {
    String previousPublicId = userCommandService.prepareWithdrawal(userId, identity);
    List<LoginSessionService.DeletedSession> sessions =
        loginSessionService.invalidateAllForWithdrawal(userId, sessionId);
    List<String> sessionIds = focusWithdrawalService.findSessionIdsForWithdrawal(userId);
    // 회고 → 집중 세션 → To-do 순으로 삭제해 FK 제약을 유지한다.
    retrospectiveWithdrawalService.deleteBySessionIds(sessionIds);
    focusWithdrawalService.deleteAllByUserId(userId);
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
