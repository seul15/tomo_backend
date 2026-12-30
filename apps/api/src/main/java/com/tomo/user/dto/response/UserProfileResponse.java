package com.tomo.user.dto.response;

import com.tomo.user.service.model.UserProfileResult;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 내 계정 및 프로필 조회 응답.
 *
 * @param nickname 닉네임
 * @param profileImageUrl 프로필 이미지 URL
 * @param email 연결된 이메일
 * @param provider 소셜 인증 제공자
 * @param notificationEnabled To-do 알림 수신 여부
 * @param pushEnabled 웹 푸시 수신 여부
 * @param pushRegistrationVersion 현재 로그인 세션의 서버 등록 버전
 */
@Schema(description = "내 계정 및 프로필 조회 응답")
public record UserProfileResponse(
    @Schema(description = "사용자 닉네임", example = "집중토모", requiredMode = Schema.RequiredMode.REQUIRED)
        String nickname,
    @Schema(
            description =
                """
                프로필 이미지 URL
                - 운영 환경에서 기본 1시간 동안 유효
                - 서명 실패 또는 기존 이미지 정보 누락 시 `null`
                """,
            example = "https://cdn.example.com/profile/user01.png",
            nullable = true,
            requiredMode = Schema.RequiredMode.REQUIRED)
        String profileImageUrl,
    @Schema(
            description =
                """
                소셜 계정에 저장된 이메일
                - 저장된 값이 없으면 `null`
                """,
            example = "test@google.com",
            nullable = true,
            requiredMode = Schema.RequiredMode.REQUIRED)
        String email,
    @Schema(
            description = "소셜 인증 제공자 (GOOGLE 또는 KAKAO)",
            allowableValues = {"GOOGLE", "KAKAO"},
            example = "GOOGLE",
            requiredMode = Schema.RequiredMode.REQUIRED)
        String provider,
    @Schema(
            description = "To-do 알림 수신 여부",
            example = "true",
            requiredMode = Schema.RequiredMode.REQUIRED)
        boolean notificationEnabled,
    @Schema(
            description = "계정의 브라우저 푸시 수신 설정",
            example = "false",
            requiredMode = Schema.RequiredMode.REQUIRED)
        boolean pushEnabled,
    @Schema(
            description =
                """
                현재 로그인 세션의 등록 버전
                - 변경 이력이 없으면 `null`
                """,
            nullable = true,
            example = "2026-12-05T14:30:00.000001Z",
            requiredMode = Schema.RequiredMode.REQUIRED)
        String pushRegistrationVersion) {

  /**
   * 서비스 결과를 HTTP 응답으로 변환한다.
   *
   * @param result 프로필 조회 결과
   * @param pushRegistrationVersion 현재 로그인 세션의 등록 버전
   * @return 프로필 조회 응답
   */
  public static UserProfileResponse from(UserProfileResult result, String pushRegistrationVersion) {
    return new UserProfileResponse(
        result.nickname(),
        result.profileImageUrl(),
        result.email(),
        result.provider().name(),
        result.notificationEnabled(),
        result.pushEnabled(),
        pushRegistrationVersion);
  }
}
