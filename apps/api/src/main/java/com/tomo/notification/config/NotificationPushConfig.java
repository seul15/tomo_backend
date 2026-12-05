package com.tomo.notification.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/** 알림 예약 처리와 외부 푸시 호출의 실행 자원을 기존 스케줄러로부터 분리한다. */
@Configuration(proxyBeanMethods = false)
public class NotificationPushConfig {
  /**
   * 예약 생성과 만료 정리를 동일한 알림 전용 스레드에서 실행한다.
   *
   * <p>기존 기본 스케줄러는 유지하여 알림의 DB 잠금 대기가 집중 세션 처리에 전파되지 않도록 한다.
   *
   * @return 알림 예약 작업 전용 스케줄러
   */
  @Bean(name = "notificationTaskScheduler", defaultCandidate = false)
  public ThreadPoolTaskScheduler notificationTaskScheduler() {
    ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
    scheduler.setPoolSize(1);
    scheduler.setThreadNamePrefix("notification-scheduler-");
    return scheduler;
  }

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
