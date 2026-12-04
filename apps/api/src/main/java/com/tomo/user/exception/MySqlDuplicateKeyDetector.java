package com.tomo.user.exception;

import java.sql.SQLException;

/** 회원 저장 과정에서 발생한 MySQL 중복 키 오류를 판별한다. */
public final class MySqlDuplicateKeyDetector {
  private static final int MYSQL_DUPLICATE_KEY_ERROR_CODE = 1062;

  private MySqlDuplicateKeyDetector() {}

  /**
   * 예외의 원인 체인에서 MySQL 중복 키 오류를 확인한다.
   *
   * <p>다른 데이터 무결성 오류를 중복 요청으로 잘못 처리하지 않도록 MySQL 오류 번호 1062만 검사한다. 반환된 판별 결과에 대한 업무 오류 코드는 호출하는
   * 서비스에서 결정한다.
   *
   * @param exception 데이터베이스 예외
   * @return 원인 체인에 MySQL 중복 키 오류가 있으면 true
   */
  public static boolean isDuplicateKey(Throwable exception) {
    Throwable cause = exception;
    while (cause != null) {
      if (cause instanceof SQLException sql
          && sql.getErrorCode() == MYSQL_DUPLICATE_KEY_ERROR_CODE) {
        return true;
      }
      cause = cause.getCause();
    }
    return false;
  }
}
