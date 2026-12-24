package com.tomo.user.client;

import com.tomo.common.exception.BusinessException;
import com.tomo.common.exception.CommonErrorCode;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

/** 제공자별 로그인과 탈퇴 재인증에 사용할 Redirect URI를 검증한다. */
final class SocialRedirectUriAllowlist {
  private final Set<String> allowedUris;

  /**
   * 서버 설정에서 공백과 중복을 제거해 허용 목록을 구성한다.
   *
   * @param configuredUris 쉼표로 구분한 전체 URI 목록
   */
  SocialRedirectUriAllowlist(String configuredUris) {
    allowedUris =
        Arrays.stream(configuredUris.split(","))
            .map(String::strip)
            .filter(uri -> !uri.isEmpty())
            .collect(Collectors.toUnmodifiableSet());
  }

  /**
   * 기존 클라이언트의 요청은 허용 URI가 하나인 경우에만 기본값을 적용한다.
   *
   * @param redirectUri 인가 요청에 사용한 URI 또는 미전달 시 null
   * @return 토큰 교환에 사용할 URI
   * @throws BusinessException 서버 설정이 비었거나 요청 URI가 허용되지 않은 경우
   */
  String resolve(String redirectUri) {
    if (allowedUris.isEmpty()) {
      throw new BusinessException(CommonErrorCode.INTERNAL_SERVER_ERROR);
    }
    if (redirectUri == null && allowedUris.size() == 1) {
      return allowedUris.iterator().next();
    }
    if (redirectUri == null || !allowedUris.contains(redirectUri)) {
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }
    return redirectUri;
  }
}
