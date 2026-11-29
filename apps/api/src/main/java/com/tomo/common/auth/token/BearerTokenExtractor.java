package com.tomo.common.auth.token;

import com.tomo.common.exception.BusinessException;
import com.tomo.common.exception.ErrorCode;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 공개 진입점에서 사용하는 Bearer Token 헤더 형식을 공통으로 검증한다. */
public final class BearerTokenExtractor {
  private static final Pattern PATTERN = Pattern.compile("(?i)^Bearer[ \\t]+([^ \\t]+)[ \\t]*$");

  private BearerTokenExtractor() {}

  /**
   * Authorization 헤더에서 Bearer 접두사를 제거해 토큰 원문을 추출한다.
   *
   * @param authorization 요청 Authorization 헤더
   * @param errorCode 누락·형식 오류에 대응하는 인증 오류
   * @return Bearer 접두사를 제거한 토큰 문자열
   * @throws BusinessException 헤더 형식이 올바르지 않은 경우
   */
  public static String require(String authorization, ErrorCode errorCode) {
    if (authorization == null) {
      throw new BusinessException(errorCode);
    }
    Matcher matcher = PATTERN.matcher(authorization);
    if (!matcher.matches()) {
      throw new BusinessException(errorCode);
    }
    return matcher.group(1);
  }
}
