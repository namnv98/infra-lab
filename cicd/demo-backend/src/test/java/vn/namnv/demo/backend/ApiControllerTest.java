package vn.namnv.demo.backend;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

class ApiControllerTest {
    private final ApiController api = new ApiController("test-1", "test");

    @Test void helloUsesDemoLib() {
        assertThat(api.hello("nam")).containsEntry("message", "Xin chào, Nam!").containsEntry("version", "test-1");
    }

    @Test void infoReportsEnv() {
        assertThat(api.info()).containsEntry("env", "test").containsKey("hostname");
    }
}

@SpringBootTest
class ContextLoadsTest {
    @Test void contextLoads() {}
}
