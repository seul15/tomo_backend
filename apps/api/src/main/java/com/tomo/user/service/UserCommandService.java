package com.tomo.user.service;

import com.tomo.common.auth.exception.AuthErrorCode;
import com.tomo.common.exception.BusinessException;
import com.tomo.common.exception.CommonErrorCode;
import com.tomo.user.entity.AccountStatus;
import com.tomo.user.entity.SocialIdentity;
import com.tomo.user.entity.SocialProvider;
import com.tomo.user.entity.User;
import com.tomo.user.exception.UserErrorCode;
import com.tomo.user.repository.SocialIdentityRepository;
import com.tomo.user.repository.UserAgreementRepository;
import com.tomo.user.repository.UserRepository;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 회원의 프로필 변경, 탈퇴 상태 전환 및 연관 동의 이력을 처리한다. */
@Service
public class UserCommandService {
  private static final Logger LOG = LoggerFactory.getLogger(UserCommandService.class);
  private static final int MYSQL_DUPLICATE_KEY_ERROR_CODE = 1062;
  private final UserRepository userRepository;
  private final SocialIdentityRepository socialIdentityRepository;
  private final UserAgreementRepository userAgreementRepository;
  private final NicknameService nicknameService;
  private final ProfileImageService profileImageService;
  private final Clock clock;

  /**
   * 기존 회원 저장소와 닉네임·이미지 서비스를 주입받는다.
   *
   * @param userRepository 회원 저장소
   * @param socialIdentityRepository 소셜 연결 저장소
   * @param userAgreementRepository 약관 동의 이력 저장소
   * @param nicknameService 공통 닉네임 정책 서비스
   * @param profileImageService 기존 이미지 처리 서비스
   * @param clock UTC 기준 시계
   */
  @SuppressFBWarnings(value = "EI_EXPOSE_REP2", justification = "Spring이 관리하는 빈을 공유 의존성으로 주입받는다.")
  public UserCommandService(
      UserRepository userRepository,
      SocialIdentityRepository socialIdentityRepository,
      UserAgreementRepository userAgreementRepository,
      NicknameService nicknameService,
      ProfileImageService profileImageService,
      Clock clock) {
    this.userRepository = userRepository;
    this.socialIdentityRepository = socialIdentityRepository;
    this.userAgreementRepository = userAgreementRepository;
    this.nicknameService = nicknameService;
    this.profileImageService = profileImageService;
    this.clock = clock;
  }

  /**
   * 외부 이미지 업로드 전 회원 상태와 닉네임 형식·중복 여부를 확인한다.
   *
   * <p>불필요한 업로드를 줄이기 위한 사전 검사이며, 실제 저장 시 사용자 행 잠금 아래 다시 검증한다.
   *
   * @param userId 인증된 사용자 ID
   * @param nickname 변경할 닉네임 원문 또는 null
   * @throws BusinessException 프로필 수정 또는 닉네임 사용이 허용되지 않는 경우
   */
  @Transactional(readOnly = true)
  public void ensureProfileEditable(String userId, String nickname) {
    User user =
        userRepository
            .findById(userId)
            .orElseThrow(() -> new BusinessException(AuthErrorCode.INVALID_ACCESS_TOKEN));
    requireProfileEditable(user);
    resolveAvailableNickname(user, userId, nickname);
  }

