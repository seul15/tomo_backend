package com.tomo.user.service;

import com.tomo.common.auth.exception.AuthErrorCode;
import com.tomo.common.exception.BusinessException;
import com.tomo.common.exception.CommonErrorCode;
import com.tomo.user.client.SocialProviderClient.Identity;
import com.tomo.user.entity.AccountStatus;
import com.tomo.user.entity.SocialIdentity;
import com.tomo.user.entity.SocialProvider;
import com.tomo.user.entity.User;
import com.tomo.user.exception.MySqlDuplicateKeyDetector;
import com.tomo.user.repository.SocialIdentityRepository;
import com.tomo.user.repository.UserRepository;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 소셜 고유 ID 기준으로 기존 계정을 찾거나 신규 가입 대기 계정을 생성한다. */
@Service
public class SocialAccountService {
  private final UserRepository userRepository;
  private final SocialIdentityRepository socialIdentityRepository;

  /**
   * 회원 및 소셜 연결 저장소를 주입한다.
   *
   * @param userRepository 회원 저장소
   * @param socialIdentityRepository 소셜 연결 저장소
   */
  @SuppressFBWarnings(value = "EI_EXPOSE_REP2", justification = "Spring이 관리하는 빈을 공유 의존성으로 주입받는다.")
  public SocialAccountService(
      UserRepository userRepository, SocialIdentityRepository socialIdentityRepository) {
    this.userRepository = userRepository;
    this.socialIdentityRepository = socialIdentityRepository;
  }

  /**
   * 소셜 계정을 조회하고, 처음 로그인한 경우 PENDING 계정을 생성한다.
   *
   * <p>사용자 행 잠금 아래 제공자가 검증한 표시용 이메일을 동기화한다. 이메일 미제공 시 기존 값을 유지하며, 제공자가 사용 불가를 명시하거나 제공된 검증 이메일이 저장
   * 조건을 충족하지 못하면 삭제한다. DELETE 회원의 연결을 교체할 때는 최신 연결 정보를 재확인한다.
   *
   * @param provider Google 또는 Kakao
   * @param profile 제공자가 검증한 사용자 식별 정보와 선택 이메일
   * @return 로그인할 회원 상태와 프로필
   * @throws BusinessException 로그인 금지, 식별값 오류 또는 동시 연결 충돌
   */
  @Transactional
  public Account findOrCreate(SocialProvider provider, Identity profile) {
    String subject = profile == null ? null : profile.providerSubject();
    if (provider == null || subject == null || subject.isBlank() || subject.length() > 255) {
      throw new BusinessException(CommonErrorCode.INTERNAL_SERVER_ERROR);
    }

    SocialIdentity identity =
        socialIdentityRepository.findByProviderAndProviderSubject(provider, subject).orElse(null);

    if (identity != null) {
      User user =
          userRepository
              .findByIdForUpdate(identity.getUserId())
              .orElseThrow(() -> new BusinessException(CommonErrorCode.INTERNAL_SERVER_ERROR));

      if (user.getAccountStatus() == AccountStatus.BAN) {
        throw new BusinessException(AuthErrorCode.SOCIAL_LOGIN_FORBIDDEN);
      }

      if (user.getAccountStatus() == AccountStatus.PENDING
          || user.getAccountStatus() == AccountStatus.ACTIVE) {
        if (profile.email() != null || profile.clearEmail()) {
          socialIdentityRepository.updateEmail(user.getId(), profile.email());
        }
        return new Account(
            user.getId(),
            user.getAccountStatus(),
            user.getNickname(),
            user.getProfileImage(),
            user.getProfileImagePublicId());
      }

      // DELETE 회원의 이전 소셜 연결이 여전히 존재하는지 확인한다.
      SocialIdentity latestIdentity =
          socialIdentityRepository
              .findByProviderAndProviderSubjectForUpdate(provider, subject)
              .orElseThrow(
                  () -> new BusinessException(CommonErrorCode.CONCURRENT_REQUEST_CONFLICT));

      if (identity.getId() == null || !identity.getId().equals(latestIdentity.getId())) {
        throw new BusinessException(CommonErrorCode.CONCURRENT_REQUEST_CONFLICT);
      }

      socialIdentityRepository.delete(latestIdentity);
      socialIdentityRepository.flush();
    }

    User pending = userRepository.saveAndFlush(new User(LocalDateTime.now(ZoneOffset.UTC)));

    try {
      socialIdentityRepository.saveAndFlush(
          new SocialIdentity(pending.getId(), provider, subject, profile.email()));
    } catch (DataIntegrityViolationException exception) {
      if (MySqlDuplicateKeyDetector.isDuplicateKey(exception)) {
        throw new BusinessException(CommonErrorCode.CONCURRENT_REQUEST_CONFLICT);
      }
      throw exception;
    }

    return new Account(pending.getId(), AccountStatus.PENDING, null, null, null);
  }

  /**
   * 가입 상태와 현재 프로필을 담는 내부 업무 결과.
   *
   * @param userId 회원 ID
   * @param status 가입 상태
   * @param nickname 가입 완료 닉네임
   * @param profileImagePublicId 저장소 파일 식별자
   * @param profileImageUrl 프로필 이미지 URL
   */
  public record Account(
      String userId,
      AccountStatus status,
      String nickname,
      String profileImageUrl,
      String profileImagePublicId) {}

  /**
   * 탈퇴 회원의 소셜 연결을 제거한다.
   *
   * @param userId 탈퇴 사용자 ID
   * @throws BusinessException 소셜 연결이 이미 변경된 경우
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void removeForWithdrawal(String userId) {
    if (socialIdentityRepository.deleteAllByUserId(userId) != 1) {
      throw new BusinessException(CommonErrorCode.CONCURRENT_REQUEST_CONFLICT);
    }
  }
}
