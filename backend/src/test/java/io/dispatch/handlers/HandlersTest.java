package io.dispatch.handlers;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.net.InetAddress;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;

class HandlersTest {
    private final ObjectMapper json = new ObjectMapper();
    private final BuiltInHandlers handlers = new BuiltInHandlers(json);
    private final JobHandler.Context context = new JobHandler.Context(UUID.randomUUID(), 1);

    @Test void checksumAndWordFrequencyAreDeterministic() throws Exception {
        assertThat(handlers.checksum().execute(json.readTree("{\"text\":\"abc\"}"), context).path("sha256").asText())
                .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
        assertThat(handlers.words().execute(json.readTree("{\"text\":\"Beta alpha beta ALPHA\"}"), context)
                .path("top").get(0).path("word").asText()).isEqualTo("alpha");
    }

    @Test void computesPrimeStatistics() throws Exception {
        var result = handlers.prime().execute(json.readTree("{\"limit\":100}"), context);
        assertThat(result.path("count").asInt()).isEqualTo(25);
        assertThat(result.path("largest").asInt()).isEqualTo(97);
    }

    @Test void parsesQuotedCsvAndGeneratesReport() throws Exception {
        var csv = json.createObjectNode().put("csv", "name,value\n\"two, words\",3\nword,7").put("column", "value");
        assertThat(handlers.csv().execute(csv, context).path("sum").asDouble()).isEqualTo(10);
        var report = handlers.report().execute(json.readTree("{\"title\":\"Sample\",\"values\":[2,4,6]}"), context);
        assertThat(report.path("report").asText()).contains("Mean: 4.0");
    }

    @Test void transformsAndAggregatesData() throws Exception {
        var renamed = handlers.transform().execute(json.readTree("{\"data\":{\"x\":13},\"rename\":{\"x\":\"y\"}}"), context);
        assertThat(renamed.path("y").asInt()).isEqualTo(13);
        assertThat(handlers.aggregation().execute(json.readTree("{\"values\":[2,4,6]}"), context).path("mean").asDouble()).isEqualTo(4);
    }

    @Test void resizesRealPng() throws Exception {
        var source = new java.awt.image.BufferedImage(2, 3, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        var bytes = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(source, "png", bytes);
        var input = json.createObjectNode().put("base64", java.util.Base64.getEncoder().encodeToString(bytes.toByteArray()))
                .put("width", 11).put("height", 7);
        var result = handlers.image().execute(input, context);
        byte[] encoded = java.util.Base64.getDecoder().decode(result.path("base64").asText());
        var resized = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(encoded));
        assertThat(resized.getWidth()).isEqualTo(11);
        assertThat(resized.getHeight()).isEqualTo(7);
    }

    @Test void rejectsOversizeAndClassifiesDemoFailure() throws Exception {
        assertThatThrownBy(() -> handlers.prime().validate(json.readTree("{\"limit\":2147483648}")))
                .isInstanceOf(JobHandler.Rejected.class);
        assertThatThrownBy(() -> handlers.demo().execute(json.readTree("{\"failFirst\":1}"), context))
                .isInstanceOf(JobHandler.Retryable.class);
        assertThatThrownBy(() -> handlers.demo().execute(json.readTree("{\"permanentFailure\":true}"), context))
                .isInstanceOf(JobHandler.Rejected.class);
    }

    @Test void rejectsNonPublicDestinations() throws Exception {
        for (String address : new String[]{"127.0.0.1", "10.2.3.4", "169.254.1.2", "100.64.0.1", "::1", "203.0.113.1", "224.0.0.1"}) {
            assertThat(ApprovedHttpHandler.publicAddress(InetAddress.getByName(address))).as(address).isFalse();
        }
        assertThat(ApprovedHttpHandler.publicAddress(InetAddress.getByName("8.8.8.8"))).isTrue();
    }
}