  /**
   * 잠금 조회한 최신 프로필에서 요청된 항목만 변경한다.
   *
   * @param userId 인증된 사용자 ID
   * @param nickname 변경할 닉네임 원문. null이면 유지
   * @param image 업로드 또는 기본 이미지 정보. null이면 유지
   * @return 교체된 이전 이미지의 public ID 또는 null
   * @throws BusinessException 프로필 변경이 허용되지 않거나 닉네임이 충돌한 경우
   */
  @Transactional
  public String updateProfile(
      String userId, String nickname, ProfileImageService.StoredImage image) {
    User user =
        userRepository
            .findByIdForUpdate(userId)
            .orElseThrow(() -> new BusinessException(AuthErrorCode.INVALID_ACCESS_TOKEN));
    requireProfileEditable(user);

    String nextNickname = resolveAvailableNickname(user, userId, nickname);

    String previousPublicId = user.getProfileImagePublicId();
    String nextUrl = image == null ? user.getProfileImage() : image.url();
    String nextPublicId = image == null ? previousPublicId : image.publicId();
    if (Objects.equals(nextNickname, user.getNickname())
        && Objects.equals(nextUrl, user.getProfileImage())
        && Objects.equals(nextPublicId, previousPublicId)) {
      return null;
    }
    try {
      if (userRepository.updateActiveProfile(
              userId,
              nextNickname,
              nextUrl,
              nextPublicId,
              LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC))
          != 1) {
        throw new BusinessException(CommonErrorCode.RESOURCE_CONFLICT);
      }
    } catch (DataIntegrityViolationException exception) {
      if (isDuplicateKey(exception)) {
        throw new BusinessException(CommonErrorCode.RESOURCE_CONFLICT);
      }
      throw exception;
    }
    return Objects.equals(previousPublicId, nextPublicId) ? null : previousPublicId;
  }

  /**
   * OAuth 외부 호출 전 현재 회원의 탈퇴 가능 상태와 소셜 계정을 확인한다.
   *
   * @param userId 인증된 사용자 ID
   * @return 현재 연결된 소셜 제공자 및 고유 ID
   * @throws BusinessException 탈퇴 가능 상태가 아니거나 소셜 연결이 없는 경우
   */
  @Transactional(readOnly = true)
  public WithdrawalIdentity getWithdrawalIdentity(String userId) {
    User user =
        userRepository
            .findById(userId)
            .orElseThrow(() -> new BusinessException(AuthErrorCode.INVALID_ACCESS_TOKEN));
    requireWithdrawable(user);
    return identityOf(userId);
  }

  /**
   * 동일 탈퇴 트랜잭션에서 회원 행을 잠그고 소셜 계정을 재검증한다.
   *
   * @param userId 인증된 사용자 ID
   * @param expected OAuth 본인 확인을 완료한 소셜 계정
   * @return 탈퇴 전 업로드 이미지 public ID 또는 null
   * @throws BusinessException 상태 또는 소셜 연결이 변경된 경우
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public String prepareWithdrawal(String userId, WithdrawalIdentity expected) {
    User user =
        userRepository
            .findByIdForUpdate(userId)
            .orElseThrow(() -> new BusinessException(AuthErrorCode.INVALID_ACCESS_TOKEN));
    requireWithdrawable(user);
    if (!identityOf(userId).equals(expected)) {
      throw new BusinessException(UserErrorCode.ACCOUNT_DELETION_FORBIDDEN);
    }
    return user.getProfileImagePublicId();
  }

  /**
   * 별도 보관 근거가 없는 동의 이력을 삭제하고 회원 행의 개인정보를 초기화한다.
   *
   * @param userId 잠금을 확보한 탈퇴 사용자 ID
   * @throws BusinessException 회원 상태 전환에 실패한 경우
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void completeWithdrawal(String userId) {
    userAgreementRepository.deleteAllByUserId(userId);
    if (userRepository.withdrawActiveUser(
            userId, LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC))
        != 1) {
      throw new BusinessException(CommonErrorCode.CONCURRENT_REQUEST_CONFLICT);
    }
  }

  /**
   * DB 커밋 또는 롤백 후 참조되지 않는 업로드 이미지만 정리한다.
   *
   * <p>외부 삭제 실패는 기존 정기 이미지 정리 대상으로 남긴다. 기본 이미지의 public ID는 null이다.
   *
   * @param publicId 정리할 업로드 이미지 식별자
   */
  public void deleteUnreferencedImage(String publicId) {
    if (publicId == null) {
      return;
    }
    try {
      if (!userRepository.existsByProfileImagePublicIdAndAccountStatusNot(
          publicId, AccountStatus.DELETE)) {
        profileImageService.deleteQuietly(publicId);
      }
    } catch (RuntimeException exception) {
      LOG.warn("미연결 프로필 이미지 정리 실패. 기존 정기 정리 대상으로 유지");
    }
  }

  private String resolveAvailableNickname(User user, String userId, String requested) {
    String nickname = resolveNickname(user, requested);
    if (!Objects.equals(nickname, user.getNickname())
        && !nicknameService.isAvailable(nickname, userId)) {
      throw new BusinessException(CommonErrorCode.RESOURCE_CONFLICT);
    }
    return nickname;
  }

  private String resolveNickname(User user, String requested) {
    if (requested == null || requested.equals(user.getNickname())) {
      return user.getNickname();
    }
    try {
      return nicknameService.validate(requested);
    } catch (BusinessException exception) {
      if (exception.getErrorCode() == UserErrorCode.INVALID_NICKNAME) {
        throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
      }
      throw exception;
    }
  }

  private WithdrawalIdentity identityOf(String userId) {
    SocialIdentity identity =
        socialIdentityRepository
            .findByUserId(userId)
            .orElseThrow(() -> new BusinessException(CommonErrorCode.INTERNAL_SERVER_ERROR));
    return new WithdrawalIdentity(identity.getProvider(), identity.getProviderSubject());
  }

  private static void requireProfileEditable(User user) {
    if (user.getAccountStatus() != AccountStatus.ACTIVE) {
      throw new BusinessException(UserErrorCode.PROFILE_UPDATE_FORBIDDEN);
    }
  }

  private static void requireWithdrawable(User user) {
    if (user.getAccountStatus() == AccountStatus.DELETE) {
      throw new BusinessException(UserErrorCode.ACCOUNT_ALREADY_WITHDRAWN);
    }
    if (user.getAccountStatus() != AccountStatus.ACTIVE) {
      throw new BusinessException(UserErrorCode.ACCOUNT_DELETION_FORBIDDEN);
    }
  }

  private static boolean isDuplicateKey(Throwable exception) {
    Throwable cause = exception;
    while (cause != null) {
      if (cause instanceof SQLException sql
          && sql.getErrorCode() == MYSQL_DUPLICATE_KEY_ERROR_CODE) {
        return true;
      }
      cause = cause.getCause();
    }
    return false;
  }

  /**
   * 현재 회원과 OAuth 인증 결과를 비교하기 위한 소셜 계정 정보.
   *
   * @param provider DB의 소셜 제공자
   * @param subject 제공자 고유 사용자 ID
   */
  public record WithdrawalIdentity(SocialProvider provider, String subject) {}
}
