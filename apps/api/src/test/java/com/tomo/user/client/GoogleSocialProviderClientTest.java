package com.tomo.user.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomo.common.exception.BusinessException;
import com.tomo.common.exception.CommonErrorCode;
import com.tomo.user.exception.UserErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.util.MultiValueMap;

@ExtendWith(MockitoExtension.class)
class GoogleSocialProviderClientTest {
  private static final String CALLBACK = "https://example.com/oauth/google";
  private static final String ALLOWED_URIS = "http://localhost:5173," + CALLBACK;

  @Mock private SocialOauthHttpClient http;
  private final ObjectMapper mapper = new ObjectMapper();

  @Test
  @DisplayName("Google에 인가 코드와 PKCE verifier를 전달하고 사용자 sub를 읽는다")
  void exchangesCodeWithPkce() throws Exception {
    // given
    when(http.postForm(eq("https://oauth2.googleapis.com/token"), any(MultiValueMap.class)))
        .thenReturn(mapper.readTree("{\"access_token\":\"google-access\"}"));
    when(http.getProfile("https://openidconnect.googleapis.com/v1/userinfo", "google-access"))
        .thenReturn(
            mapper.readTree(
                "{\"sub\":\"google-1\",\"email\":\"user@example.com\",\"email_verified\":true}"));
    GoogleSocialProviderClient client =
        new GoogleSocialProviderClient(http, "client-id", "", ALLOWED_URIS);

    // when
    SocialProviderClient.Identity identity =
        client.authenticateAuthorizationCode("code", "A".repeat(43), CALLBACK);

    // then
    assertThat(identity.providerSubject()).isEqualTo("google-1");
    assertThat(identity.email()).isEqualTo("user@example.com");
    assertThat(identity.clearEmail()).isFalse();
    verify(http)
        .postForm(
            eq("https://oauth2.googleapis.com/token"),
            argThat(
                form ->
                    "A".repeat(43).equals(form.getFirst("code_verifier"))
                        && CALLBACK.equals(form.getFirst("redirect_uri"))));
  }

