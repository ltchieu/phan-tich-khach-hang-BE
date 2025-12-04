package com.example.customer_analysis;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class CustomerAnalysisApplication {

	public static void main(String[] args) {
		// Fix Hadoop configuration for Windows
		System.setProperty("hadoop.home.dir", System.getProperty("user.dir"));
		
		SpringApplication.run(CustomerAnalysisApplication.class, args);
	}
}