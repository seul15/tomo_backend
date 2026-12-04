package com.tomo.user.service;

import com.tomo.common.exception.BusinessException;
import com.tomo.common.exception.CommonErrorCode;
import com.tomo.user.service.model.SocialIdentityDetails;
import com.tomo.user.service.model.UserProfileDetails;
import com.tomo.user.service.model.UserProfileResult;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 사용자 정보와 소셜 계정 정보를 조합하여 프로필 조회 기능을 제공한다. */
@Service
public class UserProfileFacade {
  private static final Logger LOG = LoggerFactory.getLogger(UserProfileFacade.class);

  private final UserProfileQueryService userProfileQueryService;
  private final SocialIdentityQueryService socialIdentityQueryService;
  private final UserCommandService userCommandService;
  private final ProfileImageService profileImageService;

  /**
   * 프로필 조회 서비스를 주입받는다.
   *
   * @param userProfileQueryService 사용자 프로필 조회 서비스
   * @param socialIdentityQueryService 소셜 계정 조회 서비스
   * @param userCommandService 프로필 변경 트랜잭션
   * @param profileImageService 기존 프로필 이미지 서비스
   */
  @SuppressFBWarnings(value = "EI_EXPOSE_REP2", justification = "Spring이 관리하는 빈을 공유 의존성으로 주입받는다.")
  public UserProfileFacade(
      UserProfileQueryService userProfileQueryService,
      SocialIdentityQueryService socialIdentityQueryService,
      UserCommandService userCommandService,
      ProfileImageService profileImageService) {
    this.userProfileQueryService = userProfileQueryService;
    this.socialIdentityQueryService = socialIdentityQueryService;
    this.userCommandService = userCommandService;
    this.profileImageService = profileImageService;
  }

  /**
   * 인증된 사용자의 전체 프로필 정보를 조회한다.
   *
   * @param userId 인증된 사용자 ID
   * @return 전체 프로필 조회 결과
   */
  @Transactional(readOnly = true)
  public UserProfileResult getMyProfile(String userId) {
    UserProfileDetails profile = userProfileQueryService.getActiveUserProfile(userId);

    SocialIdentityDetails social = socialIdentityQueryService.getProfileDetailsByUserId(userId);

    return new UserProfileResult(
        profile.nickname(), profile.profileImageUrl(), social.email(), social.provider());
  }

  /**
   * 전달된 프로필 항목만 변경한다. 외부 이미지 호출은 DB 트랜잭션 밖에서 실행한다.
   *
   * @param userId 인증된 사용자 ID
   * @param nickname 닉네임 원문 또는 null
   * @param resetImage 기본 이미지 복원 여부
   * @param file 선택 이미지 파일
   * @throws BusinessException 요청 또는 프로필 변경이 유효하지 않은 경우
   */
  public void updateProfile(
      String userId, String nickname, boolean resetImage, ProfileImageService.UploadFile file) {
    if ((nickname == null && file == null && !resetImage) || (file != null && resetImage)) {
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }
    userCommandService.ensureProfileEditable(userId, nickname);
    ProfileImageService.StoredImage image =
        file != null || resetImage ? profileImageService.uploadOrDefault(file) : null;
    String previousPublicId;
    try {
      previousPublicId = userCommandService.updateProfile(userId, nickname, image);
    } catch (RuntimeException exception) {
      if (image != null) {
        userCommandService.deleteUnreferencedImage(image.publicId());
      }
      throw exception;
    }
    userCommandService.deleteUnreferencedImage(previousPublicId);
    LOG.info("프로필 수정 완료");
  }
}
