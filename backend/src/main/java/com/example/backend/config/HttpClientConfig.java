package com.example.backend.config;

import com.example.backend.location.AmapProperties;
import com.example.backend.ai.AiProperties;
import com.example.backend.weather.WeatherProperties;
import com.example.backend.weather.client.OpenMeteoClient;
import lombok.AllArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;

@Configuration
@AllArgsConstructor
public class HttpClientConfig {
    private final WeatherProperties weatherProperties;

    @Bean
    public RestClient.Builder restClientBuilder() {
        // 保持地图、周边查询原有的超时。
        return builder(3, 3);
    }

    @Bean
    public OpenMeteoClient openMeteoClient() {
        return new OpenMeteoClient(builder(weatherProperties.getConnectTimeoutSeconds(),
                weatherProperties.getReadTimeoutSeconds()));
    }

    private RestClient.Builder builder(int connectSeconds, int readSeconds) {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(connectSeconds))
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(Duration.ofSeconds(readSeconds));
        return RestClient.builder().requestFactory(factory);
    }

    /**
     * 高德地图服务使用独立的超时配置，避免修改天气接口的等待时间时影响地图服务。
     */
    @Bean("amapRestClient")
    public RestClient amapRestClient(AmapProperties properties) {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(properties.getConnectTimeoutSeconds()))
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(Duration.ofSeconds(properties.getReadTimeoutSeconds()));
        return RestClient.builder()
                .baseUrl(properties.getBaseUrl())
                .requestFactory(factory)
                .build();
    }

    /** AI 服务使用独立的较长读取超时。 */
    @Bean("deepSeekRestClient")
    public RestClient deepSeekRestClient(AiProperties properties) {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(properties.getConnectTimeoutSeconds()))
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(Duration.ofSeconds(properties.getReadTimeoutSeconds()));
        return RestClient.builder().requestFactory(factory).build();
    }
}
