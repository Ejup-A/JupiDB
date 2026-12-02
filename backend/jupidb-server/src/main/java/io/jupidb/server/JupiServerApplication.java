package io.jupidb.server;

import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.info.Info;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@EnableConfigurationProperties(JupiServerProperties.class)
@OpenAPIDefinition(info = @Info(
        title = "JupiDB Management & SQL API",
        version = "0.1.0",
        description = "Authoritative REST and management interface for the JupiDB relational database engine."
))
public class JupiServerApplication {
    public static void main(String[] args) {
        SpringApplication.run(JupiServerApplication.class, args);
    }
}
