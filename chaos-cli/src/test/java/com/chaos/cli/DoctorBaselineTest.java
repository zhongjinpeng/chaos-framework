package com.chaos.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link DoctorBaseline} 单元测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class DoctorBaselineTest {

    @TempDir
    Path directory;

    @Test
    void shouldIgnoreLineNumbersAndReportOnlyAdditions() throws Exception {
        Path baseline = directory.resolve("doctor-baseline.txt");
        DoctorBaseline.write(List.of("src/A.java:10 只允许 GET 与 POST", "src/A.java:20 只允许 GET 与 POST",
                "src/B.java:5 禁止路径传参"), baseline);

        List<String> moved = List.of("src/A.java:12 只允许 GET 与 POST", "src/A.java:33 只允许 GET 与 POST");
        assertThat(DoctorBaseline.filterNew(moved, baseline)).isEmpty();
        assertThat(DoctorBaseline.countFixed(moved, baseline)).isOne();

        List<String> added = List.of("src/A.java:1 只允许 GET 与 POST", "src/A.java:2 只允许 GET 与 POST",
                "src/A.java:3 只允许 GET 与 POST", "src/C.java:5 禁止路径传参");
        assertThat(DoctorBaseline.filterNew(added, baseline))
                .containsExactly("src/A.java:3 只允许 GET 与 POST", "src/C.java:5 禁止路径传参");
    }

    @Test
    void doctorShouldPassWithBaselineAndFailOnNewIssues() throws Exception {
        Path project = Files.createDirectory(directory.resolve("app"));
        Files.writeString(project.resolve("pom.xml"),
                "<project><parent><artifactId>chaos-boot-parent</artifactId></parent></project>");
        Path source = Files.createDirectories(project.resolve("src/main/java"));
        Files.writeString(source.resolve("A.java"), "class A { @PutMapping void a() {} }");
        String baseline = directory.resolve("baseline.txt").toString();

        assertThat(run("doctor", "--dir", project.toString())).isOne();
        assertThat(run("doctor", "--dir", project.toString(), "--write-baseline", baseline)).isZero();
        assertThat(run("doctor", "--dir", project.toString(), "--baseline", baseline)).isZero();
        Files.writeString(source.resolve("B.java"), "class B { @DeleteMapping void b() {} }");
        assertThat(run("doctor", "--dir", project.toString(), "--baseline", baseline)).isOne();
        assertThat(run("doctor", "--dir", project.toString(), "--baseline", directory.resolve("none").toString()))
                .as("清单不存在时不能当作通过").isOne();
    }

    @Test
    void shouldSkipRepositoriesCheckedOutIntoHiddenDirectories() throws Exception {
        Path project = Files.createDirectory(directory.resolve(".hidden-parent"));
        Files.writeString(project.resolve("pom.xml"),
                "<project><parent><artifactId>chaos-boot-parent</artifactId></parent></project>");
        String violation = "class A { @PutMapping void a() {} }";
        Files.writeString(Files.createDirectories(project.resolve(".framework/src/main/java")).resolve("A.java"),
                violation);
        assertThat(ProjectDoctor.inspect(project)).isEmpty();
        Files.writeString(Files.createDirectories(project.resolve("src/main/java")).resolve("A.java"), violation);
        assertThat(ProjectDoctor.inspect(project)).as("只看工程内的相对路径").hasSize(1);
    }

    private static int run(String... args) {
        PrintWriter ignored = new PrintWriter(new StringWriter());
        return ChaosCli.execute(args, ignored, ignored);
    }
}
