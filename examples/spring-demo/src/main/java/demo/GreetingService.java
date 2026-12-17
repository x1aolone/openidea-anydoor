package demo;

import org.springframework.stereotype.Service;

@Service
public class GreetingService {

    /**
     * name 为问候对象。
     */
    public String greet(String name) {
        return "Hello, " + name;
    }

    public String ping() {
        return "pong";
    }

    /**
     * count 是要显示的整数。
     */
    public String greet(int count) {
        return "Count " + count;
    }

    public void fail() {
        throw new IllegalStateException("示例异常");
    }
}
