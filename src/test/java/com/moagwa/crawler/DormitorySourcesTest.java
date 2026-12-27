package com.moagwa.crawler;

import static org.assertj.core.api.Assertions.assertThat;

import com.moagwa.crawler.domain.CrawlSourceRepository;
import com.moagwa.crawler.parser.BoardParser;
import java.nio.charset.StandardCharsets;
import org.jsoup.Jsoup;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(properties = {"crawler.enabled=false", "crawler.instagram.enabled=false"})
@Transactional
class DormitorySourcesTest {
    @Autowired CrawlSourceRepository sources;
    @Autowired BoardParser parser;

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "dorm_stephen_notice|기숙사 스테파노관, 안드레아관|https://dorm.catholic.ac.kr/dormitory/board/comm_notice.do|DORM_STEPHEN",
        "dorm_stephen_checkin|기숙사 스테파노관, 안드레아관|https://dorm.catholic.ac.kr/dormitory/board/checkin-out_notice1.do|DORM_STEPHEN",
        "dorm_francis_notice|기숙사 프란치스코관|https://dorm.catholic.ac.kr/dormitory/board/comm_notice3.do|DORM_FRANCIS",
        "dorm_francis_checkin|기숙사 프란치스코관|https://dorm.catholic.ac.kr/dormitory/board/checkin-out_notice.do|DORM_FRANCIS"
    })
    void migrationRegistersDormitoryBoardsParsableWithDefaultSelectors(String code, String name, String url, String category)
            throws Exception {
        var source = sources.findByCode(code).orElseThrow();
        assertThat(source.isEnabled()).isTrue();
        assertThat(source.isFirstCrawl()).isTrue();
        assertThat(source.getListUrl()).isEqualTo(url);
        assertThat(source.getDefaultCategory()).isEqualTo(category);
        assertThat(source.getOrganization().getName()).isEqualTo(name);
        assertThat(source.getOrganization().getCollege()).isEqualTo("기숙사");
        assertThat(source.getOrganization().getType().name()).isEqualTo("UNIVERSITY");
        try (var input = getClass().getResourceAsStream("/fixtures/dorm-list.html")) {
            var doc = Jsoup.parse(input, StandardCharsets.UTF_8.name(), url);
            var items = parser.parseList(doc, source);
            assertThat(items).hasSize(3);
            assertThat(items.get(0).externalId()).isEqualTo("278581");
            assertThat(items.get(0).url()).isEqualTo(url + "?mode=view&articleNo=278581");
            assertThat(items.get(0).title()).isNotBlank();
            assertThat(items.get(0).publishedDate()).isNotNull();
        }
    }
}
