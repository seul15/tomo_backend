package com.tomo.user.controller;

import com.tomo.common.auth.exception.AuthErrorCode;
import com.tomo.common.auth.token.AccessTokenClaims;
import com.tomo.common.exception.BusinessException;
import com.tomo.common.exception.CommonErrorCode;
import com.tomo.common.response.CommonResponse;
import com.tomo.notification.service.NotificationSettingsAccessService;
import com.tomo.user.controller.docs.UserApiDocs;
import com.tomo.user.dto.request.NotificationSettingsUpdateRequest;
import com.tomo.user.dto.request.PushRegistrationRequest;
import com.tomo.user.dto.request.SignupProfileRequest;
import com.tomo.user.dto.request.UserProfileUpdateRequest;
import com.tomo.user.dto.request.UserWithdrawalRequest;
import com.tomo.user.dto.response.AuthenticatedUserResponse;
import com.tomo.user.dto.response.PushRegistrationResponse;
import com.tomo.user.dto.response.UserProfileResponse;
import com.tomo.user.exception.ProfileImageErrorCode;
import com.tomo.user.service.LoginSessionService;
import com.tomo.user.service.ProfileImageService;
import com.tomo.user.service.UserProfileFacade;
import com.tomo.user.service.UserSignupFacade;
import com.tomo.user.service.UserWithdrawalFacade;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartHttpServletRequest;
import org.springframework.web.util.WebUtils;

/** 회원 계정 및 프로필 API를 처리한다. */
@RestController
@RequestMapping("/api/v1/users")
public class UserController implements UserApiDocs {
  private static final Logger LOG = LoggerFactory.getLogger(UserController.class);

  private final UserProfileFacade userProfileFacade;
  private final UserSignupFacade userSignupFacade;
  private final UserWithdrawalFacade userWithdrawalFacade;
  private final NotificationSettingsAccessService notificationSettingsAccessService;
  private final LoginSessionService loginSessionService;

  /**
   * 프로필 조회, 최초 회원가입 및 회원 변경 Facade를 주입받는다.
   *
   * @param userProfileFacade 프로필 조회·수정 Facade
   * @param userSignupFacade 가입 완료 Facade
   * @param userWithdrawalFacade 회원 탈퇴 Facade
   * @param notificationSettingsAccessService 알림 수신 설정 계약
   * @param loginSessionService 현재 로그인 세션의 푸시 등록 서비스
   */
  @SuppressFBWarnings(value = "EI_EXPOSE_REP2", justification = "Spring이 관리하는 빈을 공유 의존성으로 주입받는다.")
  public UserController(
      UserProfileFacade userProfileFacade,
      UserSignupFacade userSignupFacade,
      UserWithdrawalFacade userWithdrawalFacade,
      NotificationSettingsAccessService notificationSettingsAccessService,
      LoginSessionService loginSessionService) {
    this.userProfileFacade = userProfileFacade;
    this.userSignupFacade = userSignupFacade;
    this.userWithdrawalFacade = userWithdrawalFacade;
    this.notificationSettingsAccessService = notificationSettingsAccessService;
    this.loginSessionService = loginSessionService;
  }

  /**
   * Signup Token으로 본인의 닉네임과 약관 동의를 저장하고 자동 로그인한다.
   *
   * @param authorization 가입 전용 Bearer Token
   * @param signupRequest multipart JSON 요청 파트
   * @param file 선택 프로필 이미지 파일
   * @param request 요청 식별자용 HTTP 요청
   * @return 로그인 세션 토큰과 사용자 정보
   */
  @Override
  @PostMapping(
      value = "/me/profile",
      consumes = MediaType.MULTIPART_FORM_DATA_VALUE,
      produces = MediaType.APPLICATION_JSON_VALUE)
  public CommonResponse<AuthenticatedUserResponse> registerProfile(
      @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
      @RequestPart("request") SignupProfileRequest signupRequest,
      @RequestPart(value = "file", required = false) MultipartFile file,
      HttpServletRequest request) {

    ProfileImageService.UploadFile uploadFile = toUploadFile(file, request);
    SignupProfileRequest.Agreements agreements =
        signupRequest == null ? null : signupRequest.agreements();
    UserSignupFacade.SignupResult signup =
        userSignupFacade.completeSignup(
            authorization,
            signupRequest == null ? null : signupRequest.nickname(),
            agreements == null ? null : agreements.age14OrOlder(),
            agreements == null ? null : agreements.termsAgreed(),
            agreements == null ? null : agreements.privacyAgreed(),
            uploadFile);
    return CommonResponse.success(
        AuthenticatedUserResponse.from(
            signup.tokens(), signup.nickname(), signup.profileImageUrl()),
        request.getRequestId());
  }

