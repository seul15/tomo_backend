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
class KakaoSocialProviderClientTest {
  private static final String CALLBACK = "https://example.com/oauth/kakao";
  private static final String ALLOWED_URIS = "http://localhost:5173," + CALLBACK;

  @Mock private SocialOauthHttpClient http;
  private final ObjectMapper mapper = new ObjectMapper();

  @Test
  @DisplayName("Kakao의 숫자형 고유 ID를 문자열로 변환한다")
  void readsKakaoUserId() throws Exception {
    // given
    when(http.postForm(eq("https://kauth.kakao.com/oauth/token"), any(MultiValueMap.class)))
        .thenReturn(mapper.readTree("{\"access_token\":\"kakao-access\"}"));
    when(http.getProfile("https://kapi.kakao.com/v2/user/me", "kakao-access"))
        .thenReturn(mapper.readTree("{\"id\":12345,\"kakao_account\":{}}"));
    KakaoSocialProviderClient client =
        new KakaoSocialProviderClient(http, "rest-api-key", "", ALLOWED_URIS);

    // when
    SocialProviderClient.Identity identity =
        client.authenticateAuthorizationCode("code", null, CALLBACK);

    // then
    assertThat(identity.providerSubject()).isEqualTo("12345");
    assertThat(identity.email()).isNull();
    assertThat(identity.clearEmail()).isFalse();

    verify(http)
        .postForm(
            eq("https://kauth.kakao.com/oauth/token"),
            argThat(
                form ->
                    "authorization_code".equals(form.getFirst("grant_type"))
                        && "rest-api-key".equals(form.getFirst("client_id"))
                        && "code".equals(form.getFirst("code"))
                        && CALLBACK.equals(form.getFirst("redirect_uri"))));
  }

  @ParameterizedTest
  @CsvSource({
    "'{\"email\":\"user@example.com\",\"is_email_valid\":true,\"is_email_verified\":true}',"
        + " user@example.com, false",
    "'{\"email_needs_agreement\":true}', , true",
    "'{\"email\":\"user@example.com\",\"is_email_valid\":false,\"is_email_verified\":true}', ,"
        + " true",
    "'{\"email\":\"user@example.com\",\"is_email_valid\":true,\"is_email_verified\":false}', ,"
        + " true",
    "'{\"email\":\"user@example.com\"}', , false",
    "'{\"is_email_valid\":true,\"is_email_verified\":true}', , false",
    "'{\"email\":123,\"is_email_valid\":true,\"is_email_verified\":true}', , true",
    "'{\"email\":\"invalid\",\"is_email_valid\":true,\"is_email_verified\":true}', , true",
    "'{\"email\":null,\"is_email_valid\":true,\"is_email_verified\":true}', , true",
    "'{\"email\":\"user@example.com\",\"email_needs_agreement\":true,"
        + "\"is_email_valid\":true,\"is_email_verified\":true}', , true"
  })
  @DisplayName("Kakao 이메일 제공·동의·유효성·검증 상태를 구분한다")
  void handlesEmailClaims(String account, String expectedEmail, boolean clearEmail)
      throws Exception {
    // given
    when(http.postForm(eq("https://kauth.kakao.com/oauth/token"), any(MultiValueMap.class)))
        .thenReturn(mapper.readTree("{\"access_token\":\"kakao-access\"}"));
    when(http.getProfile("https://kapi.kakao.com/v2/user/me", "kakao-access"))
        .thenReturn(mapper.readTree("{\"id\":12345,\"kakao_account\":" + account + "}"));
    KakaoSocialProviderClient client =
        new KakaoSocialProviderClient(http, "rest-api-key", "", CALLBACK);

    // when
    SocialProviderClient.Identity identity =
        client.authenticateAuthorizationCode("code", null, null);

    // then
    assertThat(identity.providerSubject()).isEqualTo("12345");
    assertThat(identity.email()).isEqualTo(expectedEmail);
    assertThat(identity.clearEmail()).isEqualTo(clearEmail);
  }

  @Test
  @DisplayName("Kakao 사용자 정보에 ID가 없으면 성공 처리하지 않는다")
  void rejectsMissingKakaoId() throws Exception {
    // given
    when(http.postForm(eq("https://kauth.kakao.com/oauth/token"), any(MultiValueMap.class)))
        .thenReturn(mapper.readTree("{\"access_token\":\"kakao-access\"}"));
    when(http.getProfile("https://kapi.kakao.com/v2/user/me", "kakao-access"))
        .thenReturn(mapper.readTree("{\"kakao_account\":{}}"));
    KakaoSocialProviderClient client =
        new KakaoSocialProviderClient(http, "rest-api-key", "", CALLBACK);

    // when
    // then
    assertThatThrownBy(() -> client.authenticateAuthorizationCode("code", null, null))
        .isInstanceOfSatisfying(
            BusinessException.class,
            ex -> assertThat(ex.getErrorCode()).isEqualTo(CommonErrorCode.INTERNAL_SERVER_ERROR));
  }

