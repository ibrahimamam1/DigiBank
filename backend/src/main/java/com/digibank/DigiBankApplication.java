package com.digibank;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * Entry point for the DigiBank modular monolith backend.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class DigiBankApplication {

    public static void main(String[] args) {
        SpringApplication.run(DigiBankApplication.class, args);
    }
}
