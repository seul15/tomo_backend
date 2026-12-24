package com.tomo.common.openapi;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tomo.common.response.ErrorResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.models.OpenAPI;
import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.multipart.MultipartFile;

class OpenApiDocsConventionTest {

  private static final List<String> REQUIRED_SECTIONS =
      List.of("### 요청 조건", "### 처리 기준", "### 응답 및 프론트 연동", "### 오류 코드");

  private static final Pattern MULTI_SENTENCE_LINE = Pattern.compile("다\\..*다\\.");

  private static final Pattern PERIOD_SPLIT_DESCRIPTION =
      Pattern.compile("(?<!\\d)\\.\\s+[가-힣A-Za-z0-9`]");

  private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

  private static final List<JavaClass> PRODUCTION_CLASSES =
      new ClassFileImporter()
              .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
              .importPackages("com.tomo")
              .stream()
              .sorted(Comparator.comparing(JavaClass::getName))
              .toList();

  private static final List<Class<?>> API_DOCS_INTERFACES =
      PRODUCTION_CLASSES.stream()
          .filter(JavaClass::isInterface)
          .filter(javaClass -> javaClass.getSimpleName().endsWith("ApiDocs"))
          .<Class<?>>map(JavaClass::reflect)
          .toList();

  private static final List<Class<?>> DTO_TYPES =
      PRODUCTION_CLASSES.stream()
          .filter(
              javaClass ->
                  javaClass.getPackageName().endsWith(".dto.request")
                      || javaClass.getPackageName().endsWith(".dto.response"))
          .filter(
              javaClass ->
                  javaClass.getSimpleName().endsWith("Request")
                      || javaClass.getSimpleName().endsWith("Response"))
          .<Class<?>>map(JavaClass::reflect)
          .toList();

  @Test
  @DisplayName("OpenApiConfig의 공통 설명과 태그 정의는 모든 ApiDocs 인터페이스의 @Tag와 일치한다")
  void matchesOpenApiConfigTagsWithAllApiDocs() {
    // given
    OpenApiConfig config = new OpenApiConfig();

    // when
    OpenAPI openApi = config.tomoOpenApi();
    Map<String, String> configuredTags = new LinkedHashMap<>();
    for (io.swagger.v3.oas.models.tags.Tag tag : openApi.getTags()) {
      configuredTags.put(tag.getName(), tag.getDescription());
    }
    Map<String, String> interfaceTags = new LinkedHashMap<>();
    for (Class<?> apiDocs : API_DOCS_INTERFACES) {
      Tag tag = apiDocs.getAnnotation(Tag.class);
      assertThat(tag).as(apiDocs.getSimpleName()).isNotNull();
      interfaceTags.put(tag.name(), tag.description());
    }

    // then
    assertThat(API_DOCS_INTERFACES).isNotEmpty();
    assertThat(openApi.getInfo().getTitle()).isEqualTo("TOMO API");
    assertThat(openApi.getInfo().getDescription())
        .contains("### 공통 규격", "### 인증 방식", "### 공통 응답 형식");
    assertThat(interfaceTags).isEqualTo(configuredTags);
  }

  @Test
  @DisplayName("모든 ApiDocs의 @Operation 설명은 도입 문장과 표준 4개 섹션 양식을 따르고 한 줄에 문장을 중복 종결하지 않는다")
  void followsStandardOperationDescriptionFormat() {
    // given
    List<String> violations = new ArrayList<>();

    // when
    for (Class<?> apiDocs : API_DOCS_INTERFACES) {
      Method[] methods = apiDocs.getDeclaredMethods();
      List<Method> operationMethods =
          List.of(methods).stream()
              .filter(method -> method.isAnnotationPresent(Operation.class))
              .toList();
      if (operationMethods.isEmpty()) {
        violations.add(apiDocs.getSimpleName() + ": @Operation 메서드 없음");
      }
      for (Method method : operationMethods) {
        String label = apiDocs.getSimpleName() + "#" + method.getName();
        Operation operation = method.getAnnotation(Operation.class);
        if (operation.summary().isBlank()) {
          violations.add(label + ": summary 누락");
        }
        String description = operation.description();
        List<String> lines = description.lines().toList();
        String firstNonBlank =
            lines.stream().map(String::trim).filter(line -> !line.isEmpty()).findFirst().orElse("");
        if (firstNonBlank.isEmpty() || firstNonBlank.startsWith("###")) {
          violations.add(label + ": 도입 한 줄 요약 누락");
        }
        List<String> headings = new ArrayList<>();
        boolean inCodeBlock = false;
        for (String rawLine : lines) {
          String trimmed = rawLine.trim();
          if (trimmed.startsWith("```")) {
            inCodeBlock = !inCodeBlock;
            continue;
          }
          if (inCodeBlock) {
            continue;
          }
          if (trimmed.startsWith("### ")) {
            headings.add(trimmed);
          }
          if (MULTI_SENTENCE_LINE.matcher(trimmed).find()) {
            violations.add(label + ": 한 줄에 '다.' 중복 -> " + trimmed);
          }
        }
        if (!REQUIRED_SECTIONS.equals(headings)) {
          violations.add(label + ": 섹션 불일치 -> " + headings);
        }
      }
    }

    // then
    assertThat(violations).isEmpty();
  }

