package com.tomo.user.controller;

import com.tomo.common.exception.BusinessException;
import com.tomo.common.exception.ErrorCode;
import com.tomo.common.response.CommonResponse;
import com.tomo.common.response.ErrorResponse;
import com.tomo.user.controller.docs.UserApiDocs;
import com.tomo.user.dto.request.SignupProfileRequest;
import com.tomo.user.dto.response.AuthenticatedUserResponse;
import com.tomo.user.dto.response.UserProfileResponse;
import com.tomo.user.exception.UserErrorCode;
import com.tomo.user.service.ProfileImageService;
import com.tomo.user.service.UserProfileFacade;
import com.tomo.user.service.UserSignupFacade;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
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

  /**
   * 프로필 조회 Facade를 주입받는다.
   *
   * @param userProfileFacade 프로필 조회 Facade
   * @param userSignupFacade 가입 완료 Facade
   */
  public UserController(UserProfileFacade userProfileFacade, UserSignupFacade userSignupFacade) {
    this.userProfileFacade = userProfileFacade;
    this.userSignupFacade = userSignupFacade;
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

    MultipartHttpServletRequest multipartRequest =
        WebUtils.getNativeRequest(request, MultipartHttpServletRequest.class);

    if (multipartRequest != null && multipartRequest.getFiles("file").size() > 1) {
      throw new BusinessException(UserErrorCode.INVALID_IMAGE_FILE);
    }

    SignupProfileRequest.Agreements agreements =
        signupRequest == null ? null : signupRequest.agreements();
    ProfileImageService.UploadFile uploadFile = null;
    if (file != null) {
      try {
        uploadFile =
            new ProfileImageService.UploadFile(
                file.getOriginalFilename(), file.getContentType(), file.getBytes());
      } catch (IOException exception) {
        throw new BusinessException(UserErrorCode.INVALID_IMAGE_FILE);
      }
    }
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
   * multipart 파일 크기 제한 예외를 명세된 이미지 오류로 반환한다.
   *
   * @param exception 파일 크기 초과 예외
   * @param request 현재 HTTP 요청
   * @return 413 공통 에러 응답
   */
  @ExceptionHandler(MaxUploadSizeExceededException.class)
  public ResponseEntity<ErrorResponse> handleImageSizeExceeded(
      MaxUploadSizeExceededException exception, HttpServletRequest request) {
    ErrorCode errorCode = UserErrorCode.IMAGE_FILE_TOO_LARGE;
    return ResponseEntity.status(errorCode.httpStatus())
        .body(ErrorResponse.from(errorCode, request.getRequestId()));
  }

  /**
   * 현재 인증된 사용자의 계정 및 프로필을 조회한다.
   *
   * @param userId 인증된 사용자 ID
   * @param request HTTP 요청
   * @return 프로필 조회 응답
   */
  @Override
  @GetMapping(value = "/me", produces = MediaType.APPLICATION_JSON_VALUE)
  public CommonResponse<UserProfileResponse> getMyProfile(
      @AuthenticationPrincipal String userId, HttpServletRequest request) {

    UserProfileResponse response = UserProfileResponse.from(userProfileFacade.getMyProfile(userId));

    LOG.debug("본인 프로필 조회 완료");

    return CommonResponse.success(response, request.getRequestId());
  }
}
