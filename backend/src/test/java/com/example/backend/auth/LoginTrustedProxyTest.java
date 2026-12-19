package com.example.backend.auth;

import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.tomcat.autoconfigure.servlet.TomcatServletWebServerAutoConfiguration;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;

class LoginTrustedProxyTest {
    @Test
    void directModeUsesConnectionAddress() throws Exception {
        try (ConfigurableApplicationContext server = start("--spring.profiles.active=direct", "--server.address=127.0.0.1")) {
            assertThat(remoteAddress(server, "203.0.113.1")).isEqualTo("127.0.0.1");
        }
    }

    @Test
    void nginxProfileUsesDistinctClientAddressesFromTrustedLoopbackProxy() throws Exception {
        try (ConfigurableApplicationContext server = start("--spring.profiles.active=nginx")) {
            assertThat(server.getEnvironment().getProperty("server.address")).isEqualTo("127.0.0.1");
            assertThat(remoteAddress(server, "203.0.113.1")).isEqualTo("203.0.113.1");
            assertThat(remoteAddress(server, "203.0.113.2")).isEqualTo("203.0.113.2");
        }
    }

    @Test
    void nginxProfileIgnoresHeadersWhenThePeerIsOutsideTheTrustedRange() throws Exception {
        try (ConfigurableApplicationContext server = start("--spring.profiles.active=nginx",
                "--server.tomcat.remoteip.internal-proxies=192.0.2.10/32")) {
            assertThat(remoteAddress(server, "203.0.113.1")).isEqualTo("127.0.0.1");
        }
    }

    private ConfigurableApplicationContext start(String... args) {
        String[] commandLine = Arrays.copyOf(args, args.length + 1);
        commandLine[args.length] = "--server.port=0";
        return new SpringApplicationBuilder(TestApplication.class)
                .properties("spring.main.banner-mode=off")
                .run(commandLine);
    }

    private String remoteAddress(ConfigurableApplicationContext context, String forwardedAddress)
            throws IOException, InterruptedException {
        int port = ((WebServerApplicationContext) context).getWebServer().getPort();
        HttpResponse<String> response = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()
                .send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/remote-address"))
                                .timeout(Duration.ofSeconds(5))
                                .header("X-Forwarded-For", forwardedAddress)
                                .header("X-Forwarded-Proto", "https")
                                .GET().build(),
                        HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        return response.body();
    }

    @TestConfiguration(proxyBeanMethods = false)
    @ImportAutoConfiguration(TomcatServletWebServerAutoConfiguration.class)
    static class TestApplication {
        @Bean
        ServletRegistrationBean<HttpServlet> remoteAddressServlet() {
            return new ServletRegistrationBean<>(new HttpServlet() {
                @Override
                protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
                    response.getWriter().print(request.getRemoteAddr());
                }
            }, "/remote-address");
        }
    }
}