  @Test
  @DisplayName("JSON 요청 본문을 받는 모든 ApiDocs 메서드는 @RequestBody 스키마·예시를 갖추고 모든 @Parameter에 설명이 있다")
  void followsRequestBodyAndParameterDocumentationContract() {
    // given
    List<String> violations = new ArrayList<>();

    // when
    for (Class<?> apiDocs : API_DOCS_INTERFACES) {
      for (Method method : apiDocs.getDeclaredMethods()) {
        if (!method.isAnnotationPresent(Operation.class)) {
          continue;
        }
        String label = apiDocs.getSimpleName() + "#" + method.getName();
        boolean isMultipart = false;
        Class<?> jsonRequestType = null;
        for (java.lang.reflect.Parameter parameter : method.getParameters()) {
          Parameter parameterAnnotation = parameter.getAnnotation(Parameter.class);
          if (parameterAnnotation != null && !parameterAnnotation.hidden()) {
            if (parameterAnnotation.description().isBlank()) {
              violations.add(label + "(" + parameter.getName() + "): @Parameter description 누락");
            } else if (hasPeriodSplitLine(parameterAnnotation.description())) {
              violations.add(
                  label
                      + "("
                      + parameter.getName()
                      + "): @Parameter description은 마침표로 문장을 잇지 않고 글머리 기호로 정리 필요");
            }
          }
          if (parameter.getType() == MultipartFile.class) {
            isMultipart = true;
          }
          if (parameter.getType().getPackageName().endsWith(".dto.request")) {
            jsonRequestType = parameter.getType();
          }
        }
        if (jsonRequestType != null && !isMultipart) {
          Operation operation = method.getAnnotation(Operation.class);
          RequestBody requestBody = operation.requestBody();
          if (requestBody.description().isBlank()) {
            violations.add(label + ": @RequestBody description 누락");
          }
          if (requestBody.content().length == 0) {
            violations.add(label + ": @RequestBody content 누락");
            continue;
          }
          Content content = requestBody.content()[0];
          if (content.schema().implementation() != jsonRequestType) {
            violations.add(
                label
                    + ": @RequestBody schema("
                    + content.schema().implementation().getSimpleName()
                    + ") != "
                    + jsonRequestType.getSimpleName());
          }
          if (content.examples().length == 0) {
            violations.add(label + ": @RequestBody @ExampleObject 예시 누락");
          }
          for (ExampleObject example : content.examples()) {
            try {
              OBJECT_MAPPER.readTree(example.value());
            } catch (Exception exception) {
              violations.add(label + ": @RequestBody JSON 예시 파싱 실패 -> " + exception.getMessage());
            }
          }
        }
      }
    }

    // then
    assertThat(violations).isEmpty();
  }

  @Test
  @DisplayName("모든 Request·Response DTO와 중첩 레코드는 @Schema 설명·requiredMode와 UTC 예시 규격을 따른다")
  void followsRequestAndResponseDtoSchemaContract() {
    // given
    List<String> violations = new ArrayList<>();

    // when
    assertThat(DTO_TYPES).isNotEmpty();
    for (Class<?> dtoType : DTO_TYPES) {
      Schema typeSchema = dtoType.getAnnotation(Schema.class);
      if (typeSchema == null || typeSchema.description().isBlank()) {
        violations.add(dtoType.getSimpleName() + ": 타입 @Schema description 누락");
      } else if (hasPeriodSplitLine(typeSchema.description())) {
        violations.add(
            dtoType.getSimpleName() + ": 타입 @Schema description은 마침표로 문장을 잇지 않고 글머리 기호로 정리 필요");
      }
      if (!dtoType.isRecord()) {
        continue;
      }
      for (RecordComponent component : dtoType.getRecordComponents()) {
        String fieldLabel = dtoType.getSimpleName() + "." + component.getName();
        Schema fieldSchema = findComponentSchema(dtoType, component);
        if (fieldSchema == null) {
          violations.add(fieldLabel + ": @Schema 누락");
          continue;
        }
        if (fieldSchema.hidden()) {
          continue;
        }
        if (fieldSchema.description().isBlank()) {
          violations.add(fieldLabel + ": @Schema description 누락");
        } else if (hasPeriodSplitLine(fieldSchema.description())) {
          violations.add(fieldLabel + ": @Schema description은 마침표로 문장을 잇지 않고 글머리 기호로 정리 필요");
        }
        if (fieldSchema.requiredMode() == Schema.RequiredMode.AUTO) {
          violations.add(fieldLabel + ": @Schema requiredMode 명시 필요");
        }
        if (fieldSchema.example().contains("+09:00")) {
          violations.add(fieldLabel + ": example에 +09:00 대신 UTC(Z) 형식 사용 필요");
        }
      }
    }

    // then
    assertThat(violations).isEmpty();
  }

