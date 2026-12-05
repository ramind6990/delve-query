package com.rmrx.delvequery;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class DelveQueryApplication {

    public static void main(String[] args) {
        SpringApplication.run(DelveQueryApplication.class, args);
    }
}
