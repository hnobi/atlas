package atlas.adapters.http;

import atlas.report.Comparison;
import atlas.report.Trace;
import io.swagger.v3.core.converter.ModelConverters;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.servers.Server;
import java.lang.reflect.RecordComponent;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Describes each response field as required unless its record says it can be left out. */
@Configuration(proxyBeanMethods = false)
class OpenApi {
  @Bean
  @SuppressWarnings({"rawtypes", "unchecked"}) // The library declares its schemas without type arguments.
  OpenApiCustomizer requiredFields() {
    return api -> {
      api.setInfo(new Info().title("Atlas").version("v1"));
      api.setServers(List.of(new Server().url("/"))); // The address differs between machines.
      Map<String, Schema> schemas = api.getComponents().getSchemas();
      schemas.putAll(ModelConverters.getInstance(true).readAll(ApiErrors.ErrorView.class));
      ApiResponse error = new ApiResponse().description("Refused or failed").content(new Content().addMediaType(
          "application/json", new MediaType().schema(new Schema<>().$ref("#/components/schemas/ErrorView"))));
      api.getPaths().values().forEach(path -> path.readOperations().forEach(
          operation -> operation.getResponses().addApiResponse("default", error)));
      Stream.of(Views.class, ApiErrors.class, Trace.class, Comparison.class).map(Class::getDeclaredClasses)
          .flatMap(Stream::of).filter(Class::isRecord).forEach(type -> schemas.forEach((name, schema) -> {
            // A generic record appears once for each type it holds, with that type added to its name.
            if (name.equals(type.getSimpleName())
                || type.getTypeParameters().length > 0 && name.startsWith(type.getSimpleName())) {
              schema.setRequired(required(type));
            }
          }));
      for (String name : List.of("RunBody", "CommentBody", "ScenarioBody")) {
        Schema<?> body = schemas.get(name);
        body.setRequired(List.copyOf(body.getProperties().keySet()));
      }
    };
  }

  private static List<String> required(Class<?> type) {
    return Stream.of(type.getRecordComponents())
        .filter(c -> !c.getAnnotatedType().isAnnotationPresent(Nullable.class))
        .map(RecordComponent::getName).sorted().toList();
  }
}
