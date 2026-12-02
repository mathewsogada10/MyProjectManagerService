package com.projectmanager;

import java.time.Clock;
import java.util.Arrays;
import com.projectmanager.utilities.OwnerPasswordResetCommand;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
public class ProjectFinanceApplication {
    public static void main(String[] args) {
        if (Arrays.asList(args).contains("--reset-owner-password")) {
            var console = System.console();
            if (console == null) {
                throw new IllegalStateException("Administrator reset requires an interactive terminal (docker run --rm -it); passwords are never accepted as arguments");
            }
            var application = new SpringApplication(ProjectFinanceApplication.class);
            application.setWebApplicationType(WebApplicationType.NONE);
            try (var context = application.run(args)) {
                context.getBean(OwnerPasswordResetCommand.class).run(console);
            }
        } else {
            SpringApplication.run(ProjectFinanceApplication.class, args);
        }
    }

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }
}
