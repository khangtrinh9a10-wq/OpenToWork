package com.donateguard.common.config;

import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

@Configuration
public class RestClientConfig {

    @Bean
    public RestClient aiWorkerRestClient(
            JsonMapper jsonMapper,
            @Value("${app.ai-worker.base-url}") String baseUrl,
            @Value("${app.ai-worker.connect-timeout-ms:2000}") int connectTimeoutMs,
            @Value("${app.ai-worker.read-timeout-ms:8000}") int readTimeoutMs) {
        // Hard timeout cascade: Frontend 12s > Backend 8s > AI Worker Gemini 6s
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofMillis(connectTimeoutMs));
        factory.setReadTimeout(Duration.ofMillis(readTimeoutMs));
        return RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(factory)
                .configureMessageConverters(converters ->
                        converters.withJsonConverter(new JacksonJsonHttpMessageConverter(jsonMapper)))
                .build();
    }
}