  /**
   * 현재 인증된 사용자의 계정 및 프로필을 조회한다.
   *
   * @param userId 인증된 사용자 ID
   * @param authentication 검증된 로그인 세션 정보
   * @param request HTTP 요청
   * @return 프로필 조회 응답
   */
  @Override
  @GetMapping(value = "/me", produces = MediaType.APPLICATION_JSON_VALUE)
  public CommonResponse<UserProfileResponse> getMyProfile(
      @AuthenticationPrincipal String userId,
      Authentication authentication,
      HttpServletRequest request) {
    AccessTokenClaims claims = requireClaims(userId, authentication);
    UserProfileResponse response =
        UserProfileResponse.from(
            userProfileFacade.getMyProfile(userId),
            loginSessionService.getPushRegistrationVersion(userId, claims.loginSessionId()));

    LOG.debug("본인 프로필 조회 완료");

    return CommonResponse.success(response, request.getRequestId());
  }

  /**
   * Access Token으로 본인 프로필 중 요청된 항목만 수정한다.
   *
   * @param userId 인증된 사용자 ID
   * @param profileRequest 선택 JSON request 파트
   * @param file 선택 이미지 파트
   * @param request 요청 식별자용 HTTP 요청
   * @return data 없는 공통 성공 응답
   */
  @Override
  @PatchMapping(
      value = "/me/profile",
      consumes = MediaType.MULTIPART_FORM_DATA_VALUE,
      produces = MediaType.APPLICATION_JSON_VALUE)
  public CommonResponse<Void> updateProfile(
      @AuthenticationPrincipal String userId,
      @RequestPart(value = "request", required = false) UserProfileUpdateRequest profileRequest,
      @RequestPart(value = "file", required = false) MultipartFile file,
      HttpServletRequest request) {
    String nickname = profileRequest == null ? null : profileRequest.nickname();
    boolean resetImage = profileRequest != null && profileRequest.shouldResetImage();
    userProfileFacade.updateProfile(userId, nickname, resetImage, toUploadFile(file, request));
    return CommonResponse.successWithoutData(request.getRequestId());
  }

  /**
   * 본인의 To-do 및 웹 푸시 수신 설정을 변경한다.
   *
   * <p>요청에서 생략한 설정은 기존 값을 유지하며, 동일한 설정을 반복 요청하면 변경 시각을 보존한다.
   *
   * @param userId 인증된 사용자 ID
   * @param body 수신 설정 변경 요청
   * @param request HTTP 요청
   * @return data 없는 공통 성공 응답
   * @throws BusinessException 요청 본문, 회원 상태 또는 설정 데이터가 유효하지 않거나 DB 잠금 경합이 발생한 경우
   */
  @Override
  @PatchMapping(
      value = "/me/notification-settings",
      consumes = MediaType.APPLICATION_JSON_VALUE,
      produces = MediaType.APPLICATION_JSON_VALUE)
  public CommonResponse<Void> updateNotificationSettings(
      @AuthenticationPrincipal String userId,
      @RequestBody NotificationSettingsUpdateRequest body,
      HttpServletRequest request) {
    if (body == null) {
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }
    notificationSettingsAccessService.updateSettings(
        userId, body.notificationEnabled(), body.pushEnabled());
    return CommonResponse.successWithoutData(request.getRequestId());
  }

