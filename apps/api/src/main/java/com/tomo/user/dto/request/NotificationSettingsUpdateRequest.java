package com.tomo.user.dto.request;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.deser.std.StdDeserializer;
import io.swagger.v3.oas.annotations.media.Schema;
import java.io.IOException;

/**
 * To-do 알림 수신 설정 변경 요청.
 *
 * @param notificationEnabled To-do 알림 수신 여부
 */
@Schema(description = "To-do 알림 수신 설정 변경 요청")
@JsonDeserialize(using = NotificationSettingsUpdateRequest.Deserializer.class)
public record NotificationSettingsUpdateRequest(
    @Schema(
            description = "To-do 알림 수신 여부. 필수 시스템 알림은 변경하지 않음",
            example = "true",
            requiredMode = Schema.RequiredMode.REQUIRED)
        boolean notificationEnabled) {
  /** 문자열·숫자 Boolean 변환 및 중복·미지원 필드 입력을 차단한다. */
  static final class Deserializer extends StdDeserializer<NotificationSettingsUpdateRequest> {
    private static final long serialVersionUID = 1L;

    /** 요청 DTO의 역직렬화기를 생성한다. */
    Deserializer() {
      super(NotificationSettingsUpdateRequest.class);
    }

    /**
     * 정확히 하나의 필수 Boolean 필드가 있는 JSON 객체를 읽는다.
     *
     * @param parser JSON 파서
     * @param context 역직렬화 컨텍스트
     * @return 수신 설정 변경 요청
     * @throws IOException 요청 본문이 유효하지 않은 경우
     */
    @Override
    public NotificationSettingsUpdateRequest deserialize(
        JsonParser parser, DeserializationContext context) throws IOException {
      if (!parser.isExpectedStartObjectToken()
          || parser.nextToken() != JsonToken.FIELD_NAME
          || !"notificationEnabled".equals(parser.currentName())) {
        return context.reportInputMismatch(
            NotificationSettingsUpdateRequest.class, "notificationEnabled가 필수입니다.");
      }
      JsonToken value = parser.nextToken();
      if (value != JsonToken.VALUE_TRUE && value != JsonToken.VALUE_FALSE) {
        return context.reportInputMismatch(
            NotificationSettingsUpdateRequest.class, "notificationEnabled는 Boolean이어야 합니다.");
      }
      if (parser.nextToken() != JsonToken.END_OBJECT) {
        return context.reportInputMismatch(
            NotificationSettingsUpdateRequest.class, "중복 또는 지원하지 않는 요청 필드입니다.");
      }
      return new NotificationSettingsUpdateRequest(value == JsonToken.VALUE_TRUE);
    }
  }
}
