package com.tomo.user.dto.request;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.deser.std.StdDeserializer;
import io.swagger.v3.oas.annotations.media.Schema;
import java.io.IOException;

/**
 * 사용자별 알림 수신 설정 변경 요청. 생략한 설정은 기존 값을 유지한다.
 *
 * @param notificationEnabled To-do 알림 수신 여부. 생략하면 null
 * @param pushEnabled 브라우저 푸시 수신 여부. 생략하면 null
 */
@Schema(description = "알림 수신 설정 변경 요청. 두 필드 중 하나 이상 필수")
@JsonDeserialize(using = NotificationSettingsUpdateRequest.Deserializer.class)
public record NotificationSettingsUpdateRequest(
    @Schema(description = "To-do 알림 수신 여부. 생략하면 유지", example = "true") Boolean notificationEnabled,
    @Schema(description = "계정의 브라우저 푸시 수신 여부. 생략하면 유지", example = "false") Boolean pushEnabled) {
  /** 문자열·숫자 Boolean 변환 및 중복·미지원 필드 입력을 차단한다. */
  static final class Deserializer extends StdDeserializer<NotificationSettingsUpdateRequest> {
    private static final long serialVersionUID = 1L;

    /** 요청 DTO의 역직렬화기를 생성한다. */
    Deserializer() {
      super(NotificationSettingsUpdateRequest.class);
    }

    /**
     * 하나 이상의 설정 Boolean이 포함된 JSON 객체를 읽는다.
     *
     * @param parser JSON 파서
     * @param context 역직렬화 컨텍스트
     * @return 수신 설정 변경 요청
     * @throws IOException 요청 본문이 유효하지 않은 경우
     */
    @Override
    public NotificationSettingsUpdateRequest deserialize(
        JsonParser parser, DeserializationContext context) throws IOException {
      if (!parser.isExpectedStartObjectToken()) {
        return context.reportInputMismatch(
            NotificationSettingsUpdateRequest.class, "JSON 객체가 필요합니다.");
      }
      Boolean notificationEnabled = null;
      Boolean pushEnabled = null;
      while (parser.nextToken() == JsonToken.FIELD_NAME) {
        String name = parser.currentName();
        JsonToken token = parser.nextToken();
        if (token != JsonToken.VALUE_TRUE && token != JsonToken.VALUE_FALSE) {
          return context.reportInputMismatch(
              NotificationSettingsUpdateRequest.class, "수신 설정은 Boolean이어야 합니다.");
        }
        boolean enabled = token == JsonToken.VALUE_TRUE;
        if ("notificationEnabled".equals(name) && notificationEnabled == null) {
          notificationEnabled = enabled;
        } else if ("pushEnabled".equals(name) && pushEnabled == null) {
          pushEnabled = enabled;
        } else {
          return context.reportInputMismatch(
              NotificationSettingsUpdateRequest.class, "중복 또는 지원하지 않는 요청 필드입니다.");
        }
      }
      if (parser.currentToken() != JsonToken.END_OBJECT
          || (notificationEnabled == null && pushEnabled == null)) {
        return context.reportInputMismatch(
            NotificationSettingsUpdateRequest.class, "하나 이상의 수신 설정이 필요합니다.");
      }
      // 루트 요청 본문만 검사하여 중첩 객체의 다음 토큰을 소비하지 않는다.
      if (parser.getParsingContext().inRoot() && parser.nextToken() != null) {
        return context.reportInputMismatch(
            NotificationSettingsUpdateRequest.class, "JSON 객체는 하나만 전달해야 합니다.");
      }
      return new NotificationSettingsUpdateRequest(notificationEnabled, pushEnabled);
    }
  }
}
