package sample;

/**
 * 不注册 Spring Bean，用于验证静态方法首次加载和重载选择。
 */
public final class StaticAssembler {

    private StaticAssembler() {
        throw new AssertionError("静态调用不应实例化");
    }

    /**
     * first 和 second 为两个宽槽位参数，state 为嵌套枚举。
     */
    public static String format(long first, double second, Filter.State state) {
        return state.name() + ":" + (first - second);
    }

    /**
     * value 为待格式化的文本。
     */
    private static String format(String value) {
        return "private:" + value;
    }

    public static class Row {

        public String name;

    }

    /**
     * row 为嵌套 DTO 示例。
     */
    public static String label(StaticAssembler.Row row) {
        return row.name;
    }

    public static class Base<T> {

        /**
         * 源数据
         */
        public T original;

    }

    public static class Page<T> extends Base<T> {

        /**
         * 当前页的记录
         */
        public java.util.List<T> rows;

    }

    /**
     * page 为带继承和嵌套列表的参数。
     */
    public static String first(Page<Row> page) {
        return page.original.name + ":" + page.rows.get(0).name;
    }

    /**
     * rows 用上界限定元素。
     */
    public static String upper(java.util.List<? extends Row> rows) {
        return rows.get(0).name;
    }

    public static void fail() {
        throw new IllegalArgumentException("静态调用失败");
    }

}
