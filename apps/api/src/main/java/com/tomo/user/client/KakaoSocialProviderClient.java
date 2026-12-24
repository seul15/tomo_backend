package com.tomo.user.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.tomo.common.exception.BusinessException;
import com.tomo.common.exception.CommonErrorCode;
import com.tomo.user.entity.SocialProvider;
import com.tomo.user.exception.UserErrorCode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

/** Kakao 인가 코드를 검증하고 회원 탈퇴 시 서비스 연결을 해제한다. */
@Component
public class KakaoSocialProviderClient implements SocialProviderClient {
  private static final String TOKEN_URL = "https://kauth.kakao.com/oauth/token";
  private static final String UNLINK_URL = "https://kapi.kakao.com/v1/user/unlink";
  private static final String PROFILE_URL = "https://kapi.kakao.com/v2/user/me";

  private final SocialOauthHttpClient httpClient;
  private final String restApiKey;
  private final String clientSecret;
  private final SocialRedirectUriAllowlist redirectUris;

  /**
   * Kakao OAuth 환경 설정을 주입한다.
   *
   * @param httpClient 공통 소셜 HTTP 클라이언트
   * @param restApiKey Kakao REST API 키
   * @param clientSecret Kakao Client Secret. 사용하지 않을 수 있음
   * @param configuredUris Kakao 콘솔에 등록한 Redirect URI 목록(쉼표 구분)
   */
  public KakaoSocialProviderClient(
      SocialOauthHttpClient httpClient,
      @Value("${tomo.oauth.kakao.rest-api-key:}") String restApiKey,
      @Value("${tomo.oauth.kakao.client-secret:}") String clientSecret,
      @Value("${tomo.oauth.kakao.redirect-uri:}") String configuredUris) {
    this.httpClient = httpClient;
    this.restApiKey = restApiKey;
    this.clientSecret = clientSecret;
    this.redirectUris = new SocialRedirectUriAllowlist(configuredUris);
  }

  @Override
  public SocialProvider getProvider() {
    return SocialProvider.KAKAO;
  }

  @Override
  public Identity authenticateAuthorizationCode(
      String authorizationCode, String unusedVerifier, String redirectUri) {
    return fetchProfile(exchangeAccessToken(authorizationCode, redirectUri));
  }

  /**
   * 탈퇴용 Kakao 인가 코드로 본인 계정을 확인하고 서비스 연결을 해제한다.
   *
   * <p>조회한 사용자 ID가 현재 회원의 소셜 고유 ID와 일치할 때만 연결을 해제한다. 연결 해제 응답에서도 동일한 사용자 ID를 확인한다.
   *
   * @param authorizationCode 탈퇴 인증에서 발급된 일회용 인가 코드
   * @param unusedVerifier Kakao에서 사용하지 않는 PKCE 검증값
   * @param expectedProviderSubject 현재 회원의 Kakao 고유 사용자 ID
   * @param redirectUri 인가 요청에 사용한 전체 URI
   * @throws BusinessException 인증 정보가 유효하지 않거나 계정이 다르거나 연결 해제에 실패한 경우
   */
  @Override
  public void verifyAndDisconnect(
      String authorizationCode,
      String unusedVerifier,
      String expectedProviderSubject,
      String redirectUri) {
    String accessToken = exchangeAccessToken(authorizationCode, redirectUri);
    Identity identity = fetchProfile(accessToken);
    if (!identity.providerSubject().equals(expectedProviderSubject)) {
      throw new BusinessException(UserErrorCode.ACCOUNT_DELETION_FORBIDDEN);
    }
    JsonNode response = httpClient.postBearer(UNLINK_URL, accessToken);
    JsonNode id = response.path("id");
    if ((!id.isTextual() && !id.isIntegralNumber())
        || !identity.providerSubject().equals(id.asText())) {
      throw new BusinessException(CommonErrorCode.INTERNAL_SERVER_ERROR);
    }
  }

  private String exchangeAccessToken(String authorizationCode, String redirectUri) {
    if (authorizationCode == null || authorizationCode.isBlank()) {
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }
    if (restApiKey.isBlank()) {
      throw new BusinessException(CommonErrorCode.INTERNAL_SERVER_ERROR);
    }

    MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
    form.add("grant_type", "authorization_code");
    form.add("client_id", restApiKey);
    if (!clientSecret.isBlank()) {
      form.add("client_secret", clientSecret);
    }
    form.add("redirect_uri", redirectUris.resolve(redirectUri));
    form.add("code", authorizationCode);
    JsonNode token = httpClient.postForm(TOKEN_URL, form);
    JsonNode accessToken = token.path("access_token");
    if (!accessToken.isTextual() || accessToken.asText().isBlank()) {
      throw new BusinessException(CommonErrorCode.INTERNAL_SERVER_ERROR);
    }
    return accessToken.asText();
  }

  private Identity fetchProfile(String accessToken) {
    JsonNode profile = httpClient.getProfile(PROFILE_URL, accessToken);
    JsonNode id = profile.path("id");

    if ((!id.isTextual() && !id.isIntegralNumber()) || id.asText().isBlank()) {
      throw new BusinessException(CommonErrorCode.INTERNAL_SERVER_ERROR);
    }

    JsonNode account = profile.path("kakao_account");
    JsonNode needsAgreement = account.path("email_needs_agreement");
    JsonNode valid = account.path("is_email_valid");
    JsonNode verified = account.path("is_email_verified");
    boolean clearEmail =
        (needsAgreement.isBoolean() && needsAgreement.booleanValue())
            || (valid.isBoolean() && !valid.booleanValue())
            || (verified.isBoolean() && !verified.booleanValue());
    boolean verifiedEmail =
        valid.isBoolean()
            && valid.booleanValue()
            && verified.isBoolean()
            && verified.booleanValue();
    return Identity.fromEmailClaim(id.asText(), account.path("email"), verifiedEmail, clearEmail);
  }
}