  @ParameterizedTest
  @CsvSource({
    "'{}', false",
    "'{\"email\":\"user@example.com\"}', false",
    "'{\"email_verified\":true}', false",
    "'{\"email\":\"user@example.com\",\"email_verified\":false}', true",
    "'{\"email\":\"invalid\",\"email_verified\":true}', true",
    "'{\"email\":123,\"email_verified\":true}', true",
    "'{\"email\":null,\"email_verified\":true}', true"
  })
  @DisplayName("Google 이메일 미제공 또는 검증 실패는 로그인 식별값에 영향을 주지 않는다")
  void handlesUnavailableEmail(String json, boolean clearEmail) throws Exception {
    // given
    when(http.postForm(eq("https://oauth2.googleapis.com/token"), any(MultiValueMap.class)))
        .thenReturn(mapper.readTree("{\"access_token\":\"google-access\"}"));
    com.fasterxml.jackson.databind.node.ObjectNode profile =
        (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(json);
    profile.put("sub", "google-1");
    when(http.getProfile("https://openidconnect.googleapis.com/v1/userinfo", "google-access"))
        .thenReturn(profile);
    GoogleSocialProviderClient client =
        new GoogleSocialProviderClient(http, "client-id", "", CALLBACK);

    // when
    SocialProviderClient.Identity identity =
        client.authenticateAuthorizationCode("code", "A".repeat(43), null);

    // then
    assertThat(identity.providerSubject()).isEqualTo("google-1");
    assertThat(identity.email()).isNull();
    assertThat(identity.clearEmail()).isEqualTo(clearEmail);
  }

  @Test
  @DisplayName("이메일 저장과 삭제 상태를 동시에 지정할 수 없다")
  void rejectsConflictingEmailState() {
    // when & then
    assertThatThrownBy(
            () -> new SocialProviderClient.Identity("google-1", "user@example.com", true))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  @DisplayName("PKCE 검증값 형식 오류는 Google API를 호출하지 않고 400 처리한다")
  void rejectsInvalidVerifier() {
    // given
    GoogleSocialProviderClient client =
        new GoogleSocialProviderClient(http, "client-id", "", CALLBACK);

    // when
    // then
    assertThatThrownBy(() -> client.authenticateAuthorizationCode("code", "too-short", null))
        .isInstanceOfSatisfying(
            BusinessException.class,
            ex -> assertThat(ex.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_REQUEST));
    verifyNoInteractions(http);
  }

  @Test
  @DisplayName("Google 설정이 없으면 사용자 인증 실패가 아닌 서버 오류로 분류한다")
  void rejectsMissingConfig() {
    // given
    GoogleSocialProviderClient client = new GoogleSocialProviderClient(http, "", "", CALLBACK);

    // when
    // then
    assertThatThrownBy(() -> client.authenticateAuthorizationCode("code", "A".repeat(43), null))
        .isInstanceOfSatisfying(
            BusinessException.class,
            ex -> assertThat(ex.getErrorCode()).isEqualTo(CommonErrorCode.INTERNAL_SERVER_ERROR));
    verifyNoInteractions(http);
  }

  @Test
  @DisplayName("Google 탈퇴 인증에서 본인 계정인 경우에만 연결 해제한다")
  void disconnectsMatchingAccount() throws Exception {
    // given
    when(http.postForm(eq("https://oauth2.googleapis.com/token"), any(MultiValueMap.class)))
        .thenReturn(mapper.readTree("{\"access_token\":\"google-access\"}"));
    when(http.getProfile("https://openidconnect.googleapis.com/v1/userinfo", "google-access"))
        .thenReturn(mapper.readTree("{\"sub\":\"google-1\"}"));
    GoogleSocialProviderClient client =
        new GoogleSocialProviderClient(http, "client-id", "", ALLOWED_URIS);

    // when
    client.verifyAndDisconnect("code", "A".repeat(43), "google-1", CALLBACK);

    // then
    verify(http)
        .postForm(
            eq("https://oauth2.googleapis.com/token"),
            argThat(form -> CALLBACK.equals(form.getFirst("redirect_uri"))));
    verify(http)
        .postFormWithoutResponseBody(
            eq("https://oauth2.googleapis.com/revoke"),
            argThat(form -> "google-access".equals(form.getFirst("token"))));
  }

  @Test
  @DisplayName("다른 Google 계정이면 연결 해제를 호출하지 않는다")
  void rejectsDifferentAccountBeforeDisconnection() throws Exception {
    // given
    when(http.postForm(eq("https://oauth2.googleapis.com/token"), any(MultiValueMap.class)))
        .thenReturn(mapper.readTree("{\"access_token\":\"google-access\"}"));
    when(http.getProfile("https://openidconnect.googleapis.com/v1/userinfo", "google-access"))
        .thenReturn(mapper.readTree("{\"sub\":\"google-1\"}"));
    GoogleSocialProviderClient client =
        new GoogleSocialProviderClient(http, "client-id", "", CALLBACK);

    // when
    Throwable thrown =
        catchThrowable(() -> client.verifyAndDisconnect("code", "A".repeat(43), "different", null));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            ex ->
                assertThat(ex.getErrorCode()).isEqualTo(UserErrorCode.ACCOUNT_DELETION_FORBIDDEN));
    verify(http, never()).postFormWithoutResponseBody(any(), any());
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {" ", "http://localhost:5174"})
  @DisplayName("복수 URI 설정에서 URI가 누락되거나 일치하지 않으면 로그인과 탈퇴 모두 외부 호출 전에 거부한다")
  void rejectsInvalidUriBeforeTokenExchange(String uri) {
    // given
    GoogleSocialProviderClient client =
        new GoogleSocialProviderClient(http, "id", "", ALLOWED_URIS);

    // when
    Throwable login =
        catchThrowable(() -> client.authenticateAuthorizationCode("code", "A".repeat(43), uri));
    Throwable withdrawal =
        catchThrowable(() -> client.verifyAndDisconnect("code", "A".repeat(43), "subject", uri));

    // then
    assertThat(login)
        .isInstanceOfSatisfying(
            BusinessException.class,
            ex -> assertThat(ex.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_REQUEST));
    assertThat(withdrawal)
        .isInstanceOfSatisfying(
            BusinessException.class,
            ex -> assertThat(ex.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_REQUEST));
    verifyNoInteractions(http);
  }
}
