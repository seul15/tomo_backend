package com.tomo.user.service;

import com.tomo.common.auth.exception.AuthErrorCode;
import com.tomo.common.auth.session.AccessSessionValidator;
import com.tomo.common.auth.session.PushRegistrationAccessService;
import com.tomo.common.exception.BusinessException;
import com.tomo.common.exception.CommonErrorCode;
import com.tomo.common.exception.ErrorCode;
import com.tomo.user.entity.AccountStatus;
import com.tomo.user.entity.LoginSession;
import com.tomo.user.entity.User;
import com.tomo.user.exception.MySqlDuplicateKeyDetector;
import com.tomo.user.repository.LoginSessionRepository;
import com.tomo.user.repository.UserRepository;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Access 인증과 로그인 세션 잠금 조회·만료 연장·무효화 및 푸시 등록을 관리한다. */
@Service
public class LoginSessionService implements AccessSessionValidator, PushRegistrationAccessService {
  private static final Pattern FID_PATTERN = Pattern.compile("[A-Za-z0-9_-]{22}");
  private static final long REGISTRATION_REFRESH_INTERVAL_SECONDS = 1L;
  private final UserRepository userRepository;
  private final LoginSessionRepository loginSessionRepository;
  private final Clock clock;

  /**
   * 인증 상태 조회에 필요한 의존성을 주입한다.
   *
   * @param userRepository 사용자 저장소
   * @param loginSessionRepository 로그인 세션 저장소
   * @param clock 인증 시각 확인에 사용할 시계
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "Spring이 관리하는 JPA Repository를 공유 의존성으로 주입받는다.")
  public LoginSessionService(
      UserRepository userRepository, LoginSessionRepository loginSessionRepository, Clock clock) {
    this.userRepository = userRepository;
    this.loginSessionRepository = loginSessionRepository;
    this.clock = clock;
  }

  /**
   * 활성 사용자에게 속한 만료되지 않은 로그인 세션인지 확인한다.
   *
   * @param userId 사용자 ID
   * @param sessionId 로그인 세션 ID
   * @return 인증에 유효한 사용자와 세션이면 true
   */
  @Override
  @Transactional(readOnly = true)
  public boolean isValidAccessSession(String userId, long sessionId) {
    if (userId == null || userId.isBlank() || sessionId <= 0) {
      return false;
    }

    if (!isActiveUser(userId)) {
      return false;
    }

    return loginSessionRepository
        .findById(sessionId)
        .filter(session -> isOwnedUnexpired(session, userId))
        .isPresent();
  }

  /**
   * 사용자 소유권을 확인하고 로그인 세션을 조회한다.
   *
   * @param userId 사용자 ID
   * @param sessionId 로그인 세션 ID
   * @return 소유권이 확인된 로그인 세션
   * @throws BusinessException 요청 또는 세션 소유권이 유효하지 않은 경우
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public LoginSession requireOwnedSession(String userId, long sessionId) {
    if (userId == null || userId.isBlank() || sessionId <= 0) {
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }

    LoginSession session =
        loginSessionRepository
            .findByIdForUpdate(sessionId)
            .orElseThrow(() -> new BusinessException(AuthErrorCode.INVALID_ACCESS_TOKEN));

    if (!isOwnedUnexpired(session, userId)) {
      throw new BusinessException(AuthErrorCode.INVALID_ACCESS_TOKEN);
    }

    return session;
  }

  /**
   * 지정된 사용자가 소유한 로그인 세션을 삭제한다.
   *
   * @param userId 세션 소유자 ID
   * @param sessionId 로그인 세션 ID
   * @return 해당 사용자의 세션이 삭제되었으면 true
   */
  @Transactional
  public boolean invalidateOwnedSession(String userId, long sessionId) {
    if (userId == null || userId.isBlank() || sessionId <= 0) {
      return false;
    }

    return loginSessionRepository.deleteByIdAndUserId(sessionId, userId) > 0;
  }