  @Test
  @DisplayName("모든 ApiDocs의 응답 예시는 유효한 JSON과 통일된 UTC meta 및 오류 응답 계약을 따른다")
  void followsStandardResponseExampleContract() {
    // given
    List<String> violations = new ArrayList<>();

    // when
    for (Class<?> apiDocs : API_DOCS_INTERFACES) {
      for (Method method : apiDocs.getDeclaredMethods()) {
        if (!method.isAnnotationPresent(Operation.class)) {
          continue;
        }
        String label = apiDocs.getSimpleName() + "#" + method.getName();
        ApiResponses apiResponses = method.getAnnotation(ApiResponses.class);
        if (apiResponses == null || apiResponses.value().length == 0) {
          violations.add(label + ": @ApiResponses 누락");
          continue;
        }
        for (ApiResponse response : apiResponses.value()) {
          String code = response.responseCode();
          boolean isSuccess = code.startsWith("2");
          if (isSuccess && !response.useReturnTypeSchema()) {
            violations.add(label + "[" + code + "]: useReturnTypeSchema=true 필요");
          }
          for (Content content : response.content()) {
            if (!isSuccess && content.schema().implementation() != ErrorResponse.class) {
              violations.add(label + "[" + code + "]: ErrorResponse 스키마 누락");
            }
            for (ExampleObject example : content.examples()) {
              validateExample(label, code, isSuccess, example, violations);
            }
          }
        }
      }
    }

    // then
    assertThat(violations).isEmpty();
  }

  private static boolean hasPeriodSplitLine(String description) {
    return description
        .lines()
        .map(String::trim)
        .anyMatch(
            line ->
                MULTI_SENTENCE_LINE.matcher(line).find()
                    || PERIOD_SPLIT_DESCRIPTION.matcher(line).find());
  }

  private static Schema findComponentSchema(Class<?> dtoType, RecordComponent component) {
    Schema direct = component.getAnnotation(Schema.class);
    if (direct != null) {
      return direct;
    }
    Schema accessor = component.getAccessor().getAnnotation(Schema.class);
    if (accessor != null) {
      return accessor;
    }
    try {
      return dtoType.getDeclaredField(component.getName()).getAnnotation(Schema.class);
    } catch (NoSuchFieldException exception) {
      return null;
    }
  }

  private static void validateExample(
      String label,
      String statusCode,
      boolean isSuccess,
      ExampleObject example,
      List<String> violations) {
    String exampleLabel = label + "[" + statusCode + "/" + example.name() + "]";
    try {
      JsonNode root = OBJECT_MAPPER.readTree(example.value());
      if (root.path("success").booleanValue() != isSuccess) {
        violations.add(exampleLabel + ": success 값 불일치");
      }
      JsonNode meta = root.path("meta");
      if (!"req_01J9ABCDEF".equals(meta.path("requestId").asText())) {
        violations.add(exampleLabel + ": meta.requestId는 req_01J9ABCDEF여야 함");
      }
      String timestamp = meta.path("timestamp").asText();
      if (!timestamp.endsWith("Z")) {
        violations.add(exampleLabel + ": meta.timestamp는 UTC(Z) 형식이어야 함 -> " + timestamp);
      } else {
        Instant.parse(timestamp);
      }
      if (!isSuccess) {
        String errorCode = root.path("error").path("code").asText();
        String errorMessage = root.path("error").path("message").asText();
        if (errorCode.isBlank() || errorMessage.isBlank()) {
          violations.add(exampleLabel + ": error.code 또는 error.message 누락");
        }
        if (!errorCode.equals(example.name())) {
          violations.add(
              exampleLabel + ": @ExampleObject name(" + example.name() + ") != " + errorCode);
        }
      }
    } catch (Exception exception) {
      violations.add(exampleLabel + ": JSON 또는 timestamp 파싱 실패 -> " + exception.getMessage());
    }
  }
}