  @Test
  @DisplayName("인가 코드 누락이면 Kakao 서버와 통신하지 않는다")
  void rejectsBlankCode() {
    // given
    KakaoSocialProviderClient client =
        new KakaoSocialProviderClient(http, "rest-api-key", "", CALLBACK);

    // when
    // then
    assertThatThrownBy(() -> client.authenticateAuthorizationCode(" ", null, null))
        .isInstanceOfSatisfying(
            BusinessException.class,
            ex -> assertThat(ex.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_REQUEST));
    verifyNoInteractions(http);
  }

  @Test
  @DisplayName("Kakao 탈퇴 인증에서 본인 계정인 경우에만 연결 해제한다")
  void disconnectsMatchingAccount() throws Exception {
    // given
    when(http.postForm(eq("https://kauth.kakao.com/oauth/token"), any(MultiValueMap.class)))
        .thenReturn(mapper.readTree("{\"access_token\":\"kakao-access\"}"));
    when(http.getProfile("https://kapi.kakao.com/v2/user/me", "kakao-access"))
        .thenReturn(mapper.readTree("{\"id\":12345}"));
    KakaoSocialProviderClient client =
        new KakaoSocialProviderClient(http, "rest-api-key", "", ALLOWED_URIS);
    when(http.postBearer("https://kapi.kakao.com/v1/user/unlink", "kakao-access"))
        .thenReturn(mapper.readTree("{\"id\":12345}"));

    // when
    client.verifyAndDisconnect("code", null, "12345", CALLBACK);

    // then
    verify(http)
        .postForm(
            eq("https://kauth.kakao.com/oauth/token"),
            argThat(form -> CALLBACK.equals(form.getFirst("redirect_uri"))));
    verify(http).postBearer("https://kapi.kakao.com/v1/user/unlink", "kakao-access");
  }

  @Test
  @DisplayName("다른 Kakao 계정이면 연결 해제를 호출하지 않는다")
  void rejectsDifferentAccountBeforeDisconnection() throws Exception {
    // given
    when(http.postForm(eq("https://kauth.kakao.com/oauth/token"), any(MultiValueMap.class)))
        .thenReturn(mapper.readTree("{\"access_token\":\"kakao-access\"}"));
    when(http.getProfile("https://kapi.kakao.com/v2/user/me", "kakao-access"))
        .thenReturn(mapper.readTree("{\"id\":12345}"));
    KakaoSocialProviderClient client =
        new KakaoSocialProviderClient(http, "rest-api-key", "", CALLBACK);

    // when
    Throwable thrown =
        catchThrowable(() -> client.verifyAndDisconnect("code", null, "different", null));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            ex ->
                assertThat(ex.getErrorCode()).isEqualTo(UserErrorCode.ACCOUNT_DELETION_FORBIDDEN));
    verify(http, never()).postBearer(any(), any());
  }

  @Test
  @DisplayName("Kakao 연결 해제 응답 ID가 다르면 성공 처리하지 않는다")
  void rejectsUnlinkResponseMismatch() throws Exception {
    // given
    when(http.postForm(eq("https://kauth.kakao.com/oauth/token"), any(MultiValueMap.class)))
        .thenReturn(mapper.readTree("{\"access_token\":\"kakao-access\"}"));
    when(http.getProfile("https://kapi.kakao.com/v2/user/me", "kakao-access"))
        .thenReturn(mapper.readTree("{\"id\":12345}"));
    KakaoSocialProviderClient client =
        new KakaoSocialProviderClient(http, "rest-api-key", "", CALLBACK);
    when(http.postBearer("https://kapi.kakao.com/v1/user/unlink", "kakao-access"))
        .thenReturn(mapper.readTree("{\"id\":99999}"));

    // when
    Throwable thrown =
        catchThrowable(() -> client.verifyAndDisconnect("code", null, "12345", null));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            ex -> assertThat(ex.getErrorCode()).isEqualTo(CommonErrorCode.INTERNAL_SERVER_ERROR));
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {" ", "http://localhost:5174"})
  @DisplayName("복수 URI 설정에서 URI가 누락되거나 일치하지 않으면 로그인과 탈퇴 모두 외부 호출 전에 거부한다")
  void rejectsInvalidUriBeforeTokenExchange(String uri) {
    // given
    KakaoSocialProviderClient client = new KakaoSocialProviderClient(http, "id", "", ALLOWED_URIS);

    // when
    Throwable login = catchThrowable(() -> client.authenticateAuthorizationCode("code", null, uri));
    Throwable withdrawal =
        catchThrowable(() -> client.verifyAndDisconnect("code", null, "subject", uri));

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
