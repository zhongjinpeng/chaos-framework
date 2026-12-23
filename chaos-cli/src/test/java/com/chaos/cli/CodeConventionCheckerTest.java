package com.chaos.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * {@link CodeConventionChecker} 规则测试：违规写法必须被报出，合规写法与注释中的示例不得误报。
 *
 * @author Michael
 * @since 1.0.0
 */
class CodeConventionCheckerTest {

    @Test
    void shouldRejectPathVariablesAndPathPlaceholders() {
        List<String> issues = CodeConventionChecker.check("OrderController.java", """
                @RestController
                @RequestMapping("/api/orders")
                public class OrderController {
                    @GetMapping("/{orderId}")
                    public OrderResponse detail(@PathVariable Long orderId) { return null; }
                }
                """);

        assertThat(issues).anyMatch(issue -> issue.contains("@PathVariable"))
                .anyMatch(issue -> issue.startsWith("OrderController.java:4 ") && issue.contains("{...}"));
    }

    @Test
    void shouldRejectHttpExchangePathPlaceholders() {
        List<String> issues = CodeConventionChecker.check("OrderClient.java", """
                @HttpExchange("/api/orders")
                public interface OrderClient {
                    @GetExchange("/by-no/{orderNo}")
                    OrderDTO find(String orderNo);
                }
                """);

        assertThat(issues).singleElement().asString().contains("OrderClient.java:3");
    }

    @Test
    void shouldRejectMethodsOtherThanGetAndPost() {
        List<String> issues = CodeConventionChecker.check("C.java", """
                public class C {
                    @PutMapping("/update") void update() { }
                    @DeleteMapping("/delete") void delete() { }
                    @RequestMapping(value = "/patch", method = RequestMethod.PATCH) void patch() { }
                }
                """);

        assertThat(issues).hasSize(3).allMatch(issue -> issue.contains("只允许 GET 与 POST"));
    }

    @Test
    void shouldRejectGetWithMoreThanThreeQueryParameters() {
        List<String> issues = CodeConventionChecker.check("C.java", """
                public class C {
                    @GetMapping("/page")
                    @RequireAccess(action = "order:read", attributes = {@AccessAttribute(name = "a", value = "#a")})
                    public Object page(@RequestParam long current, @RequestParam long size,
                                       @RequestParam String status, @RequestParam String buyerId) { return null; }

                    @GetMapping("/detail")
                    public Object detail(@RequestParam Long id) { return null; }
                }
                """);

        assertThat(issues).singleElement().asString().contains("C.java:2").contains("4 个查询参数");
    }

    @Test
    void shouldRejectAnnotationSqlAndSqlFragments() {
        List<String> issues = CodeConventionChecker.check("PointsMapper.java", """
                import org.apache.ibatis.annotations.Select;
                public interface PointsMapper {
                    @Select("SELECT SUM(points) FROM points_ledger WHERE customer_id = #{customerId}")
                    int sumPoints(Long customerId);
                }
                """);
        List<String> fragments = CodeConventionChecker.check("Repo.java", """
                class Repo { Object find() { return mapper.selectOne(wrapper.eq(Po::getNo, no).last("LIMIT 1")); } }
                """);

        assertThat(issues).singleElement().asString().contains("@Select");
        assertThat(fragments).singleElement().asString().contains("last(\"...\")");
    }

    @Test
    void shouldRejectSpringJdbcUnlessExempted() {
        String source = """
                import org.springframework.jdbc.core.JdbcTemplate;
                %s
                class ReportRepository { JdbcTemplate jdbcTemplate; }
                """;

        assertThat(CodeConventionChecker.check("Report.java", source.formatted("")))
                .singleElement().asString().contains("Report.java:1").contains("16.1");
        assertThat(CodeConventionChecker.check("Report.java",
                source.formatted("// @SuppressWarnings(\"chaos-jdbc\")"))).hasSize(1);
        assertThat(CodeConventionChecker.check("Report.java",
                source.formatted("@SuppressWarnings(\"chaos-jdbc\")"))).isEmpty();
        assertThat(CodeConventionChecker.check("Tx.java",
                "import org.springframework.jdbc.datasource.DataSourceTransactionManager; class Tx {}")).isEmpty();
    }

    @Test
    void shouldAcceptCompliantCodeAndIgnoreComments() {
        List<String> issues = CodeConventionChecker.check("OrderController.java", """
                /**
                 * 示例（注释中的写法不检查）：@GetMapping("/{id}") 与 @PathVariable、last("LIMIT 1")
                 */
                @RestController
                @RequestMapping("/api/orders")
                public class OrderController {
                    // @DeleteMapping("/delete")
                    @GetMapping("/detail")
                    public Object detail(@RequestParam String orderNo) { return "http://example.com/a"; }

                    @PostMapping("/pay")
                    public Object pay(@RequestBody Object request) { return null; }
                }
                """);

        assertThat(issues).isEmpty();
    }
}
