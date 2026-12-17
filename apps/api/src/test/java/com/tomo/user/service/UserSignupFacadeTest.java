package com.tomo.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.tomo.common.auth.exception.AuthErrorCode;
import com.tomo.common.auth.token.SignupTokenProvider;
import com.tomo.common.exception.BusinessException;
import com.tomo.common.exception.CommonErrorCode;
import com.tomo.user.dto.request.SignupProfileRequest;
import com.tomo.user.service.model.TokenRefreshResult;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.CannotAcquireLockException;

@ExtendWith(MockitoExtension.class)
class UserSignupFacadeTest {
  @Mock private SignupTokenProvider signupTokenProvider;
  @Mock private NicknameService nicknameService;
  @Mock private ProfileImageService profileImageService;
  @Mock private UserSignupService userSignupService;
  @Mock private LoginSessionFacade loginSessionFacade;
  @InjectMocks private UserSignupFacade facade;

  @Test
  @DisplayName("가입 완료 시 기존 로그인 세션 발급을 재사용한다")
  void signsUpAndIssuesExistingTokens() {
    // given
    SignupProfileRequest request = validRequest();
    when(signupTokenProvider.verify("jwt")).thenReturn("member");
    when(nicknameService.validate("집중토모")).thenReturn("집중토모");
    when(profileImageService.uploadOrDefault(null))
        .thenReturn(
            new ProfileImageService.StoredImage("https://default.example/profile.png", null));
    when(loginSessionFacade.issueForActiveUser("member"))
        .thenReturn(new TokenRefreshResult("access", "refresh", 3600, 604800));

    // when
    UserSignupFacade.SignupResult result =
        facade.completeSignup(
            "Bearer jwt",
            request.nickname(),
            request.agreements().age14OrOlder(),
            request.agreements().termsAgreed(),
            request.agreements().privacyAgreed(),
            null);

    // then
    assertThat(result.nickname()).isEqualTo("집중토모");
    assertThat(result.tokens().accessToken()).isEqualTo("access");
    verify(userSignupService)
        .completeSignup(
            "member",
            "집중토모",
            new ProfileImageService.StoredImage("https://default.example/profile.png", null));
  }

  @Test
  @DisplayName("필수 동의가 하나라도 거짓이면 이미지 저장과 DB 가입을 시작하지 않는다")
  void rejectsMissingConsent() {
    // given
    SignupProfileRequest request =
        new SignupProfileRequest("집중토모", new SignupProfileRequest.Agreements(true, true, false));
    when(signupTokenProvider.verify("jwt")).thenReturn("member");

    // when
    // then
    assertThatThrownBy(
            () ->
                facade.completeSignup(
                    "Bearer jwt",
                    request.nickname(),
                    request.agreements().age14OrOlder(),
                    request.agreements().termsAgreed(),
                    request.agreements().privacyAgreed(),
                    null))
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_REQUEST));
    verify(userSignupService).ensurePending("member");
    verifyNoInteractions(nicknameService, profileImageService, loginSessionFacade);
    verifyNoMoreInteractions(userSignupService);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  @DisplayName("DB 가입 실패 시 신규 이미지를 보상 삭제하고 잠금 경합은 동시 요청 충돌로 변환한다")
  void deletesNewImageWhenDatabaseFails(boolean lockConflict) {
    // given
    SignupProfileRequest request = validRequest();
    ProfileImageService.UploadFile uploadFile =
        new ProfileImageService.UploadFile("profile.png", "image/png", new byte[] {1});
    ProfileImageService.StoredImage image =
        new ProfileImageService.StoredImage("https://image.example/new.png", "tomo/profiles/new");
    RuntimeException failure =
        lockConflict ? new CannotAcquireLockException("잠금 경합") : new IllegalStateException("DB 오류");

    when(signupTokenProvider.verify("jwt")).thenReturn("member");
    when(nicknameService.validate("집중토모")).thenReturn("집중토모");
    when(profileImageService.uploadOrDefault(uploadFile)).thenReturn(image);
    doThrow(failure).when(userSignupService).completeSignup("member", "집중토모", image);

    // when
    Throwable thrown =
        catchThrowable(
            () ->
                facade.completeSignup(
                    "Bearer jwt",
                    request.nickname(),
                    request.agreements().age14OrOlder(),
                    request.agreements().termsAgreed(),
                    request.agreements().privacyAgreed(),
                    uploadFile));

    // then
    if (lockConflict) {
      assertThat(thrown)
          .isInstanceOfSatisfying(
              BusinessException.class,
              exception ->
                  assertThat(exception.getErrorCode())
                      .isEqualTo(CommonErrorCode.CONCURRENT_REQUEST_CONFLICT));
    } else {
      assertThat(thrown).isSameAs(failure);
    }

    verify(profileImageService).deleteQuietly(image.publicId());
    verifyNoInteractions(loginSessionFacade);
  }

  @Test
  @DisplayName("가입 완료 후 자동 로그인 실패 시 등록 이미지를 삭제하지 않는다")
  void keepsProfileImageWhenTokenIssuanceFails() {
    // given
    ProfileImageService.UploadFile uploadFile =
        new ProfileImageService.UploadFile("profile.png", "image/png", new byte[] {1});
    ProfileImageService.StoredImage image =
        new ProfileImageService.StoredImage(
            "https://image.example/profile.png", "tomo/profiles/profile");

    when(signupTokenProvider.verify("jwt")).thenReturn("member");
    when(nicknameService.validate("집중토모")).thenReturn("집중토모");
    when(profileImageService.uploadOrDefault(uploadFile)).thenReturn(image);

    when(loginSessionFacade.issueForActiveUser("member"))
        .thenThrow(new IllegalStateException("토큰 발급 실패"));

    // when
    // then
    assertThatThrownBy(
            () -> facade.completeSignup("Bearer jwt", "집중토모", true, true, true, uploadFile))
        .isInstanceOf(IllegalStateException.class);

    verify(userSignupService).completeSignup("member", "집중토모", image);
    verify(profileImageService, never()).deleteQuietly(image.publicId());
  }

  @Test
  @DisplayName("가입 완료 회원은 입력이 잘못돼도 Signup Token 단계에서 거부한다")
  void rejectsActiveUserBeforeInputValidation() {
    // given
    when(signupTokenProvider.verify("jwt")).thenReturn("member");
    doThrow(new BusinessException(AuthErrorCode.INVALID_SIGNUP_TOKEN))
        .when(userSignupService)
        .ensurePending("member");

    // then
    assertThatThrownBy(() -> facade.completeSignup("Bearer jwt", null, false, false, false, null))
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(AuthErrorCode.INVALID_SIGNUP_TOKEN));

    verifyNoInteractions(nicknameService, profileImageService, loginSessionFacade);
  }

  private static SignupProfileRequest validRequest() {
    return new SignupProfileRequest("집중토모", new SignupProfileRequest.Agreements(true, true, true));
  }
}
