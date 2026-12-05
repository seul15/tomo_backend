package com.tomo.integration.messaging;

import com.google.auth.oauth2.GoogleCredentials;
import com.google.firebase.FirebaseApp;
import com.google.firebase.FirebaseOptions;
import com.google.firebase.messaging.FirebaseMessaging;
import java.io.IOException;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 환경별 Firebase Admin 연결을 구성한다. 비밀값은 ADC를 통해 외부에서 주입한다. */
@Configuration(proxyBeanMethods = false)
public class FcmConfiguration {
  private static final Logger LOG = LoggerFactory.getLogger(FcmConfiguration.class);
  private static final int TIMEOUT_MILLIS = 5000;

  /**
   * 프로젝트 ID가 없는 환경에서는 푸시를 비활성화한다. 초기화 오류도 일반 알림 기능을 중단시키지 않는다.
   *
   * @param projectId Firebase 프로젝트 ID
   * @return FCM 클라이언트
   */
  @Bean(destroyMethod = "close")
  public FcmClient fcmClient(@Value("${tomo.push.firebase.project-id:}") String projectId) {
    if (projectId.isBlank()) {
      LOG.info("Firebase 프로젝트 미설정. 브라우저 푸시 비활성화");
      return new FcmClient(null, () -> {});
    }
    FirebaseApp app = null;
    try {
      FirebaseOptions options =
          FirebaseOptions.builder()
              .setCredentials(GoogleCredentials.getApplicationDefault())
              .setProjectId(projectId)
              .setConnectTimeout(TIMEOUT_MILLIS)
              .setReadTimeout(TIMEOUT_MILLIS)
              .setWriteTimeout(TIMEOUT_MILLIS)
              .build();
      app = FirebaseApp.initializeApp(options, "tomo-push-" + UUID.randomUUID());
      FirebaseMessaging messaging = FirebaseMessaging.getInstance(app);
      return new FcmClient(messaging, app::delete);
    } catch (IOException | RuntimeException exception) {
      if (app != null) {
        try {
          app.delete();
        } catch (RuntimeException cleanupFailure) {
          LOG.warn(
              "Firebase 초기화 실패 후 연결 정리 실패. type={}", cleanupFailure.getClass().getSimpleName());
        }
      }
      // 인증 파일 경로·SDK 메시지 등 민감 정보가 로그에 노출되지 않도록 예외 종류만 기록한다.
      LOG.error("Firebase 초기화 실패. 브라우저 푸시 비활성화. type={}", exception.getClass().getSimpleName());
      return new FcmClient(null, () -> {});
    }
  }
}
