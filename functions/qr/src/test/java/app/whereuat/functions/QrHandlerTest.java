package app.whereuat.functions;

import com.microsoft.azure.functions.ExecutionContext;
import com.microsoft.azure.functions.HttpRequestMessage;
import com.microsoft.azure.functions.HttpResponseMessage;
import com.microsoft.azure.functions.HttpStatus;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class QrHandlerTest {
    private final Map<String, String> headers = new HashMap<>();
    private final HttpRequestMessage<Optional<String>> request = mock();
    private final ExecutionContext context = mock();
    private final HttpResponseMessage.Builder builder = mock(RETURNS_SELF);
    private final QrFunction function = new QrFunction() {
        @Override boolean authorized(String header) {
            if (header.equals("broken")) throw new IllegalStateException("sensitive details");
            return header.equals("Bearer valid");
        }
    };

    @BeforeEach
    void setup() {
        headers.put("authorization", "Bearer valid");
        when(request.getHeaders()).thenReturn(headers);
        when(request.createResponseBuilder(any(HttpStatus.class))).thenReturn(builder);
    }

    @Test
    void authenticationPrecedesCache() {
        headers.clear();
        headers.put("If-None-Match", "*");
        function.run(request, QrFunctionTest.CODE, context);
        verify(request).createResponseBuilder(HttpStatus.UNAUTHORIZED);
        verify(builder).header("WWW-Authenticate", "Bearer");
    }

    @ParameterizedTest
    @CsvSource({"bad/code,512", "abc,127", "abc,1025", "abc,invalid"})
    void rejectsInvalidInput(String code, String size) {
        when(request.getQueryParameters()).thenReturn(Map.of("size", size));
        function.run(request, code, context);
        verify(request).createResponseBuilder(HttpStatus.BAD_REQUEST);
    }

    @Test
    void revalidatesGeneratedTag() {
        function.run(request, QrFunctionTest.CODE, context);
        verify(request).createResponseBuilder(HttpStatus.OK);
        var tag = ArgumentCaptor.forClass(String.class);
        verify(builder).header(eq("ETag"), tag.capture());
        verify(builder).header("Content-Type", "image/png");
        headers.put("if-none-match", tag.getValue());
        function.run(request, QrFunctionTest.CODE, context);
        verify(request).createResponseBuilder(HttpStatus.NOT_MODIFIED);
        verify(builder).body(any(byte[].class));
    }

    @Test
    void logsOnlyFailureClass() {
        var logger = Logger.getAnonymousLogger();
        logger.setUseParentHandlers(false);
        logger.setLevel(Level.ALL);
        var records = new ArrayList<LogRecord>();
        logger.addHandler(new Handler() {
            @Override public void publish(LogRecord record) { records.add(record); }
            @Override public void flush() {}
            @Override public void close() {}
        });
        when(context.getLogger()).thenReturn(logger);
        headers.put("authorization", "broken");
        function.run(request, QrFunctionTest.CODE, context);
        verify(request).createResponseBuilder(HttpStatus.SERVICE_UNAVAILABLE);
        assertEquals(1, records.size());
        var record = records.getFirst();
        assertEquals(Level.WARNING, record.getLevel());
        assertEquals(IllegalStateException.class.getName(), record.getMessage());
        assertNull(record.getThrown());
        assertNull(record.getParameters());
    }
}
