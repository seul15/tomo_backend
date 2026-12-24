package com.tomo.user.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.tomo.common.exception.BusinessException;
import com.tomo.common.exception.CommonErrorCode;
import com.tomo.user.entity.SocialProvider;
import com.tomo.user.exception.UserErrorCode;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

/** Google 인가 코드와 PKCE를 검증하고 회원 탈퇴 시 OAuth 권한을 철회한다. */
@Component
public class GoogleSocialProviderClient implements SocialProviderClient {
  private static final String TOKEN_URL = "https://oauth2.googleapis.com/token";
  private static final String REVOKE_URL = "https://oauth2.googleapis.com/revoke";
  private static final String PROFILE_URL = "https://openidconnect.googleapis.com/v1/userinfo";
  private static final Pattern PKCE_PATTERN = Pattern.compile("[A-Za-z0-9._~-]{43,128}");

  private final SocialOauthHttpClient httpClient;
  private final String clientId;
  private final String clientSecret;
  private final SocialRedirectUriAllowlist redirectUris;

  /**
   * Google OAuth 환경 설정을 주입한다.
   *
   * @param httpClient 공통 소셜 HTTP 클라이언트
   * @param clientId Google Client ID
   * @param clientSecret Google Client Secret. 사용하지 않을 수 있음
   * @param configuredUris Google 콘솔에 등록한 Redirect URI 목록(쉼표 구분)
   */
  public GoogleSocialProviderClient(
      SocialOauthHttpClient httpClient,
      @Value("${tomo.oauth.google.client-id:}") String clientId,
      @Value("${tomo.oauth.google.client-secret:}") String clientSecret,
      @Value("${tomo.oauth.google.redirect-uri:}") String configuredUris) {
    this.httpClient = httpClient;
    this.clientId = clientId;
    this.clientSecret = clientSecret;
    this.redirectUris = new SocialRedirectUriAllowlist(configuredUris);
  }

  @Override
  public SocialProvider getProvider() {
    return SocialProvider.GOOGLE;
  }

  @Override
  public Identity authenticateAuthorizationCode(
      String authorizationCode, String codeVerifier, String redirectUri) {
    return fetchProfile(exchangeAccessToken(authorizationCode, codeVerifier, redirectUri));
  }

  /**
   * 탈퇴용 Google 인가 코드와 PKCE를 검증하고 기존 회원의 Google 계정 권한을 철회한다.
   *
   * <p>토큰 교환 후 조회한 sub가 현재 회원의 소셜 고유 ID와 일치할 때만 권한 철회 요청을 보낸다.
   *
   * @param authorizationCode 탈퇴 인증에서 발급된 일회용 인가 코드
   * @param codeVerifier Google PKCE(S256) 원본 검증값
   * @param expectedProviderSubject 현재 회원의 Google 고유 사용자 ID
   * @param redirectUri 인가 요청에 사용한 전체 URI
   * @throws BusinessException 인증 정보가 유효하지 않거나 계정이 다르거나 권한 철회에 실패한 경우
   */
  @Override
  public void verifyAndDisconnect(
      String authorizationCode,
      String codeVerifier,
      String expectedProviderSubject,
      String redirectUri) {
    String accessToken = exchangeAccessToken(authorizationCode, codeVerifier, redirectUri);
    Identity identity = fetchProfile(accessToken);
    if (!identity.providerSubject().equals(expectedProviderSubject)) {
      throw new BusinessException(UserErrorCode.ACCOUNT_DELETION_FORBIDDEN);
    }
    MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
    form.add("token", accessToken);
    httpClient.postFormWithoutResponseBody(REVOKE_URL, form);
  }

  private String exchangeAccessToken(
      String authorizationCode, String codeVerifier, String redirectUri) {
    if (authorizationCode == null
        || authorizationCode.isBlank()
        || codeVerifier == null
        || !PKCE_PATTERN.matcher(codeVerifier).matches()) {
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }
    if (clientId.isBlank()) {
      throw new BusinessException(CommonErrorCode.INTERNAL_SERVER_ERROR);
    }

    MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
    form.add("grant_type", "authorization_code");
    form.add("client_id", clientId);
    if (!clientSecret.isBlank()) {
      form.add("client_secret", clientSecret);
    }
    form.add("redirect_uri", redirectUris.resolve(redirectUri));
    form.add("code", authorizationCode);
    form.add("code_verifier", codeVerifier);
    JsonNode token = httpClient.postForm(TOKEN_URL, form);
    JsonNode accessToken = token.path("access_token");
    if (!accessToken.isTextual() || accessToken.asText().isBlank()) {
      throw new BusinessException(CommonErrorCode.INTERNAL_SERVER_ERROR);
    }
    return accessToken.asText();
  }

  private Identity fetchProfile(String accessToken) {
    JsonNode profile = httpClient.getProfile(PROFILE_URL, accessToken);
    JsonNode sub = profile.path("sub");

    if (!sub.isTextual() || sub.asText().isBlank()) {
      throw new BusinessException(CommonErrorCode.INTERNAL_SERVER_ERROR);
    }

    JsonNode verified = profile.path("email_verified");
    return Identity.fromEmailClaim(
        sub.asText(),
        profile.path("email"),
        verified.isBoolean() && verified.booleanValue(),
        verified.isBoolean() && !verified.booleanValue());
  }
}
