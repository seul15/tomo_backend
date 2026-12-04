package com.tomo.user.dto.request;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class UserUpdateRequestTest {
  private final ObjectMapper mapper = new ObjectMapper();

  @Test
  @DisplayName("프로필 요청의 누락·null은 유지하고 Boolean true만 이미지 복원을 요청한다")
  void preservesOmittedFields() throws Exception {
    // given
    String emptyJson = "{}";
    String resetJson = "{\"nickname\":null,\"resetProfileImage\":true}";
    String nullJson = "{\"resetProfileImage\":null}";
    String falseJson = "{\"resetProfileImage\":false}";

    // when
    UserProfileUpdateRequest empty = mapper.readValue(emptyJson, UserProfileUpdateRequest.class);
    UserProfileUpdateRequest reset = mapper.readValue(resetJson, UserProfileUpdateRequest.class);
    UserProfileUpdateRequest nullReset = mapper.readValue(nullJson, UserProfileUpdateRequest.class);
    UserProfileUpdateRequest falseReset =
        mapper.readValue(falseJson, UserProfileUpdateRequest.class);

    // then
    assertThat(empty.nickname()).isNull();
    assertThat(empty.shouldResetImage()).isFalse();
    assertThat(reset.nickname()).isNull();
    assertThat(reset.shouldResetImage()).isTrue();
    assertThat(nullReset.shouldResetImage()).isFalse();
    assertThat(falseReset.shouldResetImage()).isFalse();
  }

  @Test
  @DisplayName("문자열 Boolean이나 숫자 닉네임을 암시적으로 변환하지 않는다")
  void rejectsCoercion() {
    // given
    String resetJson = "{\"resetProfileImage\":\"true\"}";
    String nicknameJson = "{\"nickname\":42}";
    String withdrawalJson = "{\"authorizationCode\":42}";
    String verifierJson = "{\"authorizationCode\":\"code\",\"codeVerifier\":true}";

    // when
    Throwable resetError =
        catchThrowable(() -> mapper.readValue(resetJson, UserProfileUpdateRequest.class));
    Throwable nicknameError =
        catchThrowable(() -> mapper.readValue(nicknameJson, UserProfileUpdateRequest.class));
    Throwable withdrawalError =
        catchThrowable(() -> mapper.readValue(withdrawalJson, UserWithdrawalRequest.class));
    Throwable verifierError =
        catchThrowable(() -> mapper.readValue(verifierJson, UserWithdrawalRequest.class));

    // then
    assertThat(resetError).isInstanceOf(JsonMappingException.class);
    assertThat(nicknameError).isInstanceOf(JsonMappingException.class);
    assertThat(withdrawalError).isInstanceOf(JsonMappingException.class);
    assertThat(verifierError).isInstanceOf(JsonMappingException.class);
  }
}
