package com.jobx;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;
import org.springframework.scheduling.annotation.EnableScheduling;

// No UserDetailsService: users sign in with Google and JwtAuthenticationFilter
// sets the principal itself. Excluding the auto-configuration also stops Boot
// generating a default password and logging "Using generated security password".
@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
@EnableScheduling
public class JobxApplication {
    public static void main(String[] args) {
        SpringApplication.run(JobxApplication.class, args);
    }
}
