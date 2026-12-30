package com.tomo.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.tomo.common.exception.BusinessException;
import com.tomo.common.exception.CommonErrorCode;
import com.tomo.notification.service.NotificationSettingsAccessService;
import com.tomo.notification.service.NotificationSettingsAccessService.Settings;
import com.tomo.user.entity.SocialProvider;
import com.tomo.user.exception.ProfileImageErrorCode;
import com.tomo.user.exception.UserErrorCode;
import com.tomo.user.service.model.SocialIdentityDetails;
import com.tomo.user.service.model.UserProfileDetails;
import com.tomo.user.service.model.UserProfileResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class UserProfileFacadeTest {
  private static final String USER_ID = "user-id";
  private static final String IMAGE_URL = "https://cdn.example.com/profile/user01.png";

  @Mock private UserProfileQueryService userProfileQueryService;
  @Mock private SocialIdentityQueryService socialIdentityQueryService;
  @Mock private UserCommandService userCommandService;
  @Mock private ProfileImageService profileImageService;
  @Mock private NotificationSettingsAccessService notificationSettingsAccessService;

  private UserProfileFacade facade;

  @BeforeEach
  void setUp() {
    facade =
        new UserProfileFacade(
            new UserProfileReadService(
                userProfileQueryService,
                socialIdentityQueryService,
                notificationSettingsAccessService),
            userCommandService,
            profileImageService);
  }

  @Test
  @DisplayName("회원 정보와 소셜 계정 정보를 조합하여 전체 프로필을 반환한다")
  void returnsOwnProfile() {
    // given
    when(userProfileQueryService.getActiveUserProfile(USER_ID))
        .thenReturn(new UserProfileDetails("집중토모", IMAGE_URL, "key"));

    when(socialIdentityQueryService.getProfileDetailsByUserId(USER_ID))
        .thenReturn(new SocialIdentityDetails("test@google.com", SocialProvider.GOOGLE));
    when(notificationSettingsAccessService.getSettings(USER_ID))
        .thenReturn(new Settings(true, true));

    when(profileImageService.displayUrl(IMAGE_URL, "key")).thenReturn(IMAGE_URL);
    // when
    UserProfileResult result = facade.getMyProfile(USER_ID);

    // then
    assertThat(result)
        .isEqualTo(
            new UserProfileResult(
                "집중토모", IMAGE_URL, "test@google.com", SocialProvider.GOOGLE, true, true));

    verify(userProfileQueryService).getActiveUserProfile(USER_ID);
    verify(socialIdentityQueryService).getProfileDetailsByUserId(USER_ID);
  }

  @Test
  @DisplayName("소셜 계정 이메일이 없어도 전체 프로필을 반환한다")
  void returnsProfileWithoutEmail() {
    // given
    when(userProfileQueryService.getActiveUserProfile(USER_ID))
        .thenReturn(new UserProfileDetails("집중토모", IMAGE_URL, "key"));

    when(socialIdentityQueryService.getProfileDetailsByUserId(USER_ID))
        .thenReturn(new SocialIdentityDetails(null, SocialProvider.KAKAO));
    when(notificationSettingsAccessService.getSettings(USER_ID))
        .thenReturn(new Settings(false, false));

    when(profileImageService.displayUrl(IMAGE_URL, "key")).thenReturn(IMAGE_URL);
    // when
    UserProfileResult result = facade.getMyProfile(USER_ID);

    // then
    assertThat(result.nickname()).isEqualTo("집중토모");
    assertThat(result.profileImageUrl()).isEqualTo(IMAGE_URL);
    assertThat(result.email()).isNull();
    assertThat(result.provider()).isEqualTo(SocialProvider.KAKAO);
  }

  @Test
  @DisplayName("회원이 존재하지 않으면 소셜 계정을 조회하지 않는다")
  void rejectsMissingUser() {
    // given
    when(userProfileQueryService.getActiveUserProfile(USER_ID))
        .thenThrow(new BusinessException(CommonErrorCode.RESOURCE_NOT_FOUND));

    // when
    Throwable thrown = catchThrowable(() -> facade.getMyProfile(USER_ID));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(CommonErrorCode.RESOURCE_NOT_FOUND));

    verifyNoInteractions(socialIdentityQueryService);
  }

  @Test
  @DisplayName("활성 상태가 아닌 회원은 소셜 계정을 조회하지 않는다")
  void rejectsInactiveUser() {
    // given
    when(userProfileQueryService.getActiveUserProfile(USER_ID))
        .thenThrow(new BusinessException(UserErrorCode.PROFILE_VIEW_FORBIDDEN));

    // when
    Throwable thrown = catchThrowable(() -> facade.getMyProfile(USER_ID));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(UserErrorCode.PROFILE_VIEW_FORBIDDEN));

    verifyNoInteractions(socialIdentityQueryService);
  }

  @Test
  @DisplayName("소셜 계정 연결 정보가 없으면 RESOURCE_NOT_FOUND를 반환한다")
  void rejectsMissingSocialIdentity() {
    // given
    when(userProfileQueryService.getActiveUserProfile(USER_ID))
        .thenReturn(new UserProfileDetails("집중토모", IMAGE_URL, "key"));

    when(socialIdentityQueryService.getProfileDetailsByUserId(USER_ID))
        .thenThrow(new BusinessException(CommonErrorCode.RESOURCE_NOT_FOUND));

    // when
    Throwable thrown = catchThrowable(() -> facade.getMyProfile(USER_ID));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(CommonErrorCode.RESOURCE_NOT_FOUND));

    verify(userProfileQueryService).getActiveUserProfile(USER_ID);
  }

  @Test
  @DisplayName("닉네임만 수정하면 기존 이미지를 유지하고 이미지 업로드를 호출하지 않는다")
  void updatesNicknameWithoutImageUpload() {
    // given
    String nickname = "새로운토모";

    // when
    facade.updateProfile(USER_ID, nickname, false, null);

    // then
    verify(userCommandService).ensureProfileEditable(USER_ID, nickname);
    verify(userCommandService).updateProfile(USER_ID, nickname, null);
    verifyNoInteractions(profileImageService);
  }

  @Test
  @DisplayName("이미지만 수정하면 기존 닉네임을 유지하고 교체된 이미지의 정리를 요청한다")
  void updatesImageWithoutNicknameChange() {
    // given
    ProfileImageService.UploadFile file =
        new ProfileImageService.UploadFile("profile.png", "image/png", new byte[] {1, 2, 3});
    ProfileImageService.StoredImage image =
        new ProfileImageService.StoredImage(IMAGE_URL, "new-image");
    when(profileImageService.uploadOrDefault(file)).thenReturn(image);
    when(userCommandService.updateProfile(USER_ID, null, image)).thenReturn("old-image");

    // when
    facade.updateProfile(USER_ID, null, false, file);

    // then
    InOrder order = inOrder(userCommandService, profileImageService);
    order.verify(userCommandService).ensureProfileEditable(USER_ID, null);
    order.verify(profileImageService).uploadOrDefault(file);
    order.verify(userCommandService).updateProfile(USER_ID, null, image);
    order.verify(userCommandService).deleteUnreferencedImage("old-image");
  }

  @Test
  @DisplayName("기본 이미지 복원 시 기존 기본 이미지 정보를 사용하고 교체된 업로드 이미지를 정리한다")
  void restoresDefaultProfileImage() {
    // given
    ProfileImageService.StoredImage defaultImage =
        new ProfileImageService.StoredImage("https://cdn.example.com/profile/default.png", null);
    when(profileImageService.uploadOrDefault(null)).thenReturn(defaultImage);
    when(userCommandService.updateProfile(USER_ID, null, defaultImage)).thenReturn("old-image");

    // when
    facade.updateProfile(USER_ID, null, true, null);

    // then
    InOrder order = inOrder(userCommandService, profileImageService);
    order.verify(userCommandService).ensureProfileEditable(USER_ID, null);
    order.verify(profileImageService).uploadOrDefault(null);
    order.verify(userCommandService).updateProfile(USER_ID, null, defaultImage);
    order.verify(userCommandService).deleteUnreferencedImage("old-image");
  }

  @Test
  @DisplayName("이미지 업로드와 기본 이미지 복원을 동시에 요청하면 INVALID_REQUEST를 반환한다")
  void rejectsConflictingImageOperations() {
    // given
    ProfileImageService.UploadFile file =
        new ProfileImageService.UploadFile("profile.png", "image/png", new byte[] {1, 2, 3});

    // when
    Throwable thrown = catchThrowable(() -> facade.updateProfile(USER_ID, null, true, file));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_REQUEST));
    verifyNoInteractions(userCommandService, profileImageService);
  }

  @Test
  @DisplayName("변경할 프로필 항목이 없으면 INVALID_REQUEST를 반환한다")
  void rejectsEmptyProfileUpdate() {
    // when
    Throwable thrown = catchThrowable(() -> facade.updateProfile(USER_ID, null, false, null));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_REQUEST));
    verifyNoInteractions(userCommandService, profileImageService);
  }

  @Test
  @DisplayName("이미지 업로드에 실패하면 기존 프로필을 변경하지 않는다")
  void skipsDatabaseUpdateWhenImageUploadFails() {
    // given
    ProfileImageService.UploadFile file =
        new ProfileImageService.UploadFile("profile.png", "image/png", new byte[] {1, 2, 3});
    when(profileImageService.uploadOrDefault(file))
        .thenThrow(new BusinessException(ProfileImageErrorCode.IMAGE_UPLOAD_FAILED));

    // when
    Throwable thrown = catchThrowable(() -> facade.updateProfile(USER_ID, null, false, file));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(ProfileImageErrorCode.IMAGE_UPLOAD_FAILED));
    verify(userCommandService).ensureProfileEditable(USER_ID, null);
    verify(userCommandService, never()).updateProfile(anyString(), any(), any());
    verify(userCommandService, never()).deleteUnreferencedImage(any());
  }

  @Test
  @DisplayName("이미지 업로드 후 DB 저장에 실패하면 신규 이미지의 보상 삭제를 수행한다")
  void cleansUploadedImageWhenUpdateFails() {
    // given
    ProfileImageService.UploadFile file =
        new ProfileImageService.UploadFile("profile.png", "image/png", new byte[] {1, 2, 3});
    ProfileImageService.StoredImage image =
        new ProfileImageService.StoredImage(IMAGE_URL, "new-image");
    when(profileImageService.uploadOrDefault(file)).thenReturn(image);
    when(userCommandService.updateProfile(USER_ID, null, image))
        .thenThrow(new BusinessException(CommonErrorCode.INTERNAL_SERVER_ERROR));

    // when
    Throwable thrown = catchThrowable(() -> facade.updateProfile(USER_ID, null, false, file));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(CommonErrorCode.INTERNAL_SERVER_ERROR));
    InOrder order = inOrder(userCommandService, profileImageService);
    order.verify(userCommandService).ensureProfileEditable(USER_ID, null);
    order.verify(profileImageService).uploadOrDefault(file);
    order.verify(userCommandService).updateProfile(USER_ID, null, image);
    order.verify(userCommandService).deleteUnreferencedImage("new-image");
    verify(userCommandService, never()).deleteUnreferencedImage("old-image");
  }

  @Test
  @DisplayName("프로필 DB 잠금 경합 시 신규 이미지를 정리하고 동시 요청 충돌을 반환한다")
  void mapsConcurrentUpdateAfterUpload() {
    // given
    ProfileImageService.UploadFile file =
        new ProfileImageService.UploadFile("profile.png", "image/png", new byte[] {1, 2, 3});
    ProfileImageService.StoredImage image =
        new ProfileImageService.StoredImage(IMAGE_URL, "new-image");
    when(profileImageService.uploadOrDefault(file)).thenReturn(image);
    when(userCommandService.updateProfile(USER_ID, null, image))
        .thenThrow(new org.springframework.dao.CannotAcquireLockException("잠금 경합"));

    // when
    Throwable thrown = catchThrowable(() -> facade.updateProfile(USER_ID, null, false, file));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(CommonErrorCode.CONCURRENT_REQUEST_CONFLICT));
    verify(userCommandService).deleteUnreferencedImage("new-image");
  }

  @Test
  @DisplayName("닉네임과 이미지를 함께 변경하면 DB 저장 성공 후 이전 이미지를 정리한다")
  void updatesNicknameAndImageBeforeCleaningPreviousImage() {
    // given
    String nickname = "새로운토모";
    ProfileImageService.UploadFile file =
        new ProfileImageService.UploadFile("profile.png", "image/png", new byte[] {1, 2, 3});
    ProfileImageService.StoredImage image =
        new ProfileImageService.StoredImage(IMAGE_URL, "new-image");
    when(profileImageService.uploadOrDefault(file)).thenReturn(image);
    when(userCommandService.updateProfile(USER_ID, nickname, image)).thenReturn("old-image");

    // when
    facade.updateProfile(USER_ID, nickname, false, file);

    // then
    InOrder order = inOrder(userCommandService, profileImageService);
    order.verify(userCommandService).ensureProfileEditable(USER_ID, nickname);
    order.verify(profileImageService).uploadOrDefault(file);
    order.verify(userCommandService).updateProfile(USER_ID, nickname, image);
    order.verify(userCommandService).deleteUnreferencedImage("old-image");
    verify(userCommandService, never()).deleteUnreferencedImage("new-image");
  }

  @Test
  @DisplayName("중복 닉네임을 이미지와 함께 요청하면 업로드 없이 충돌을 반환한다")
  void rejectsDuplicateNicknameBeforeImageUpload() {
    // given
    String nickname = "새로운토모";
    ProfileImageService.UploadFile file =
        new ProfileImageService.UploadFile("profile.png", "image/png", new byte[] {1, 2, 3});
    doThrow(new BusinessException(UserErrorCode.DUPLICATE_NICKNAME))
        .when(userCommandService)
        .ensureProfileEditable(USER_ID, nickname);

    // when
    Throwable thrown = catchThrowable(() -> facade.updateProfile(USER_ID, nickname, false, file));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(UserErrorCode.DUPLICATE_NICKNAME));
    verifyNoInteractions(profileImageService);
    verify(userCommandService, never()).updateProfile(anyString(), any(), any());
    verify(userCommandService, never()).deleteUnreferencedImage(any());
  }

  @Test
  @DisplayName("이미지 서명 장애 시에도 내 정보 조회 결과를 유지한다")
  void returnsProfileWithoutSignedUrl() {
    // given
    when(userProfileQueryService.getActiveUserProfile(USER_ID))
        .thenReturn(new UserProfileDetails("집중토모", null, "key"));
    when(socialIdentityQueryService.getProfileDetailsByUserId(USER_ID))
        .thenReturn(new SocialIdentityDetails(null, SocialProvider.KAKAO));
    when(notificationSettingsAccessService.getSettings(USER_ID))
        .thenReturn(new Settings(true, false));
    when(profileImageService.displayUrl(null, "key")).thenReturn(null);
    // when
    var result = facade.getMyProfile(USER_ID);
    // then
    assertThat(result.nickname()).isEqualTo("집중토모");
    assertThat(result.profileImageUrl()).isNull();
    verify(profileImageService).displayUrl(null, "key");
  }
}
