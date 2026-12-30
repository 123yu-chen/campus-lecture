package com.wang.lecture;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@EnableScheduling
@SpringBootApplication
public class CampusLectureApplication {

	public static void main(String[] args) {
		SpringApplication.run(CampusLectureApplication.class, args);
	}

}
