package com.donateguard.scan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpRequest;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.RequestMatcher;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

class AiWorkerClientTest {

    private AiWorkerClient createClient(MockRestServiceServerHolder holder) {
        JsonMapper mapper = JsonMapper.builder()
                .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
                .build();
        RestClient.Builder builder = RestClient.builder()
                .baseUrl("http://127.0.0.1:18000")
                .configureMessageConverters(converters ->
                        converters.withJsonConverter(new JacksonJsonHttpMessageConverter(mapper)));
        holder.server = MockRestServiceServer.bindTo(builder).build();
        return new AiWorkerClient(builder.build());
    }

    private static class MockRestServiceServerHolder {
        MockRestServiceServer server;
    }

    private static String multipartBodyAsUtf8(ClientHttpRequest request) {
        MockClientHttpRequest mockReq = (MockClientHttpRequest) request;
        return new String(mockReq.getBodyAsBytes(), StandardCharsets.UTF_8);
    }

    @Test
    void extractSetsNeedOcrTrueWhenImagesArePresent() {
        MockRestServiceServerHolder holder = new MockRestServiceServerHolder();
        AiWorkerClient client = createClient(holder);

        RequestMatcher hasNeedOcrTrue = request -> {
            String body = multipartBodyAsUtf8(request);
            assertThat(body).contains("name=\"need_ocr\"");
            assertThat(body).contains("true");
            assertThat(body).contains("name=\"images\"");
        };

        holder.server.expect(requestTo("http://127.0.0.1:18000/v1/extract"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(hasNeedOcrTrue)
                .andRespond(withSuccess(
                        "{\"qr_results\":[],\"text_stks\":[],\"normalized_text\":\"\",\"word_2grams\":[],\"image_hashes\":[],\"ocr_extracted_text\":null,\"warnings\":[]}",
                        MediaType.APPLICATION_JSON));

        MockMultipartFile img = new MockMultipartFile("images", "banner.png", "image/png", new byte[] {1, 2, 3, 4});
        client.extract("Hưởng ứng chương trình 65 năm Việt Nam - Cuba", null, List.of(img));
        holder.server.verify();
    }

    @Test
    void extractDoesNotForceNeedOcrWhenNoImagesPresent() {
        MockRestServiceServerHolder holder = new MockRestServiceServerHolder();
        AiWorkerClient client = createClient(holder);

        RequestMatcher noNeedOcrTrue = request -> {
            String body = multipartBodyAsUtf8(request);
            assertThat(body).doesNotContain("name=\"need_ocr\"");
        };

        holder.server.expect(requestTo("http://127.0.0.1:18000/v1/extract"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(noNeedOcrTrue)
                .andRespond(withSuccess(
                        "{\"qr_results\":[],\"text_stks\":[],\"normalized_text\":\"\",\"word_2grams\":[],\"image_hashes\":[],\"ocr_extracted_text\":null,\"warnings\":[]}",
                        MediaType.APPLICATION_JSON));

        client.extract("STK 2022 MB", null, List.of());
        holder.server.verify();
    }
}
