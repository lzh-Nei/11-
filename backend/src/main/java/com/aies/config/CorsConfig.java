package com.aies.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class CorsConfig implements WebMvcConfigurer {
    private final String[] origins;

    public CorsConfig(@org.springframework.beans.factory.annotation.Value(
            "${aies.allowed-origins:http://localhost:[*],http://127.0.0.1:[*],"
                    + "https://localhost:[*],https://127.0.0.1:[*]}") String[] origins) {
        this.origins = origins.clone();
    }

    public String[] origins() {
        return origins.clone();
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/**")
                .allowedOriginPatterns(origins)
                .allowedMethods("*")
                .allowedHeaders("*")
                .allowCredentials(false);
    }
}