  /**
   * 기존 Access Token과 탈퇴용 OAuth 인가 코드로 본인 계정을 탈퇴한다.
   *
   * @param userId 인증된 사용자 ID
   * @param authentication 검증된 Access Token의 세션 정보
   * @param body 탈퇴용 소셜 OAuth 인증 정보
   * @param request 요청 식별자용 HTTP 요청
   * @return data 없는 공통 성공 응답
   * @throws BusinessException 인증 정보, 로그인 세션 또는 탈퇴 요청이 유효하지 않은 경우
   */
  @Override
  @PostMapping(
      value = "/me/withdrawal",
      consumes = MediaType.APPLICATION_JSON_VALUE,
      produces = MediaType.APPLICATION_JSON_VALUE)
  public CommonResponse<Void> withdraw(
      @AuthenticationPrincipal String userId,
      Authentication authentication,
      @RequestBody UserWithdrawalRequest body,
      HttpServletRequest request) {
    AccessTokenClaims claims = requireClaims(userId, authentication);
    if (body == null
        || body.authorizationCode() == null
        || body.authorizationCode().isBlank()
        || (body.codeVerifier() != null && body.codeVerifier().isBlank())) {
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }
    userWithdrawalFacade.withdraw(
        userId, claims.loginSessionId(), body.authorizationCode(), body.codeVerifier());
    return CommonResponse.successWithoutData(request.getRequestId());
  }

  private static ProfileImageService.UploadFile toUploadFile(
      MultipartFile file, HttpServletRequest request) {
    MultipartHttpServletRequest multipartRequest =
        WebUtils.getNativeRequest(request, MultipartHttpServletRequest.class);
    if (multipartRequest != null && multipartRequest.getFiles("file").size() > 1) {
      throw new BusinessException(ProfileImageErrorCode.INVALID_IMAGE_FILE);
    }
    if (file == null) {
      return null;
    }
    try {
      return new ProfileImageService.UploadFile(
          file.getOriginalFilename(), file.getContentType(), file.getBytes());
    } catch (IOException exception) {
      throw new BusinessException(ProfileImageErrorCode.INVALID_IMAGE_FILE);
    }
  }

  /**
   * 현재 로그인 세션의 푸시 등록을 생성·갱신·해제한다.
   *
   * @param userId 인증된 사용자 ID
   * @param authentication 검증된 로그인 세션 정보
   * @param body 등록 변경 요청
   * @param request 요청 식별자용 HTTP 요청
   * @return 다음 변경 요청에 사용할 서버 등록 버전
   * @throws BusinessException 인증, 입력값 또는 등록 버전이 유효하지 않은 경우
   */
  @Override
  @PutMapping(
      value = "/me/push-registration",
      consumes = MediaType.APPLICATION_JSON_VALUE,
      produces = MediaType.APPLICATION_JSON_VALUE)
  public CommonResponse<PushRegistrationResponse> updatePushRegistration(
      @AuthenticationPrincipal String userId,
      Authentication authentication,
      @RequestBody PushRegistrationRequest body,
      HttpServletRequest request) {
    AccessTokenClaims claims = requireClaims(userId, authentication);
    if (body == null) {
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }
    String version =
        loginSessionService.updatePushRegistration(
            userId, claims.loginSessionId(), body.fid(), body.expectedVersion());
    return CommonResponse.success(new PushRegistrationResponse(version), request.getRequestId());
  }

  /**
   * 프로필·푸시 등록·탈퇴에 사용할 Access JWT의 세션 정보를 확인한다.
   *
   * <p>인증된 사용자와 JWT의 사용자 ID가 일치해야 한다.
   *
   * @param userId 인증된 사용자 ID
   * @param authentication Spring Security 인증 정보
   * @return 검증된 Access Token 클레임
   * @throws BusinessException 인증 정보가 없거나 사용자 ID가 일치하지 않는 경우
   */
  private static AccessTokenClaims requireClaims(String userId, Authentication authentication) {
    if (authentication == null
        || !(authentication.getDetails() instanceof AccessTokenClaims claims)
        || userId == null
        || !userId.equals(claims.userId())) {
      throw new BusinessException(AuthErrorCode.INVALID_ACCESS_TOKEN);
    }
    return claims;
  }
}
