package com.example.customer_analysis.config;

import jakarta.annotation.PostConstruct;
import org.springframework.context.annotation.Configuration;

@Configuration
public class HadoopConfig {

    @PostConstruct
    public void configureHadoop() {
        // Fix Hadoop native library loading issues on Windows
        String os = System.getProperty("os.name").toLowerCase();
        
        if (os.contains("win")) {
            // Set hadoop home to current directory for Windows
            String hadoopHome = System.getProperty("user.dir");
            System.setProperty("hadoop.home.dir", hadoopHome);
            
            // Disable Hadoop native library checks
            System.setProperty("hadoop.native.lib", "false");
            
            // Suppress Hadoop native library warnings
            System.setProperty("org.apache.hadoop.util.NativeCodeLoader", "false");
        }
    }
}
