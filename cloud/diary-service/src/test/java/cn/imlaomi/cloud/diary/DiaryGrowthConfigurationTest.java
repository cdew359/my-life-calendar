package cn.imlaomi.cloud.diary;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import cn.imlaomi.cloud.diary.dao.DiarySearchDao;
import cn.imlaomi.cloud.diary.service.IndexWorker;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/** 未配置成长密钥的完整日记启动兼容验证，不启用后台索引或访问外部服务。 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
        "spring.config.location=classpath:/diary-growth-test.yml",
        "spring.datasource.url=jdbc:h2:mem:diary-growth-unconfigured;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "GROWTH_BRIDGE_SECRET=",
    }
)
class DiaryGrowthConfigurationTest {

    @LocalServerPort
    int port;

    @MockitoBean
    DiarySearchDao search;

    @MockitoBean
    IndexWorker indexing;

    /** 旧服务可启动，但不能在缺少独立成长密钥时开放内部统计。 */
    @Test
    void startsButRefusesUnconfiguredGrowthAccess() throws Exception {
        var response = HttpClient.newHttpClient().send(
            HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + port + "/internal/growth/diary-progress")
            )
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{}"))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertThat(response.statusCode()).isEqualTo(503);
        verifyNoInteractions(search);
    }
}
