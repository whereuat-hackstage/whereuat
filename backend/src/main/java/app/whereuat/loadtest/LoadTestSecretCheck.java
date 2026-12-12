package app.whereuat.loadtest;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Checks the secret before the body is parsed or validated, so callers without it only ever see 401. */
@Configuration
@RequiredArgsConstructor
@ConditionalOnProperty(name = "whereuat.loadtest.enabled", havingValue = "true")
class LoadTestSecretCheck implements WebMvcConfigurer {
    private final LoadTestTokenService tokenService;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new HandlerInterceptor() {
            @Override
            public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
                tokenService.checkSecret(request.getHeader("X-Loadtest-Secret"));
                return true;
            }
        }).addPathPatterns(LoadTestTokenController.PATH);
    }
}
