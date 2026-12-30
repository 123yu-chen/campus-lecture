package com.wang.lecture.controller;


    import java.util.Map;
    import org.springframework.web.bind.annotation.GetMapping;
    import org.springframework.web.bind.annotation.RequestMapping;
    import org.springframework.web.bind.annotation.RestController;

    @RestController
    @RequestMapping("/api")
public class HelloController {

        @GetMapping("/hello")
        public Map<String,Object> hello(){
            return Map.of("code", 0,"data","ok");
        }
}

