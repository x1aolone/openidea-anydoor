package anydoor;

import com.google.gson.JsonParser;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import demo.Input;

/**
 * 无外部进程或业务依赖的参数、源码和展示检查。
 */
public class Checks {

    /**
     * args 不使用，检查由 -ea 启用。
     */
    public static void main(String[] args) throws Exception {
        var text = "package demo; import java.util.List; public class Sample {public void go(){} public void go(List<Long> items, int[] ids){} }";
        var method = Source.locate(text, text.lastIndexOf("go"));
        assert method.names().equals(List.of("items", "ids"));
        assert method.types().equals(List.of("java.util.List", "int[]"));
        assert Source.locate(text, text.indexOf("go")).types().isEmpty();
        var json = JsonParser.parseString("{\"items\":[{\"x\":9223372036854775807}],\"amount\":2.1500,\"date\":\"2024-02-29\",\"accessToken\":\"hidden\"}");
        var input = (Input) Values.convert(Input.class, json, "input");
        assert input.items.get(0).get("x") == Long.MAX_VALUE;
        assert input.amount.equals(new BigDecimal("2.1500"));
        assert input.date.equals(LocalDate.of(2024, 2, 29));
        input.next = input;
        var output = new Values().display(input, 0).toString();
        assert output.contains("循环") && !output.contains("hidden");
        for (var bad : List.of("{\"date\":\"2025-02-29\"}", "{\"items\":[{\"x\":9223372036854775808}]}", "{\"@type\":\"java.lang.Runtime\"}")) {
            try {
                Values.convert(Input.class, JsonParser.parseString(bad), "input");
                throw new AssertionError("应拒绝错误输入");
            } catch (Values.Binding failure) {
                assert failure.getMessage().startsWith("input");
            }
        }
        var receipt = JsonParser.parseString("{\"resultText\":\"仅当前面板可见\"}").getAsJsonObject();
        Receipt.seal(receipt, "first");
        assert !receipt.toString().contains("仅当前面板可见");
        try {
            Receipt.open(receipt.deepCopy(), "next");
            throw new AssertionError("新面板不能恢复旧结果");
        } catch (javax.crypto.AEADBadTagException expected) {
            assert receipt.has("sealed");
        }
        Receipt.open(receipt, "first");
        assert receipt.get("resultText").getAsString().equals("仅当前面板可见");
        System.out.println("Java 源码、参数与结果断言通过");
    }

}
