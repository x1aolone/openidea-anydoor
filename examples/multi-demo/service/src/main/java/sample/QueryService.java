package sample;

public class QueryService implements Query {

    /**
     * userId 为示例编号。
     */
    public Long lookup(Long userId) {
        return userId;
    }

    public String lookup() {
        return "无参";
    }

    /**
     * filter 为嵌套参数示例。
     */
    public Filter echo(Filter filter) {
        return filter;
    }

    /**
     * first 和 second 使用相同类型，验证参数顺序及长整数占用两个局部变量槽。
     */
    public long ordered(long first, long second) {
        return first - second;
    }

    public Filter cycle() {
        var filter = new Filter();
        filter.nested = filter;
        return filter;
    }

    public String large() {
        return "示例".repeat(10000);
    }

    /**
     * seconds 为隔离示例的等待秒数。
     */
    public int waitFor(int seconds) throws InterruptedException {
        Thread.sleep(Math.min(90, seconds) * 1000L);
        return seconds;
    }

    public double nonFinite() {
        return Double.NaN;
    }

    public String failure() {
        var cause = new IllegalArgumentException("第 32 行格式错误 password=示例敏感异常正文不得展示");
        var failure = new IllegalStateException("校验失败 Authorization: Bearer demo-private", cause);
        failure.addSuppressed(new RuntimeException("关闭失败 token=demo-hidden"));
        throw failure;
    }

    public void slow() throws InterruptedException {
        Thread.sleep(8000);
    }

}
