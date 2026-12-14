package ma.hdra.shared.ratelimit;

import java.util.ArrayList;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/** Story 4.3: per-user limits on every {@code /api/**} handler, by the scope its {@link RateLimited} names. */
@Configuration(proxyBeanMethods = false)
class RateLimitWebConfig implements WebMvcConfigurer {

    private final RateLimiter limiter;

    RateLimitWebConfig(RateLimiter limiter) {
        this.limiter = limiter;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new RateLimitInterceptor(limiter)).addPathPatterns("/api/**");
    }

    /** Once every handler is mapped, a {@link RateLimited} scope with no {@code hdra.rate-limits} entry fails startup. */
    @Bean
    SmartInitializingSingleton rateLimitedScopesCheck(ListableBeanFactory beans) {
        return () -> checkScopes(beans, limiter);
    }

    static void checkScopes(ListableBeanFactory beans, RateLimiter limiter) {
        var unknown = new ArrayList<String>();
        beans.getBeansOfType(RequestMappingHandlerMapping.class)
                .values()
                .forEach(mapping -> mapping.getHandlerMethods().values().forEach(handler -> {
                    var scope = RateLimitInterceptor.scopeOf(handler);
                    if (scope != null && !limiter.hasScope(scope)) {
                        unknown.add(handler.getShortLogMessage() + " -> " + scope);
                    }
                }));
        if (!unknown.isEmpty()) {
            throw new IllegalStateException("@RateLimited names a scope with no hdra.rate-limits entry: " + unknown);
        }
    }
}
