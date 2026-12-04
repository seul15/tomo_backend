package com.tomo.user.dto.request;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.deser.std.StdDeserializer;
import io.swagger.v3.oas.annotations.media.Schema;
import java.io.IOException;

/**
 * 탈퇴 OAuth 인증 요청. Google과 Kakao의 필수값은 서버의 기존 연결 정보로 판단한다.
 *
 * @param authorizationCode 탈퇴용 일회성 인가 코드
 * @param codeVerifier Google PKCE 검증값. Kakao는 미전달
 */
@Schema(description = "소셜 계정 회원 탈퇴 본인 확인 요청")
@JsonDeserialize(using = UserWithdrawalRequest.Deserializer.class)
public record UserWithdrawalRequest(
    @Schema(
            description = "탈퇴용 소셜 인증 완료 후 새로 발급된 일회용 Authorization Code",
            example = "social-authorization-code",
            requiredMode = Schema.RequiredMode.REQUIRED,
            accessMode = Schema.AccessMode.WRITE_ONLY)
        String authorizationCode,
    @Schema(
            description = "Google PKCE(S256) 원본 검증값. Google은 필수이며 Kakao는 전달하지 않음",
            example = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
            minLength = 43,
            maxLength = 128,
            requiredMode = Schema.RequiredMode.NOT_REQUIRED,
            accessMode = Schema.AccessMode.WRITE_ONLY)
        String codeVerifier) {

  /** 탈퇴 요청의 문자열 필드에 대한 암시적 타입 변환을 차단한다. */
  static final class Deserializer extends StdDeserializer<UserWithdrawalRequest> {
    private static final long serialVersionUID = 1L;

    /** 요청 DTO의 역직렬화기를 생성한다. */
    Deserializer() {
      super(UserWithdrawalRequest.class);
    }

    /**
     * JSON 객체에서 인가 코드와 PKCE 값을 읽는다.
     *
     * @param parser JSON 파서
     * @param context 역직렬화 컨텍스트
     * @return 회원 탈퇴 요청
     * @throws IOException JSON 형식 또는 필드 타입이 잘못된 경우
     */
    @Override
    public UserWithdrawalRequest deserialize(JsonParser parser, DeserializationContext context)
        throws IOException {
      JsonNode root = parser.getCodec().readTree(parser);
      if (!root.isObject()) {
        return context.reportInputMismatch(UserWithdrawalRequest.class, "탈퇴 요청은 JSON 객체여야 합니다.");
      }
      JsonNode code = root.path("authorizationCode");
      JsonNode verifier = root.path("codeVerifier");
      if (!code.isMissingNode() && !code.isNull() && !code.isTextual()) {
        return context.reportInputMismatch(
            UserWithdrawalRequest.class, "authorizationCode는 문자열이어야 합니다.");
      }
      if (!verifier.isMissingNode() && !verifier.isNull() && !verifier.isTextual()) {
        return context.reportInputMismatch(
            UserWithdrawalRequest.class, "codeVerifier는 문자열이어야 합니다.");
      }
      return new UserWithdrawalRequest(
          code.isTextual() ? code.asText() : null, verifier.isTextual() ? verifier.asText() : null);
    }
  }
}
