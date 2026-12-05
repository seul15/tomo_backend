package com.tomo.notification.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/** 푸시 외부 호출이 기존 예약·집중 세션 스케줄러를 지연시키지 않도록 실행 자원을 분리한다. */
@Configuration(proxyBeanMethods = false)
public class NotificationPushConfig {
  /**
   * 제한된 작업자 및 대기열로 푸시를 처리한다. 포화 시 호출 스레드에서 실행하지 않는다.
   *
   * @return 알림 전용 실행 풀
   */
  @Bean(name = "notificationPushExecutor", defaultCandidate = false)
  public ThreadPoolTaskExecutor notificationPushExecutor() {
    ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
    executor.setCorePoolSize(2);
    executor.setMaxPoolSize(2);
    executor.setQueueCapacity(256);
    executor.setThreadNamePrefix("notification-push-");
    executor.setWaitForTasksToCompleteOnShutdown(false);
    return executor;
  }
}
