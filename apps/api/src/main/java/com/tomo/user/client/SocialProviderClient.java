package com.tomo.user.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.tomo.common.exception.BusinessException;
import com.tomo.user.entity.SocialIdentity;
import com.tomo.user.entity.SocialProvider;

/** 소셜 제공자별 인가 코드 검증 및 계정 연결 해제 계약. */
public interface SocialProviderClient {

  /**
   * 해당 클라이언트가 처리하는 소셜 제공자를 반환한다.
   *
   * @return 소셜 제공자
   */
  SocialProvider getProvider();

  /**
   * 인가 코드를 제공자 토큰으로 교환하고 사용자 식별값을 조회한다.
   *
   * @param authorizationCode 제공자 인가 코드
   * @param codeVerifier Google PKCE 검증값. Kakao에서는 null
   * @param redirectUri 인가 요청에 사용한 전체 URI
   * @return 검증된 제공자 사용자 식별 정보
   */
  Identity authenticateAuthorizationCode(
      String authorizationCode, String codeVerifier, String redirectUri);

  /**
   * 탈퇴용 인가 코드를 검증하고 본인 계정인 경우에만 소셜 연결을 해제한다.
   *
   * @param authorizationCode 탈퇴용 인가 코드
   * @param codeVerifier Google PKCE 검증값. Kakao에서는 null
   * @param expectedProviderSubject 현재 회원에게 연결된 제공자 고유 사용자 ID
   * @param redirectUri 인가 요청에 사용한 전체 URI
   * @throws BusinessException 인증, 계정 일치 또는 연결 해제에 실패한 경우
   */
  void verifyAndDisconnect(
      String authorizationCode,
      String codeVerifier,
      String expectedProviderSubject,
      String redirectUri);

  /**
   * 검증된 소셜 사용자 식별 정보.
   *
   * @param providerSubject 제공자 고유 사용자 ID
   * @param email 제공자가 검증한 이메일. 확인할 수 없으면 null
   * @param clearEmail 기존 이메일의 삭제 여부
   */
  record Identity(String providerSubject, String email, boolean clearEmail) {
    /**
     * 이메일 저장과 삭제 상태가 동시에 지정되지 않도록 검증한다.
     *
     * @param providerSubject 제공자 고유 사용자 ID
     * @param email 검증된 이메일 또는 null
     * @param clearEmail 기존 이메일의 삭제 여부
     * @throws IllegalArgumentException 이메일 저장과 삭제가 동시에 지정된 경우
     */
    public Identity {
      if (email != null && clearEmail) {
        throw new IllegalArgumentException("이메일 저장과 삭제를 동시에 지정할 수 없습니다.");
      }
    }

    /**
     * 제공자의 이메일 응답을 검증하여 동기화할 식별 정보를 생성한다.
     *
     * @param providerSubject 제공자 고유 사용자 ID
     * @param emailClaim 제공자의 이메일 응답 필드
     * @param verified 이메일 저장에 필요한 제공자 검증 조건 충족 여부
     * @param clearEmail 제공자가 명시한 이메일 삭제 여부
     * @return 검증된 소셜 사용자 식별 정보
     */
    static Identity fromEmailClaim(
        String providerSubject, JsonNode emailClaim, boolean verified, boolean clearEmail) {
      if (clearEmail) {
        return new Identity(providerSubject, null, true);
      }

      if (!verified || emailClaim.isMissingNode()) {
        return new Identity(providerSubject, null, false);
      }

      String email = validEmail(emailClaim);
      return new Identity(providerSubject, email, email == null);
    }

    /**
     * 선택 이메일의 저장 가능 여부를 확인한다.
     *
     * @param value 제공자의 이메일 응답 필드
     * @return 저장 가능한 이메일 또는 null
     */
    static String validEmail(JsonNode value) {
      if (!value.isTextual()) {
        return null;
      }
      String email = value.asText();
      int at = email.indexOf('@');
      if (email.length() > SocialIdentity.MAX_EMAIL_LENGTH
          || at <= 0
          || at != email.lastIndexOf('@')
          || at == email.length() - 1
          || email
              .codePoints()
              .anyMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c))) {
        return null;
      }
      return email;
    }
  }
}
