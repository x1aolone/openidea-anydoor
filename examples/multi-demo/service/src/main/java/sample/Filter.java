package sample;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

public class Filter {

    public enum State { READY, DONE }

    public BigDecimal amount;

    public LocalDate day;

    public LocalDateTime created;

    public State state;

    public List<Map<String, Long>> rows;

    public int[] ids;

    public String password;

    public Filter nested;

}
