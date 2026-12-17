package demo;

import org.springframework.boot.SpringApplication;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

@Configuration(proxyBeanMethods = false)
@Import(GreetingService.class)
public class Demo {

    @org.springframework.context.annotation.Profile("duplicate")
    @org.springframework.context.annotation.Bean
    public GreetingService secondGreeting() {
        return new GreetingService();
    }

    /**
     * args 为 Spring Boot 启动参数。
     */
    public static void main(String[] args) throws InterruptedException {
        SpringApplication.run(Demo.class, args);
        System.out.println("示例已就绪，PID " + ProcessHandle.current().pid());
        new java.util.concurrent.CountDownLatch(1).await();
    }
}
