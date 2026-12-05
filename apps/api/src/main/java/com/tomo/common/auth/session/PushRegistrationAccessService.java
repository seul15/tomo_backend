package com.tomo.common.auth.session;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

/** 알림 도메인이 유효한 로그인 세션의 푸시 등록 정보를 사용하는 계약. */
public interface PushRegistrationAccessService {
  /**
   * 활성 회원의 만료되지 않은 푸시 등록 정보만 조회한다.
   *
   * @param userId 사용자 ID
   * @return 유효한 등록 정보 목록
   */
  List<Registration> findActiveRegistrations(String userId);

  /**
   * 발송 시점의 등록 정보와 현재 정보가 같을 때만 무효 등록을 해제한다.
   *
   * @param registration 발송에 사용한 등록 스냅샷
   */
  void clearInvalidRegistration(Registration registration);

  /**
   * 만료된 로그인 세션의 푸시 등록 정보만 제한된 건수로 해제한다.
   *
   * @param limit 최대 해제 건수
   * @return 해제된 건수
   */
  int clearExpiredRegistrations(int limit);

  /**
   * 외부 발송에 필요한 불변 등록 정보. FID를 로그에 출력하지 않는다.
   *
   * @param sessionId 로그인 세션 ID
   * @param fid Firebase 설치 ID
   * @param updatedAt 서버에서 기록한 UTC 등록 버전
   */
  record Registration(long sessionId, String fid, LocalDateTime updatedAt) {
    /**
     * 브라우저에 전달할 불투명한 서버 버전으로 변환한다.
     *
     * @return UTC 등록 버전
     */
    public String version() {
      return formatVersion(updatedAt);
    }

    /**
     * API 응답과 푸시 payload가 동일한 형식의 등록 버전을 사용하도록 변환한다.
     *
     * @param updatedAt UTC 등록 변경 시각. 변경 이력이 없으면 null
     * @return 서버 등록 버전. 변경 이력이 없으면 null
     */
    public static String formatVersion(LocalDateTime updatedAt) {
      return updatedAt == null ? null : updatedAt.atOffset(ZoneOffset.UTC).toString();
    }

    /** 민감한 설치 ID를 제외한 진단용 문자열을 반환한다. */
    @Override
    public String toString() {
      return "Registration[sessionId=" + sessionId + ", fid=******]";
    }
  }
}
