package io.dispatch.handlers;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.dispatch.domain.DomainError;
import io.dispatch.domain.JobSpec;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class HandlerRegistryTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test void validatesAndDispatchesThroughTheNamedStrategy() throws Exception {
        JobHandler handler = mock(JobHandler.class);
        when(handler.name()).thenReturn("registered");
        var registry = new HandlerRegistry(List.of(handler), json);
        var input = json.createObjectNode().put("value", 14);
        var expected = json.createObjectNode().put("result", 28);
        var context = new JobHandler.Context(UUID.randomUUID(), 1);
        when(handler.execute(input, context)).thenReturn(expected);

        assertThat(registry.validate(new JobSpec("Test", "registered", input, null, null, null, null, null)).priority())
                .isEqualTo(2);
        assertThat(registry.execute("registered", input.toString(), context)).isEqualTo(expected);
        verify(handler, org.mockito.Mockito.times(2)).validate(input);
        verify(handler).execute(input, context);
    }

    @Test void rejectsUnknownAndDuplicateHandlerNames() {
        var registry = new HandlerRegistry(List.of(), json);
        var spec = new JobSpec("Test", "unknown", json.createObjectNode(), null, null, null, null, null);
        assertThatThrownBy(() -> registry.validate(spec)).isInstanceOf(DomainError.class).hasMessageContaining("Unknown job handler");

        JobHandler one = mock(JobHandler.class);
        JobHandler two = mock(JobHandler.class);
        when(one.name()).thenReturn("same");
        when(two.name()).thenReturn("same");
        assertThatThrownBy(() -> new HandlerRegistry(List.of(one, two), json)).isInstanceOf(IllegalStateException.class);
    }
}
