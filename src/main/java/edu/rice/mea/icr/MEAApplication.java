package edu.rice.mea.icr;
// Make Everything Accessible (MEA)
// Testing images from scholarship.rice.edu
// https://scholarship.rice.edu/bitstream/handle/1911/37634/HYC00567.JPG
// https://scholarship.rice.edu/bitstream/handle/1911/78956/wrc05370.pdf
// https://scholarship.rice.edu/bitstream/handle/1911/78778/wrc05165.pdf

import edu.rice.mea.icr.service.DocIntelligenceProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.web.bind.annotation.CrossOrigin;

@SpringBootApplication
@EnableConfigurationProperties({
        DocIntelligenceProperties.class
})
@CrossOrigin(origins = "http://localhost:4200")
public class MEAApplication {

    public static void main(String[] args) {
        SpringApplication.run(MEAApplication.class, args);
    }

}
