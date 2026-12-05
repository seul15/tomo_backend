package com.tomo.user.dto.request;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.deser.std.StdDeserializer;
import io.swagger.v3.oas.annotations.media.Schema;
import java.io.IOException;

/**
 * 현재 로그인 세션의 브라우저 푸시 등록 변경 요청.
 *
 * @param fid 설치 ID. 명시적 null은 등록 해제
 * @param expectedVersion 서버에서 마지막으로 받은 버전. 최초 등록은 null
 */
@Schema(description = "현재 로그인 세션의 브라우저 푸시 등록 변경 요청")
@JsonDeserialize(using = PushRegistrationRequest.Deserializer.class)
public record PushRegistrationRequest(
    @Schema(
            description = "Firebase 설치 ID. 해제는 null",
            nullable = true,
            example = "c123456789012345678901",
            requiredMode = Schema.RequiredMode.REQUIRED)
        String fid,
    @Schema(
            description = "프로필 또는 등록 API에서 받은 버전. 최초 등록은 null",
            nullable = true,
            example = "2026-12-05T14:30:00.000001Z",
            requiredMode = Schema.RequiredMode.REQUIRED)
        String expectedVersion) {
  /** 문자열 자동 변환 및 중복·미지원·누락 필드를 차단한다. */
  static final class Deserializer extends StdDeserializer<PushRegistrationRequest> {
    private static final long serialVersionUID = 1L;

    /** 등록 요청 역직렬화기를 생성한다. */
    Deserializer() {
      super(PushRegistrationRequest.class);
    }

    /**
     * 필수 두 필드를 순서에 관계없이 읽는다. 명시적 null과 누락을 구분한다.
     *
     * @param parser JSON 파서
     * @param context 역직렬화 컨텍스트
     * @return 푸시 등록 요청
     * @throws IOException 잘못된 JSON 또는 입력 형식
     */
    @Override
    public PushRegistrationRequest deserialize(JsonParser parser, DeserializationContext context)
        throws IOException {
      if (!parser.isExpectedStartObjectToken()) {
        return context.reportInputMismatch(PushRegistrationRequest.class, "JSON 객체가 필요합니다.");
      }
      String fid = null;
      String version = null;
      boolean seenFid = false;
      boolean seenVersion = false;
      while (parser.nextToken() == JsonToken.FIELD_NAME) {
        String name = parser.currentName();
        JsonToken token = parser.nextToken();
        if (token != JsonToken.VALUE_STRING && token != JsonToken.VALUE_NULL) {
          return context.reportInputMismatch(PushRegistrationRequest.class, "문자열 또는 null이 필요합니다.");
        }
        String value = token == JsonToken.VALUE_NULL ? null : parser.getText();
        if ("fid".equals(name) && !seenFid) {
          seenFid = true;
          fid = value;
        } else if ("expectedVersion".equals(name) && !seenVersion) {
          seenVersion = true;
          version = value;
        } else {
          return context.reportInputMismatch(PushRegistrationRequest.class, "중복 또는 미지원 필드입니다.");
        }
      }
      if (parser.currentToken() != JsonToken.END_OBJECT || !seenFid || !seenVersion) {
        return context.reportInputMismatch(
            PushRegistrationRequest.class, "fid와 expectedVersion이 필수입니다.");
      }
      // 루트 요청 본문만 검사하여 중첩 객체의 다음 토큰을 소비하지 않는다.
      if (parser.getParsingContext().inRoot() && parser.nextToken() != null) {
        return context.reportInputMismatch(PushRegistrationRequest.class, "JSON 객체는 하나만 전달해야 합니다.");
      }
      return new PushRegistrationRequest(fid, version);
    }
  }

  /** 브라우저 등록 정보가 로그에 노출되지 않도록 마스킹한다. */
  @Override
  public String toString() {
    return "PushRegistrationRequest[fid=******]";
  }
}
