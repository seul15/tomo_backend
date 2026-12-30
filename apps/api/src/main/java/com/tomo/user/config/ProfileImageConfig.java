package com.tomo.user.config;

import com.tomo.integration.storage.CloudinaryProfileImageClient;
import com.tomo.integration.storage.GcsProfileImageClient;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;

/** 환경별 저장소 설정을 API 실행 모듈에서 주입하여 SDK 연동 모듈의 Spring 의존을 막는다. */
@Configuration(proxyBeanMethods = false)
public class ProfileImageConfig {

  /**
   * 외부 저장소 연동을 구성한다. 비밀키는 코드나 로그에 저장하지 않는다.
   *
   * @param cloudName Cloudinary cloud name
   * @param apiKey Cloudinary API key
   * @param environment 실행 환경과 저장 경로의 일치 여부를 검증할 환경 정보
   * @param folder 사용자 이미지 저장 경로
   * @param apiSecret Cloudinary API secret
   * @return Cloudinary 프로필 이미지 연동
   * @throws IllegalArgumentException 현재 환경의 전용 폴더가 아닌 경우
   */
  @Bean
  @Profile({"local & !dev & !prod & !test", "dev & !local & !prod & !test"})
  public CloudinaryProfileImageClient cloudinaryProfileImageClient(
      @Value("${tomo.profile.cloudinary.cloud-name}") String cloudName,
      @Value("${tomo.profile.cloudinary.api-key}") String apiKey,
      @Value("${tomo.profile.cloudinary.api-secret}") String apiSecret,
      @Value("${tomo.profile.cloudinary.folder}") String folder,
      Environment environment) {
    String expected =
        environment.matchesProfiles("local")
            ? CloudinaryProfileImageClient.LOCAL_FOLDER
            : CloudinaryProfileImageClient.DEV_FOLDER;
    if (!expected.equals(folder)) {
      throw new IllegalArgumentException("현재 환경의 프로필 이미지 경로와 일치하지 않습니다.");
    }
    return new CloudinaryProfileImageClient(cloudName, apiKey, apiSecret, folder);
  }

  /**
   * 운영 버킷과 표시용 URL 정책을 설정한다.
   *
   * @param bucket 프로필 이미지 버킷
   * @param defaultObject 기본 이미지 객체명
   * @param expiration 서명 유효 시간
   * @return GCS 프로필 이미지 연동
   */
  @Bean
  @Profile("prod & !dev & !local & !test")
  public GcsProfileImageClient gcsProfileImageClient(
      @Value("${tomo.profile.gcs.bucket-name}") String bucket,
      @Value("${tomo.profile.gcs.default-profile-object}") String defaultObject,
      @Value("${tomo.profile.gcs.signed-url-expiration}") Duration expiration) {
    return GcsProfileImageClient.create(bucket, defaultObject, expiration);
  }
}
