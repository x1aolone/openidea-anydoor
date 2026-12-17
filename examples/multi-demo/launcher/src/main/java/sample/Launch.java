package sample;

import org.springframework.aop.framework.ProxyFactory;
import org.springframework.context.support.GenericApplicationContext;
import org.aopalliance.intercept.MethodInterceptor;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

public class Launch {

    /**
     * args 可选择 jdk、cglib、duplicate 或 plain。
     */
    public static void main(String[] args) throws Exception {
        var context = new GenericApplicationContext();
        var counter = new AtomicInteger();
        var proxy = new ProxyFactory(new QueryService());
        proxy.setProxyTargetClass("cglib".equals(args[0]));
        proxy.addAdvice((MethodInterceptor) invocation -> {
            System.out.println("切面次数 " + counter.incrementAndGet());
            return invocation.proceed();
        });
        var factory = context.getBeanFactory();
        factory.registerSingleton("query", "plain".equals(args[0]) ? new QueryService() : proxy.getProxy());
        if ("duplicate".equals(args[0])) factory.registerSingleton("second", new QueryService());
        context.refresh();
        System.out.println("示例已就绪 " + ProcessHandle.current().pid());
        new CountDownLatch(1).await();
        context.close();
    }

}