  /**
   * Refresh Token이 가리키는 로그인 세션을 쓰기 잠금으로 조회하고 만료 여부를 검사한다.
   *
   * @param sessionId Refresh Token에서 추출한 로그인 세션 ID
   * @return 유효기간 내에 존재하는 로그인 세션
   * @throws BusinessException 세션이 없거나 만료된 경우
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public LoginSession requireRefreshSessionForUpdate(long sessionId) {
    if (sessionId <= 0) {
      throw new BusinessException(AuthErrorCode.INVALID_REFRESH_TOKEN);
    }

    LoginSession session =
        loginSessionRepository
            .findByIdForUpdate(sessionId)
            .orElseThrow(() -> new BusinessException(AuthErrorCode.INVALID_REFRESH_TOKEN));

    LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    if (!session.getExpiresAt().isAfter(now)) {
      throw new BusinessException(AuthErrorCode.INVALID_REFRESH_TOKEN);
    }
    return session;
  }

  /**
   * 사용자의 계정이 ACTIVE 상태인지 확인한다. Refresh Token 일치 판정 전에는 상태를 외부로 노출하지 않는다.
   *
   * @param userId 계정 ID
   * @return ACTIVE 사용자이면 true
   */
  @Transactional(readOnly = true)
  public boolean isActiveUser(String userId) {
    return userRepository
        .findById(userId)
        .filter(user -> user.getAccountStatus() == AccountStatus.ACTIVE)
        .isPresent();
  }

  /**
   * 기존 로그인 세션의 만료 시각을 Repository UPDATE로 갱신한다.
   *
   * @param sessionId 잠금 조회된 로그인 세션 ID
   * @param newExpiresAt 새 만료 시각(UTC)
   * @throws BusinessException 갱신할 세션이 존재하지 않는 경우
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void extendExpiration(long sessionId, LocalDateTime newExpiresAt) {
    if (sessionId <= 0 || newExpiresAt == null) {
      throw new BusinessException(AuthErrorCode.INVALID_REFRESH_TOKEN);
    }
    int updated = loginSessionRepository.updateExpiresAt(sessionId, newExpiresAt);
    if (updated != 1) {
      throw new BusinessException(AuthErrorCode.INVALID_REFRESH_TOKEN);
    }
  }

  /**
   * ACTIVE 사용자에게 새로운 로그인 세션을 생성한다.
   *
   * <p>계정 상태 확인과 세션 생성이 끝날 때까지 사용자 행을 잠근다.
   *
   * @param userId 로그인할 사용자 ID
   * @param expiresAt 로그인 세션 만료 시각(UTC)
   * @return 생성된 로그인 세션
   * @throws IllegalArgumentException 전달된 세션 정보가 올바르지 않은 경우
   * @throws BusinessException 사용자가 ACTIVE 상태가 아닌 경우
   */
  @Transactional
  public LoginSession createForActiveUser(String userId, LocalDateTime expiresAt) {
    LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);

    if (userId == null || userId.isBlank() || expiresAt == null || !expiresAt.isAfter(now)) {
      throw new IllegalArgumentException("유효한 로그인 세션 정보가 필요합니다.");
    }

    lockActiveUser(userId, AuthErrorCode.SOCIAL_LOGIN_FORBIDDEN);

