package app.whereuat;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class WhereuatBackendApplication {

    public static void main(String[] args) {
        SpringApplication.run(WhereuatBackendApplication.class, args);
    }

}
