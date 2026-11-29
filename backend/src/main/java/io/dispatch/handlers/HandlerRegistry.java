package io.dispatch.handlers;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.dispatch.domain.DomainError;
import io.dispatch.domain.JobSpec;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

@Component
public class HandlerRegistry {
    private final Map<String, JobHandler> handlers;
    private final ObjectMapper json;

    public HandlerRegistry(List<JobHandler> registered, ObjectMapper json) {
        Map<String, JobHandler> index = new TreeMap<>();
        for (JobHandler handler : registered) {
            if (index.putIfAbsent(handler.name(), handler) != null) throw new IllegalStateException("Duplicate job handler");
        }
        this.handlers = Map.copyOf(index);
        this.json = json;
    }

    public List<String> names() { return handlers.keySet().stream().sorted().toList(); }

    public JobSpec validate(JobSpec request) {
        if (request == null) throw new DomainError(400, "A job specification is required");
        JobSpec spec = request.normalized();
        try {
            require(spec.handler()).validate(spec.payload());
        } catch (JobHandler.Rejected e) {
            throw new DomainError(400, e.getMessage());
        }
        return spec;
    }

    public JsonNode execute(String name, String payload, JobHandler.Context context) throws Exception {
        JobHandler handler = require(name);
        JsonNode input = json.readTree(payload);
        handler.validate(input);
        JsonNode result = handler.execute(input, context);
        if (result == null || json.writeValueAsBytes(result).length > 196_608) throw new JobHandler.Rejected("Handler output exceeds size limit");
        return result;
    }

    private JobHandler require(String name) {
        JobHandler handler = handlers.get(name);
        if (handler == null) throw new JobHandler.Rejected("Unknown job handler");
        return handler;
    }
}