    return loginSessionRepository.saveAndFlush(new LoginSession(userId, now, expiresAt));
  }

  /**
   * 사용자 행 잠금 아래 현재 세션을 검증하고 해당 회원의 모든 로그인 세션을 삭제한다.
   *
   * @param userId 탈퇴 사용자 ID
   * @param sessionId 현재 로그인 세션 ID
   * @return Redis 폐기에 필요한 삭제 전 세션 식별자와 만료 시각
   * @throws BusinessException 세션이 유효하지 않거나 삭제 수가 일치하지 않는 경우
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public List<DeletedSession> invalidateAllForWithdrawal(String userId, long sessionId) {
    List<LoginSession> sessions = loginSessionRepository.findAllByUserIdForUpdate(userId);
    LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    if (sessions.stream()
        .noneMatch(
            session -> session.getId() == sessionId && session.getExpiresAt().isAfter(now))) {
      throw new BusinessException(AuthErrorCode.INVALID_ACCESS_TOKEN);
    }
    List<DeletedSession> result =
        sessions.stream()
            .map(session -> new DeletedSession(session.getId(), session.getExpiresAt()))
            .toList();
    if (loginSessionRepository.deleteAllByUserId(userId) != result.size()) {
      throw new BusinessException(CommonErrorCode.CONCURRENT_REQUEST_CONFLICT);
    }
    return result;
  }

  /**
   * DB 커밋 후 Redis 토큰 폐기에 필요한 불변 정보.
   *
   * @param id 삭제된 로그인 세션 ID
   * @param expiresAt 삭제 전 만료 시각(UTC)
   */
  public record DeletedSession(long id, LocalDateTime expiresAt) {}

  /**
   * 현재 유효한 세션의 푸시 등록 버전을 조회한다. FID 자체는 응답하지 않는다.
   *
   * @param userId 인증된 사용자 ID
   * @param sessionId JWT에 포함된 세션 ID
   * @return 마지막 등록 변경의 서버 버전, 변경 이력이 없으면 null
   * @throws BusinessException 세션이 없거나 소유권·만료 조건이 유효하지 않은 경우
   */
  @Transactional(readOnly = true)
  public String getPushRegistrationVersion(String userId, long sessionId) {
    if (userId == null || userId.isBlank() || sessionId <= 0) {
      throw new BusinessException(AuthErrorCode.INVALID_ACCESS_TOKEN);
    }
    LoginSession session =
        loginSessionRepository
            .findById(sessionId)
            .filter(value -> isOwnedUnexpired(value, userId))
            .orElseThrow(() -> new BusinessException(AuthErrorCode.INVALID_ACCESS_TOKEN));
    return Registration.formatVersion(session.getPushRegistrationUpdatedAt());
  }

  /**
   * 사용자와 현재 세션을 순서대로 잠근 후 브라우저 등록을 변경한다. 같은 계정의 더 새로운 로그인 세션만 이전 등록을 넘겨받을 수 있다. 활성 상태인 다른 계정의 연결은
   * 절대 덮어쓰지 않는다.
   *
   * @param userId 인증된 사용자 ID
   * @param sessionId JWT의 로그인 세션 ID
   * @param fid 설치 ID 또는 해제(null)
   * @param expectedVersion 마지막으로 응답받은 서버 버전
   * @return 변경 이후의 서버 버전
   * @throws BusinessException 인증, 입력 형식, 등록 버전, 잠금 경합 또는 설치 소유권 충돌
   */
  @Transactional
  public String updatePushRegistration(
      String userId, long sessionId, String fid, String expectedVersion) {
    if (userId == null || userId.isBlank() || sessionId <= 0) {
      throw new BusinessException(AuthErrorCode.INVALID_ACCESS_TOKEN);
    }
    if ((fid != null && !FID_PATTERN.matcher(fid).matches())
        || !validRegistrationVersion(expectedVersion)) {
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }
    try {
      lockActiveUser(userId, AuthErrorCode.INVALID_ACCESS_TOKEN);
      LoginSession session = requireOwnedSession(userId, sessionId);
      return updateLockedRegistration(session, userId, sessionId, fid, expectedVersion);
    } catch (PessimisticLockingFailureException exception) {
      throw new BusinessException(CommonErrorCode.CONCURRENT_REQUEST_CONFLICT);
    } catch (DataIntegrityViolationException exception) {
      // 동시 등록으로 UNIQUE가 충돌할 수 있다. SQL 오류 원문에 포함된 FID를 전파하지 않는다.
      if (MySqlDuplicateKeyDetector.isDuplicateKey(exception)) {
        throw new BusinessException(CommonErrorCode.RESOURCE_CONFLICT);
      }
      throw new BusinessException(CommonErrorCode.INTERNAL_SERVER_ERROR);
    }
  }

  /**
   * 활성 계정과 유효한 세션에 연결된 설치만 불변 발송 대상으로 반환한다.
   *
   * @param userId 사용자 ID
   * @return 발송 대상 등록 정보
   */
  @Override
  @Transactional(readOnly = true)
  public List<Registration> findActiveRegistrations(String userId) {
    if (!isActiveUser(userId)) {
      return List.of();
    }
    return loginSessionRepository
        .findByUserIdAndExpiresAtAfterAndPushFidIsNotNullOrderByIdAsc(userId, now())
        .stream()
        .map(
            session ->
                new Registration(
                    session.getId(), session.getPushFid(), session.getPushRegistrationUpdatedAt()))
        .toList();
  }

  /**
   * 발송 당시 등록과 현재 세션의 등록이 정확히 일치하는 경우에만 해제한다.
   *
   * @param registration 무효화된 발송 대상의 스냅샷
   */
  @Override
  @Transactional
  public void clearInvalidRegistration(Registration registration) {
    loginSessionRepository.clearMatchingPushRegistration(
        registration.sessionId(),
        registration.fid(),
        registration.updatedAt(),
        nextRegistrationVersion(registration.updatedAt(), now()));
  }

  /**
   * 만료 세션의 푸시 등록을 해제한다. 기존 로그인 세션 정책은 변경하지 않는다.
   *
   * @param limit 최대 해제 건수
   * @return 해제 건수
   * @throws IllegalArgumentException 배치 크기가 유효하지 않은 경우
   */
  @Override
  @Transactional
  public int clearExpiredRegistrations(int limit) {
    if (limit <= 0) {
      throw new IllegalArgumentException("등록 정보 정리 배치 크기가 유효하지 않습니다.");
    }
    return loginSessionRepository.clearExpiredPushRegistrations(now(), limit);
  }

  /**
   * 사용자와 현재 세션의 잠금을 획득한 상태에서 등록 버전 및 설치 소유권을 확인하고 등록을 변경한다.
   *
   * <p>이전 버전의 동일 상태 재요청은 허용하되 최신 등록을 덮어쓰지 않는다. 동일 FID의 갱신은 제한된 간격으로만 허용한다.
   *
   * @param session 잠금과 소유권 검증이 완료된 현재 로그인 세션
   * @param userId 인증된 사용자 ID
   * @param sessionId 현재 로그인 세션 ID
   * @param fid 등록할 설치 ID. 해제 시 null
   * @param expectedVersion 클라이언트가 마지막으로 확인한 등록 버전
   * @return 현재 또는 변경 이후의 서버 등록 버전
   * @throws BusinessException 등록 버전·설치 소유권 충돌 또는 저장 실패 시
   */
  private String updateLockedRegistration(
      LoginSession session, String userId, long sessionId, String fid, String expectedVersion) {
    LocalDateTime previous = session.getPushRegistrationUpdatedAt();
    String currentVersion = Registration.formatVersion(previous);
    boolean same = Objects.equals(fid, session.getPushFid());
    if (!Objects.equals(expectedVersion, currentVersion)) {
      // 응답 유실 뒤 같은 상태로 재전송해도 최신 등록은 변경하지 않는다.
      if (same) {
        return currentVersion;
      }
      throw new BusinessException(CommonErrorCode.CONCURRENT_REQUEST_CONFLICT);
    }

    LocalDateTime now = now();
    if (same
        && (fid == null
            || (previous != null
                && now.isBefore(previous.plusSeconds(REGISTRATION_REFRESH_INTERVAL_SECONDS))))) {
      return currentVersion;
    }

    // 실제 등록·교체·해제는 최신 버전이 일치하면 즉시 처리한다.
    // 동일 FID 재확인만 제한하여 무의미한 쓰기를 줄인다.
    if (fid != null && !same) {
      LoginSession linked = loginSessionRepository.findByPushFid(fid).orElse(null);
      if (linked != null
          && linked.getId() != sessionId
          && loginSessionRepository.releaseTransferableRegistration(
                  linked.getId(),
                  fid,
                  linked.getPushRegistrationUpdatedAt(),
                  nextRegistrationVersion(linked.getPushRegistrationUpdatedAt(), now),
                  userId,
                  sessionId,
                  now)
              != 1) {
        throw new BusinessException(CommonErrorCode.RESOURCE_CONFLICT);
      }
    }

    LocalDateTime nextVersion = nextRegistrationVersion(previous, now);
    if (loginSessionRepository.updatePushRegistration(sessionId, fid, nextVersion) != 1) {
      throw new BusinessException(CommonErrorCode.INTERNAL_SERVER_ERROR);
    }
    return Registration.formatVersion(nextVersion);
  }

  /**
   * 사용자 행을 쓰기 잠금으로 조회하여 활성 회원인지 확인한다. 로그인 세션 변경과 탈퇴의 경합을 제어한다.
   *
   * @param userId 사용자 ID
   * @param errorCode 회원이 없거나 활성 상태가 아닐 때 반환할 오류 코드
   * @throws BusinessException 회원이 없거나 활성 상태가 아닌 경우
   */
  private void lockActiveUser(String userId, ErrorCode errorCode) {
    User user =
        userRepository
            .findByIdForUpdate(userId)
            .orElseThrow(() -> new BusinessException(errorCode));
    if (user.getAccountStatus() != AccountStatus.ACTIVE) {
      throw new BusinessException(errorCode);
    }
  }

  /**
   * 로그인 세션의 소유권과 만료 여부를 확인한다. 만료 시각과 현재 시각이 같으면 유효하지 않다.
   *
   * @param session 검증할 로그인 세션
   * @param userId 기대하는 세션 소유자 ID
   * @return 해당 사용자의 만료되지 않은 세션이면 true
   */
  private boolean isOwnedUnexpired(LoginSession session, String userId) {
    return userId.equals(session.getUserId())
        && session.getExpiresAt().isAfter(LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
  }

  /**
   * DB의 마이크로초 정밀도와 일치하도록 현재 시각을 절삭한다.
   *
   * @return 마이크로초 단위의 UTC 기준 시각
   */
  private LocalDateTime now() {
    return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
  }

  /**
   * 동일 시각 또는 서버 시간 역전에도 등록 버전이 이전 값보다 증가하도록 보장한다.
   *
   * @param previous 이전 등록 변경 시각. 최초 변경 시 null
   * @param now 현재 UTC 시각
   * @return 이전 값보다 증가한 마이크로초 단위 등록 시각
   */
  private static LocalDateTime nextRegistrationVersion(LocalDateTime previous, LocalDateTime now) {
    return previous != null && !now.isAfter(previous) ? previous.plusNanos(1000L) : now;
  }

  /**
   * 등록 버전이 서버에서 사용하는 UTC 문자열 및 마이크로초 정밀도와 일치하는지 검증한다.
   *
   * @param version 클라이언트가 전달한 등록 버전. 최초 등록 등은 null
   * @return null 또는 서버 형식과 정확히 일치하는 버전이면 true
   */
  private static boolean validRegistrationVersion(String version) {
    if (version == null) {
      return true;
    }
    if (version.length() > 40 || !version.endsWith("Z")) {
      return false;
    }
    try {
      LocalDateTime parsed = OffsetDateTime.parse(version).toLocalDateTime();
      return parsed.getNano() % 1000 == 0 && version.equals(Registration.formatVersion(parsed));
    } catch (DateTimeParseException exception) {
      return false;
    }
  }
}
