package com.tomo.user.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tomo.common.exception.BusinessException;
import com.tomo.common.exception.CommonErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class SocialRedirectUriAllowlistTest {
  private static final String LOCAL = "http://localhost:5173";
  private static final String DEV = "https://dev.tomodoro.kr";

  @Test
  @DisplayName("공백과 중복을 제거한 뒤 URI가 하나면 생략할 수 있다")
  void defaultsToOnlyUri() {
    // given
    SocialRedirectUriAllowlist uris = new SocialRedirectUriAllowlist(LOCAL + ", , " + LOCAL);

    // when
    String resolved = uris.resolve(null);

    // then
    assertThat(resolved).isEqualTo(LOCAL);
  }

  @ParameterizedTest
  @ValueSource(strings = {LOCAL, DEV})
  @DisplayName("로컬과 개발 서버 URI 중 요청에 사용된 값을 그대로 반환한다")
  void resolvesRegisteredUri(String uri) {
    // given
    SocialRedirectUriAllowlist uris = new SocialRedirectUriAllowlist(LOCAL + ", " + DEV);

    // when
    String resolved = uris.resolve(uri);

    // then
    assertThat(resolved).isEqualTo(uri);
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {" ", LOCAL + "/", DEV + " ", DEV + "/callback", "http://localhost:3000"})
  @DisplayName("복수 URI 환경에서 누락 또는 전체 문자열이 일치하지 않는 요청을 거부한다")
  void rejectsMissingOrDifferentUri(String uri) {
    // given
    SocialRedirectUriAllowlist uris = new SocialRedirectUriAllowlist(LOCAL + "," + DEV);

    // when & then
    assertThatThrownBy(() -> uris.resolve(uri))
        .isInstanceOfSatisfying(
            BusinessException.class,
            ex -> assertThat(ex.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_REQUEST));
  }

  @ParameterizedTest
  @ValueSource(strings = {"", " ", DEV})
  @DisplayName("단일 URI 설정에서도 명시적으로 전달한 값이 다르면 기본값으로 대체하지 않는다")
  void rejectsMismatchWithOneUri(String uri) {
    // given
    SocialRedirectUriAllowlist uris = new SocialRedirectUriAllowlist(LOCAL);

    // when & then
    assertThatThrownBy(() -> uris.resolve(uri))
        .isInstanceOfSatisfying(
            BusinessException.class,
            ex -> assertThat(ex.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_REQUEST));
  }

  @Test
  @DisplayName("유효한 설정값이 없으면 서버 설정 오류로 처리한다")
  void rejectsEmptyConfiguration() {
    // given
    SocialRedirectUriAllowlist uris = new SocialRedirectUriAllowlist(" , ");

    // when & then
    assertThatThrownBy(() -> uris.resolve(LOCAL))
        .isInstanceOfSatisfying(
            BusinessException.class,
            ex -> assertThat(ex.getErrorCode()).isEqualTo(CommonErrorCode.INTERNAL_SERVER_ERROR));
  }
}
