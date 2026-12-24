package com.documind.rag;

import java.util.concurrent.TimeUnit;
import org.springframework.ai.openai.http.okhttp.OpenAiHttpClientBuilderCustomizer;
import org.springframework.boot.restclient.RestClientCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;

/**
 * Applies verified HTTP timeout and deadline safeguards to outbound AI clients:
 * <ul>
 *   <li><b>Ollama ({@code RestClient}):</b> adds {@link OverallDeadlineClientHttpRequestInterceptor} so a
 *       continuously trickling response cannot keep a request open past {@code documind.ai.http.overall-timeout}.</li>
 *   <li><b>OpenAI (OkHttp via {@code SpringAiOpenAiHttpClient}):</b> enforces {@code connectTimeout} inside an
 *       OkHttp application interceptor because {@code SpringAiOpenAiHttpClient.newCall} overwrites the builder's
 *       connect timeout with {@code RequestOptions}'s {@code Timeout.connect()}, which defaults to 60 seconds.</li>
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
public class AiHttpClientConfiguration {

    @Bean(destroyMethod = "close")
    OverallDeadlineClientHttpRequestInterceptor overallDeadlineClientHttpRequestInterceptor(
            AiHttpProperties httpProperties) {
        return new OverallDeadlineClientHttpRequestInterceptor(httpProperties.overallTimeout());
    }

    @Bean
    RestClientCustomizer overallDeadlineRestClientCustomizer(
            OverallDeadlineClientHttpRequestInterceptor interceptor) {
        return builder -> builder.requestInterceptor(interceptor);
    }

    @Bean
    @Order(Ordered.HIGHEST_PRECEDENCE)
    OpenAiHttpClientBuilderCustomizer openAiConnectTimeoutCustomizer(AiHttpProperties httpProperties) {
        int connectMillis = Math.toIntExact(httpProperties.connectTimeout().toMillis());
        return builder -> builder.interceptor(chain ->
                chain.withConnectTimeout(connectMillis, TimeUnit.MILLISECONDS).proceed(chain.request()));
    }
}
