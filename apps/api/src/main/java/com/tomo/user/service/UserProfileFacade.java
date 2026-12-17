package com.tomo.user.service;

import com.tomo.common.exception.BusinessException;
import com.tomo.common.exception.CommonErrorCode;
import com.tomo.notification.service.NotificationSettingsAccessService;
import com.tomo.notification.service.NotificationSettingsAccessService.Settings;
import com.tomo.user.service.model.SocialIdentityDetails;
import com.tomo.user.service.model.UserProfileDetails;
import com.tomo.user.service.model.UserProfileResult;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 사용자 계정·프로필 조회 및 프로필 수정 흐름을 조정한다. */
@Service
public class UserProfileFacade {
  private static final Logger LOG = LoggerFactory.getLogger(UserProfileFacade.class);

  private final UserProfileQueryService userProfileQueryService;
  private final SocialIdentityQueryService socialIdentityQueryService;
  private final UserCommandService userCommandService;
  private final ProfileImageService profileImageService;
  private final NotificationSettingsAccessService notificationSettingsAccessService;

  /**
   * 프로필 조회·수정 및 외부 이미지 처리에 필요한 서비스를 주입받는다.
   *
   * @param userProfileQueryService 사용자 프로필 조회 서비스
   * @param socialIdentityQueryService 소셜 계정 조회 서비스
   * @param userCommandService 회원 프로필 변경 서비스
   * @param profileImageService 프로필 이미지 검증·업로드 서비스
   * @param notificationSettingsAccessService 수신 설정 조회 계약
   */
  @SuppressFBWarnings(value = "EI_EXPOSE_REP2", justification = "Spring이 관리하는 빈을 공유 의존성으로 주입받는다.")
  public UserProfileFacade(
      UserProfileQueryService userProfileQueryService,
      SocialIdentityQueryService socialIdentityQueryService,
      UserCommandService userCommandService,
      ProfileImageService profileImageService,
      NotificationSettingsAccessService notificationSettingsAccessService) {
    this.userProfileQueryService = userProfileQueryService;
    this.socialIdentityQueryService = socialIdentityQueryService;
    this.userCommandService = userCommandService;
    this.profileImageService = profileImageService;
    this.notificationSettingsAccessService = notificationSettingsAccessService;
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

    Settings settings = notificationSettingsAccessService.getSettings(userId);

    return new UserProfileResult(
        profile.nickname(),
        profile.profileImageUrl(),
        social.email(),
        social.provider(),
        settings.notificationEnabled(),
        settings.pushEnabled());
  }

  /**
   * 인증된 사용자의 프로필에서 요청된 항목만 변경한다.
   *
   * <p>닉네임과 이미지는 독립적으로 수정할 수 있으며, 이미지 업로드와 기본 이미지 복원을 동시에 요청할 수 없다.
   *
   * <p>외부 이미지 업로드는 DB 트랜잭션 밖에서 수행한다. DB 저장에 실패하면 신규 업로드 이미지의 보상 삭제를 시도하고, 저장에 성공하면 기존 이미지의 참조 여부를
   * 확인하여 정리한다.
   *
   * @param userId 인증된 사용자 ID
   * @param nickname 변경할 닉네임 원문. null이면 기존 값 유지
   * @param resetImage 기본 이미지 복원 여부
   * @param file 선택 프로필 이미지 파일
   * @throws BusinessException 요청값, 회원 상태, 닉네임 또는 이미지가 유효하지 않은 경우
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
      if (exception instanceof PessimisticLockingFailureException) {
        throw new BusinessException(CommonErrorCode.CONCURRENT_REQUEST_CONFLICT);
      }
      throw exception;
    }
    userCommandService.deleteUnreferencedImage(previousPublicId);
    LOG.info("프로필 수정 완료");
  }
}
