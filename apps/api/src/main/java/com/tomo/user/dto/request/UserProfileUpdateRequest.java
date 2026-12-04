package com.tomo.user.dto.request;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.deser.std.StdDeserializer;
import io.swagger.v3.oas.annotations.media.Schema;
import java.io.IOException;

/**
 * 프로필 PATCH 선택 JSON 파트. 누락과 null은 기존 값 유지로 처리한다.
 *
 * @param nickname 변경할 닉네임 또는 null
 * @param resetProfileImage 기본 이미지 복원 여부
 */
@Schema(description = "프로필 수정 요청")
@JsonDeserialize(using = UserProfileUpdateRequest.Deserializer.class)
public record UserProfileUpdateRequest(
    @Schema(
            description = "변경할 닉네임. 완성형 한글·영문·숫자 2~12자. 누락 또는 null이면 기존 값 유지",
            example = "집중토모",
            minLength = 2,
            maxLength = 12,
            requiredMode = Schema.RequiredMode.NOT_REQUIRED)
        String nickname,
    @Schema(
            description = "기본 프로필 이미지 복원 여부. true이면 복원하며 file과 동시 전달 불가",
            example = "false",
            requiredMode = Schema.RequiredMode.NOT_REQUIRED)
        Boolean resetProfileImage) {

  /**
   * 명시적으로 true인 경우에만 기본 이미지 복원을 요청한다.
   *
   * @return 기본 이미지 복원 요청 여부
   */
  public boolean shouldResetImage() {
    return Boolean.TRUE.equals(resetProfileImage);
  }

  /** 프로필 요청의 JSON 타입을 엄격하게 검증한다. */
  static final class Deserializer extends StdDeserializer<UserProfileUpdateRequest> {
    private static final long serialVersionUID = 1L;

    /** 요청 DTO의 역직렬화기를 생성한다. */
    Deserializer() {
      super(UserProfileUpdateRequest.class);
    }

    /**
     * JSON 객체를 읽고 문자열 또는 Boolean 이외의 암시적 타입 변환을 거부한다.
     *
     * @param parser JSON 파서
     * @param context 역직렬화 컨텍스트
     * @return 프로필 수정 요청
     * @throws IOException JSON 형식 또는 필드 타입이 잘못된 경우
     */
    @Override
    public UserProfileUpdateRequest deserialize(JsonParser parser, DeserializationContext context)
        throws IOException {
      JsonNode root = parser.getCodec().readTree(parser);
      if (!root.isObject()) {
        return context.reportInputMismatch(
            UserProfileUpdateRequest.class, "프로필 요청은 JSON 객체여야 합니다.");
      }
      JsonNode nickname = root.path("nickname");
      JsonNode reset = root.path("resetProfileImage");
      if (!nickname.isMissingNode() && !nickname.isNull() && !nickname.isTextual()) {
        return context.reportInputMismatch(UserProfileUpdateRequest.class, "nickname은 문자열이어야 합니다.");
      }
      if (!reset.isMissingNode() && !reset.isNull() && !reset.isBoolean()) {
        return context.reportInputMismatch(
            UserProfileUpdateRequest.class, "resetProfileImage는 Boolean이어야 합니다.");
      }
      return new UserProfileUpdateRequest(
          nickname.isTextual() ? nickname.asText() : null,
          reset.isBoolean() ? reset.booleanValue() : null);
    }
  }
}
