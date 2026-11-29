package io.dispatch.handlers;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Pattern;

@Configuration(proxyBeanMethods = false)
class BuiltInHandlers {
    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]+");
    private final ObjectMapper json;

    BuiltInHandlers(ObjectMapper json) { this.json = json; }

    @Bean JobHandler transform() {
        return handler("json-transform", input -> {
            if (!input.path("data").isObject()) reject("data must be an object");
            if (!input.path("rename").isObject()) reject("rename must be an object");
            input.path("rename").elements().forEachRemaining(value -> {
                if (!value.isTextual() || value.asText().isBlank() || value.asText().length() > 120) reject("Invalid destination field");
            });
        }, (input, context) -> {
            ObjectNode result = json.createObjectNode();
            var fields = input.path("data").fields();
            while (fields.hasNext()) {
                var field = fields.next();
                String key = input.path("rename").path(field.getKey()).asText(field.getKey());
                if (result.has(key)) reject("Renaming would overwrite a field");
                result.set(key, field.getValue());
            }
            return result;
        });
    }

    @Bean JobHandler csv() {
        return handler("csv", input -> {
            text(input, "csv", 100_000);
            text(input, "column", 120);
        }, (input, context) -> {
            var format = CSVFormat.RFC4180.builder().setHeader().setSkipHeaderRecord(true).get();
            String column = input.path("column").asText();
            try (CSVParser parser = CSVParser.parse(input.path("csv").asText(), format)) {
                if (!parser.getHeaderMap().containsKey(column)) reject("CSV column is missing");
                double sum = 0;
                int count = 0;
                for (var row : parser) {
                    if (++count > 10_000) reject("CSV exceeds 10000 rows");
                    sum += Double.parseDouble(row.get(column));
                    if (!Double.isFinite(sum)) reject("CSV values must yield a finite sum");
                }
                return json.createObjectNode().put("rows", count).put("sum", sum)
                        .put("mean", count == 0 ? 0 : sum / count);
            } catch (IllegalArgumentException | IOException | java.io.UncheckedIOException e) {
                throw new JobHandler.Rejected("CSV data is malformed or contains a nonnumeric value");
            }
        });
    }

    @Bean JobHandler words() {
        return handler("word-frequency", input -> text(input, "text", 100_000), (input, context) -> {
            var frequencies = new HashMap<String, Integer>();
            var matcher = WORD.matcher(input.path("text").asText().toLowerCase(Locale.ROOT));
            int total = 0;
            while (matcher.find()) {
                total++;
                frequencies.merge(matcher.group(), 1, Integer::sum);
            }
            var result = json.createObjectNode().put("words", total).put("distinct", frequencies.size());
            var top = result.putArray("top");
            frequencies.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue(Comparator.reverseOrder())
                    .thenComparing(Map.Entry.comparingByKey())).limit(25).forEach(entry ->
                    top.addObject().put("word", entry.getKey()).put("count", entry.getValue()));
            return result;
        });
    }

    @Bean JobHandler checksum() {
        return handler("sha256", input -> text(input, "text", 100_000), (input, context) -> {
            byte[] bytes = input.path("text").asText().getBytes(StandardCharsets.UTF_8);
            return json.createObjectNode().put("sha256", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)));
        });
    }

    @Bean JobHandler prime() {
        return handler("primes", input -> integer(input, "limit", 2, 2_000_000, null), (input, context) -> {
            int limit = input.path("limit").asInt();
            boolean[] composite = new boolean[limit + 1];
            for (int candidate = 2; candidate * candidate <= limit; candidate++) {
                if (Thread.interrupted()) throw new InterruptedException();
                if (!composite[candidate]) {
                    for (int multiple = candidate * candidate; multiple <= limit; multiple += candidate) composite[multiple] = true;
                }
            }
            int count = 0;
            int largest = 0;
            for (int candidate = 2; candidate <= limit; candidate++) {
                if (!composite[candidate]) {
                    count++;
                    largest = candidate;
                }
            }
            return json.createObjectNode().put("count", count).put("largest", largest);
        });
    }

    @Bean JobHandler aggregation() {
        return handler("aggregate", BuiltInHandlers::numbers, (input, context) -> statistics(input));
    }

    @Bean JobHandler report() {
        return handler("report", input -> {
            text(input, "title", 120);
            numbers(input);
        }, (input, context) -> {
            ObjectNode stats = statistics(input);
            String title = input.path("title").asText().replaceAll("[\\r\\n]+", " ");
            String report = """
                    %s
                    Observations: %d
                    Minimum: %s
                    Maximum: %s
                    Mean: %s
                    """.formatted(title, stats.path("count").asInt(), stats.path("min").asText(),
                    stats.path("max").asText(), stats.path("mean").asText());
            return json.createObjectNode().put("mediaType", "text/plain").put("report", report).set("statistics", stats);
        });
    }

    @Bean JobHandler demo() {
        return handler("demo", input -> {
            integer(input, "delayMs", 0, 120_000, 0);
            integer(input, "failFirst", 0, 10, 0);
            if (input.has("permanentFailure") && !input.path("permanentFailure").isBoolean()) reject("permanentFailure must be boolean");
        }, (input, context) -> {
            Thread.sleep(input.path("delayMs").asInt(0));
            if (input.path("permanentFailure").asBoolean()) reject("Requested permanent demonstration failure");
            if (context.tryNumber() <= input.path("failFirst").asInt(0)) throw new JobHandler.Retryable("Requested transient demonstration failure");
            return json.createObjectNode().put("try", context.tryNumber()).put("jobId", context.jobId().toString());
        });
    }

    @Bean JobHandler image() {
        return handler("image-resize", input -> {
            text(input, "base64", 150_000);
            integer(input, "width", 1, 512, null);
            integer(input, "height", 1, 512, null);
        }, (input, context) -> resize(input));
    }

    private JsonNode resize(JsonNode input) {
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(input.path("base64").asText());
        } catch (IllegalArgumentException e) {
            throw new JobHandler.Rejected("Invalid base64 image");
        }
        int width = input.path("width").asInt();
        int height = input.path("height").asInt();
        try (var stream = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(stream);
            if (!readers.hasNext()) reject("Expected a PNG or JPEG image");
            ImageReader reader = readers.next();
            try {
                if (!reader.getFormatName().matches("(?i)png|jpeg")) reject("Expected a PNG or JPEG image");
                reader.setInput(stream, true, true);
                if (reader.getWidth(0) > 2048 || reader.getHeight(0) > 2048) reject("Source dimensions exceed 2048 pixels");
                BufferedImage resized = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
                Graphics2D graphics = resized.createGraphics();
                try {
                    graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                    graphics.drawImage(reader.read(0), 0, 0, width, height, null);
                } finally {
                    graphics.dispose();
                }
                ByteArrayOutputStream output = new ByteArrayOutputStream();
                try (var encoded = new javax.imageio.stream.MemoryCacheImageOutputStream(output)) {
                    ImageIO.write(resized, "png", encoded);
                }
                if (output.size() > 130_000) reject("Resized image exceeds output limit");
                return json.createObjectNode().put("mediaType", "image/png").put("width", width)
                        .put("height", height).put("base64", Base64.getEncoder().encodeToString(output.toByteArray()));
            } finally {
                reader.dispose();
            }
        } catch (IOException e) {
            throw new JobHandler.Rejected("Image could not be decoded");
        }
    }

    private ObjectNode statistics(JsonNode input) {
        double sum = 0;
        double min = Double.POSITIVE_INFINITY;
        double max = Double.NEGATIVE_INFINITY;
        for (JsonNode entry : input.path("values")) {
            double value = entry.asDouble();
            sum += value;
            min = Math.min(min, value);
            max = Math.max(max, value);
        }
        int count = input.path("values").size();
        return json.createObjectNode().put("count", count).put("min", min).put("max", max)
                .put("sum", sum).put("mean", sum / count);
    }

    private static void numbers(JsonNode input) {
        var entries = input.path("values");
        if (!entries.isArray() || entries.size() < 1 || entries.size() > 10_000) reject("values must have 1–10000 entries");
        for (JsonNode entry : entries) {
            if (!entry.isNumber() || !Double.isFinite(entry.asDouble()) || Math.abs(entry.asDouble()) > 1e100) {
                reject("values must contain finite numbers within bounds");
            }
        }
    }

    static String text(JsonNode input, String key, int limit) {
        var field = input.path(key);
        if (!field.isTextual() || field.asText().length() > limit) reject(key + " must be a bounded string");
        return field.asText();
    }

    static int integer(JsonNode input, String key, int min, int max, Integer fallback) {
        var field = input.path(key);
        if (field.isMissingNode() && fallback != null) return fallback;
        if (!field.isIntegralNumber() || !field.canConvertToInt() || field.asInt() < min || field.asInt() > max) {
            reject(key + " must be between " + min + " and " + max);
        }
        return field.asInt();
    }

    private static void reject(String message) { throw new JobHandler.Rejected(message); }

    private static JobHandler handler(String name, Consumer<JsonNode> validator, Operation operation) {
        return new JobHandler() {
            @Override public String name() { return name; }
            @Override public void validate(JsonNode payload) { validator.accept(payload); }
            @Override public JsonNode execute(JsonNode payload, Context context) throws Exception {
                return operation.run(payload, context);
            }
        };
    }

    @FunctionalInterface
    private interface Operation {
        JsonNode run(JsonNode input, JobHandler.Context context) throws Exception;
    }
}
