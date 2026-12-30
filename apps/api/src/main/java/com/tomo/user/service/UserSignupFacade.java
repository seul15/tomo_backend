package com.tomo.user.service;

import com.tomo.common.auth.exception.AuthErrorCode;
import com.tomo.common.auth.token.BearerTokenExtractor;
import com.tomo.common.auth.token.SignupTokenProvider;
import com.tomo.common.exception.BusinessException;
import com.tomo.common.exception.CommonErrorCode;
import com.tomo.user.service.model.TokenRefreshResult;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Service;

/** 가입 전용 인증, 외부 이미지 업로드, DB 가입 완료 및 기존 로그인 발급을 조정한다. */
@Service
public class UserSignupFacade {
  private static final Logger LOG = LoggerFactory.getLogger(UserSignupFacade.class);

  private final SignupTokenProvider signupTokenProvider;
  private final NicknameService nicknameService;
  private final ProfileImageService profileImageService;
  private final UserSignupService userSignupService;
  private final UserDataCleanupService userDataCleanupService;
  private final LoginSessionFacade loginSessionFacade;

  /**
   * 가입 완료 흐름에 필요한 기존 서비스와 이미지 서비스를 주입받는다.
   *
   * @param signupTokenProvider 가입 전용 JWT 검증기
   * @param nicknameService 닉네임 공통 검증
   * @param profileImageService 프로필 이미지 검증·업로드 서비스
   * @param userSignupService 가입 DB 변경 트랜잭션
   * @param userDataCleanupService 가입 거부 시 대기 계정 정리
   * @param loginSessionFacade 기존 로그인 세션·토큰 발급
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "Spring이 관리하는 프로필 이미지 서비스를 주입받아 가입 흐름에서 재사용한다.")
  public UserSignupFacade(
      SignupTokenProvider signupTokenProvider,
      NicknameService nicknameService,
      ProfileImageService profileImageService,
      UserSignupService userSignupService,
      UserDataCleanupService userDataCleanupService,
      LoginSessionFacade loginSessionFacade) {
    this.signupTokenProvider = signupTokenProvider;
    this.nicknameService = nicknameService;
    this.profileImageService = profileImageService;
    this.userSignupService = userSignupService;
    this.userDataCleanupService = userDataCleanupService;
    this.loginSessionFacade = loginSessionFacade;
  }

  /**
   * 가입 처리 후 자동 로그인을 완료한다.
   *
   * <p>외부 업로드는 DB 트랜잭션 바깥에서 수행한다. DB 저장에 실패하면 업로드 파일을 보상 삭제하며, 가입 커밋 후 세션 발급 실패는 계정을 롤백하지 않는다.
   *
   * @param authorization Signup Bearer Token 헤더
   * @param requestedNickname 가입할 닉네임
   * @param age14OrOlder 만 14세 이상 자기 확인
   * @param termsAgreed 이용약관 동의
   * @param privacyAgreed 개인정보 수집·이용 동의
   * @param file 선택 이미지 데이터
   * @return 사용자 프로필과 신규 Access·Refresh Token
   * @throws BusinessException 토큰·입력·가입 상태 또는 이미지 저장이 유효하지 않거나 동시 요청이 충돌한 경우
   */
  public SignupResult completeSignup(
      String authorization,
      String requestedNickname,
      Boolean age14OrOlder,
      Boolean termsAgreed,
      Boolean privacyAgreed,
      ProfileImageService.UploadFile file) {
    String token = BearerTokenExtractor.require(authorization, AuthErrorCode.INVALID_SIGNUP_TOKEN);
    String userId = signupTokenProvider.verify(token);

    // 가입 완료 또는 가입 불가 계정은 입력 처리 전에 거부한다.
    userSignupService.ensurePending(userId);

    if (Boolean.FALSE.equals(age14OrOlder)
        || Boolean.FALSE.equals(termsAgreed)
        || Boolean.FALSE.equals(privacyAgreed)) {
      userDataCleanupService.deletePendingAccount(userId);
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }
    if (!Boolean.TRUE.equals(age14OrOlder)
        || !Boolean.TRUE.equals(termsAgreed)
        || !Boolean.TRUE.equals(privacyAgreed)) {
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }

    String nickname = nicknameService.validate(requestedNickname);

    ProfileImageService.StoredImage image = profileImageService.uploadOrDefault(file);
    try {
      userSignupService.completeSignup(userId, nickname, image);
    } catch (RuntimeException exception) {
      profileImageService.deleteQuietly(image.publicId());
      if (exception instanceof PessimisticLockingFailureException) {
        throw new BusinessException(CommonErrorCode.CONCURRENT_REQUEST_CONFLICT);
      }
      throw exception;
    }

    // 가입 정보는 이미 DB에 커밋되었으므로 토큰 발급 실패 시 계정을 롤백하지 않는다.
    try {
      TokenRefreshResult tokens = loginSessionFacade.issueForActiveUser(userId);

      LOG.info("회원가입 완료 및 자동 로그인 성공");

      return new SignupResult(
          tokens, nickname, profileImageService.displayUrl(image.url(), image.publicId()));
    } catch (RuntimeException exception) {
      LOG.warn("회원가입 DB 반영 후 자동 로그인 실패. 소셜 재로그인 필요");
      throw exception;
    }
  }

  /**
   * 기존 로그인 성공 응답에 재사용할 가입 완료 결과.
   *
   * @param tokens Access·Refresh Token과 만료시간
   * @param nickname 가입 완료 닉네임
   * @param profileImageUrl 기본 또는 업로드 이미지 URL
   */
  public record SignupResult(TokenRefreshResult tokens, String nickname, String profileImageUrl) {}
}
