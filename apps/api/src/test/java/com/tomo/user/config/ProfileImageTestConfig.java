package com.tomo.user.config;

import static org.mockito.Mockito.mock;

import com.tomo.integration.storage.ProfileImageClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

@Configuration(proxyBeanMethods = false)
@Profile("test & !prod")
class ProfileImageTestConfig {
  @Bean
  ProfileImageClient testProfileImageClient() {
    return mock(ProfileImageClient.class);
  }
}
