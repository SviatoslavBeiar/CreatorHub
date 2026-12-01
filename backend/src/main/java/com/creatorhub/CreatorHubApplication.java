package com.creatorhub;

import com.creatorhub.auth.security.AuthSettings;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;
import org.springframework.core.env.Profiles;

@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
@EnableConfigurationProperties(AuthSettings.class)
public class CreatorHubApplication {

    public static void main(String[] args) {
        var application = SpringApplication.run(CreatorHubApplication.class, args);
        if (application.getEnvironment().acceptsProfiles(Profiles.of("admin-bootstrap"))) {
            application.close();
        }
    }
}
