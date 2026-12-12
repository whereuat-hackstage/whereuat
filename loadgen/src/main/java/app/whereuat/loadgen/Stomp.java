package app.whereuat.loadgen;

import java.util.HashMap;
import java.util.Map;

/** The few STOMP 1.2 frames the simulator needs, as text (the backend sends one frame per WebSocket message). */
record Stomp(String command, Map<String, String> headers, String body) {

    /** {@code headers} are name/value pairs. */
    static String frame(String command, String body, String... headers) {
        var frame = new StringBuilder(command).append('\n');
        for (int i = 0; i < headers.length; i += 2) {
            frame.append(headers[i]).append(':').append(headers[i + 1]).append('\n');
        }
        return frame.append('\n').append(body).append('\0').toString();
    }

    /** {@code null} for a heartbeat (a bare end of line). */
    static Stomp parse(String text) {
        var frame = text.endsWith("\0") ? text.substring(0, text.length() - 1) : text;
        if (frame.isBlank()) {
            return null;
        }
        frame = frame.replace("\r\n", "\n").stripLeading();
        int headersEnd = frame.indexOf("\n\n");
        var head = headersEnd < 0 ? frame : frame.substring(0, headersEnd);
        var lines = head.split("\n");
        var headers = new HashMap<String, String>();
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            if (colon > 0) {
                headers.putIfAbsent(lines[i].substring(0, colon), lines[i].substring(colon + 1));
            }
        }
        return new Stomp(lines[0], headers, headersEnd < 0 ? "" : frame.substring(headersEnd + 2));
    }
}
