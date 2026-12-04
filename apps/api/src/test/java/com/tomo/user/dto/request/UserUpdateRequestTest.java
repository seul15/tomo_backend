package com.tomo.user.dto.request;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
    UserProfileUpdateRequest empty = mapper.readValue("{}", UserProfileUpdateRequest.class);
    UserProfileUpdateRequest reset =
        mapper.readValue(
            "{\"nickname\":null,\"resetProfileImage\":true}", UserProfileUpdateRequest.class);

    // then
    assertThat(empty.nicknameValue()).isNull();
    assertThat(empty.shouldResetImage()).isFalse();
    assertThat(reset.nicknameValue()).isNull();
    assertThat(reset.shouldResetImage()).isTrue();
  }

  @Test
  @DisplayName("문자열 Boolean이나 숫자 닉네임을 암시적으로 변환하지 않는다")
  void rejectsCoercion() {
    // when
    // then
    assertThatThrownBy(
            () ->
                mapper.readValue(
                    "{\"resetProfileImage\":\"true\"}", UserProfileUpdateRequest.class))
        .isInstanceOf(JsonMappingException.class);
    assertThatThrownBy(() -> mapper.readValue("{\"nickname\":42}", UserProfileUpdateRequest.class))
        .isInstanceOf(JsonMappingException.class);
    assertThatThrownBy(
            () -> mapper.readValue("{\"authorizationCode\":42}", UserWithdrawalRequest.class))
        .isInstanceOf(JsonMappingException.class);
  }
}
