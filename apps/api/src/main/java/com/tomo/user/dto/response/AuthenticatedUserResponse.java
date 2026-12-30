package com.tomo.user.dto.response;

import com.tomo.user.service.model.SocialLoginResult;
import com.tomo.user.service.model.TokenRefreshResult;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 소셜 로그인 및 최초 회원가입 완료 후 반환하는 인증 응답.
 *
 * @param accessToken TOMO Access JWT
 * @param refreshToken 불투명 Refresh Token
 * @param accessTokenExpiresIn Access Token 만료기간(초)
 * @param refreshTokenExpiresIn Refresh Token 만료기간(초)
 * @param user 가입 완료 사용자 정보
 */
@Schema(description = "소셜 로그인 또는 최초 회원가입 완료 후 발급되는 인증 토큰과 사용자 정보")
public record AuthenticatedUserResponse(
    @Schema(
            description = "인증된 API 요청에 사용하는 Access JWT",
            example = "eyJhbGciOiJIUzI1NiJ9.example",
            requiredMode = Schema.RequiredMode.REQUIRED)
        String accessToken,
    @Schema(
            description =
                """
                토큰 재발급에 사용하는 Refresh Token
                - `Authorization: Bearer` 헤더로 전달
                """,
            example = "123.AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
            requiredMode = Schema.RequiredMode.REQUIRED)
        String refreshToken,
    @Schema(
            description = "Access Token 만료기간(초)",
            example = "3600",
            requiredMode = Schema.RequiredMode.REQUIRED)
        long accessTokenExpiresIn,
    @Schema(
            description = "Refresh Token 만료기간(초)",
            example = "604800",
            requiredMode = Schema.RequiredMode.REQUIRED)
        long refreshTokenExpiresIn,
    @Schema(description = "가입 완료 사용자", requiredMode = Schema.RequiredMode.REQUIRED) UserInfo user)
    implements SocialLoginResponse {

  /**
   * 토큰 발급 업무 결과를 HTTP 응답으로 변환한다.
   *
   * @param result 가입 완료 소셜 로그인 결과
   * @return 로그인 완료 응답
   */
  public static AuthenticatedUserResponse from(SocialLoginResult result) {
    return from(result.tokens(), result.nickname(), result.profileImageUrl());
  }

  /**
   * 가입 완료와 기존 소셜 로그인이 공통 성공 응답을 사용하도록 변환한다.
   *
   * @param tokens 기존 세션 발급 결과
   * @param nickname 가입 완료 닉네임
   * @param profileImageUrl 기본 또는 사용자 등록 이미지 URL
   * @return 인증 완료 사용자 응답
   */
  public static AuthenticatedUserResponse from(
      TokenRefreshResult tokens, String nickname, String profileImageUrl) {
    return new AuthenticatedUserResponse(
        tokens.accessToken(),
        tokens.refreshToken(),
        tokens.accessTokenExpiresIn(),
        tokens.refreshTokenExpiresIn(),
        new UserInfo("USER", nickname, profileImageUrl));
  }

  /**
   * 로그인 완료 사용자 프로필.
   *
   * @param role TOMO 역할
   * @param nickname 가입 완료 닉네임
   * @param profileImageUrl 기본 이미지 또는 등록 이미지 URL
   */
  @Schema(description = "로그인 또는 최초 회원가입을 완료한 회원의 기본 프로필 정보")
  public record UserInfo(
      @Schema(
              description = "TOMO 사용자 역할",
              allowableValues = {"USER"},
              example = "USER",
              requiredMode = Schema.RequiredMode.REQUIRED)
          String role,
      @Schema(
              description = "가입 완료한 사용자 닉네임",
              example = "집중토모",
              requiredMode = Schema.RequiredMode.REQUIRED)
          String nickname,
      @Schema(
              description =
                  """
                  사용자 또는 기본 프로필 이미지 URL
                  - 운영 환경에서 기본 1시간 동안 유효
                  - 서명 실패 시 `null`
                  """,
              nullable = true,
              example = "https://res.cloudinary.com/example/image/upload/tomo/default-profile.png",
              requiredMode = Schema.RequiredMode.REQUIRED)
          String profileImageUrl) {}
}
