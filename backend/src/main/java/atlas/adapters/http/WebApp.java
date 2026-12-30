package atlas.adapters.http;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Serves the built browser app, if the jar has one. Its own router handles the paths below /books. */
@Configuration(proxyBeanMethods = false)
class WebApp implements WebMvcConfigurer {
  @Override
  public void addViewControllers(ViewControllerRegistry registry) {
    for (String path : new String[] {"/", "/books", "/books/**"}) {
      registry.addViewController(path).setViewName("forward:/index.html");
    }
  }
}
