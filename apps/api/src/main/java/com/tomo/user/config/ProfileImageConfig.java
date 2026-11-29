package com.tomo.user.config;

import com.tomo.integration.storage.CloudinaryProfileImageClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Cloudinary 설정을 API 실행 모듈에서 주입하여 SDK 연동 모듈의 Spring 의존을 막는다. */
@Configuration(proxyBeanMethods = false)
public class ProfileImageConfig {

  /**
   * 외부 저장소 연동을 구성한다. 비밀키는 코드나 로그에 저장하지 않는다.
   *
   * @param cloudName Cloudinary cloud name
   * @param apiKey Cloudinary API key
   * @param apiSecret Cloudinary API secret
   * @return Cloudinary 프로필 이미지 연동
   */
  @Bean
  public CloudinaryProfileImageClient cloudinaryProfileImageClient(
      @Value("${tomo.profile.cloudinary.cloud-name}") String cloudName,
      @Value("${tomo.profile.cloudinary.api-key}") String apiKey,
      @Value("${tomo.profile.cloudinary.api-secret}") String apiSecret) {
    return new CloudinaryProfileImageClient(cloudName, apiKey, apiSecret);
  }
}
