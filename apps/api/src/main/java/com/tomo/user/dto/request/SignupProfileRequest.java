package com.tomo.user.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 최초 프로필 등록 multipart의 JSON request 파트.
 *
 * @param nickname 등록할 닉네임
 * @param agreements 필수 가입 동의 및 확인 항목
 */
@Schema(description = "최초 프로필 등록 API의 multipart request JSON 파트")
public record SignupProfileRequest(
    @Schema(
            description = "가입할 닉네임. NFC 정규화 후 완성형 한글·영문·숫자 2~12자이며 금칙어와 중복을 허용하지 않습니다.",
            example = "집중토모",
            minLength = 2,
            maxLength = 12,
            requiredMode = Schema.RequiredMode.REQUIRED)
        String nickname,
    @Schema(
            description = "가입 필수 동의 및 확인 3개 항목. 모든 값이 true여야 가입할 수 있습니다.",
            requiredMode = Schema.RequiredMode.REQUIRED)
        Agreements agreements) {

  /**
   * 최초 가입 시 필요한 동의와 확인 항목.
   *
   * @param age14OrOlder 만 14세 이상 자기 확인
   * @param termsAgreed 서비스 이용약관 동의
   * @param privacyAgreed 개인정보 수집·이용 동의
   */
  @Schema(description = "최초 가입 필수 동의·확인 항목")
  public record Agreements(
      @Schema(
              description = "만 14세 이상임을 체크박스로 직접 확인했는지 여부. 가입 시 true 필수",
              example = "true",
              requiredMode = Schema.RequiredMode.REQUIRED)
          Boolean age14OrOlder,
      @Schema(
              description = "서비스 이용약관 동의 여부. 가입 시 true 필수",
              example = "true",
              requiredMode = Schema.RequiredMode.REQUIRED)
          Boolean termsAgreed,
      @Schema(
              description = "개인정보 수집·이용 동의 여부. 가입 시 true 필수",
              example = "true",
              requiredMode = Schema.RequiredMode.REQUIRED)
          Boolean privacyAgreed) {}
}
