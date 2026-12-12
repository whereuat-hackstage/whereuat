package app.whereuat.location;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.messaging.converter.MessageConversionException;
import org.springframework.messaging.handler.annotation.MessageExceptionHandler;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.messaging.handler.annotation.support.MethodArgumentNotValidException;
import org.springframework.stereotype.Controller;

import java.security.Principal;

@Slf4j
@Controller
@RequiredArgsConstructor
public class LocationController {
    private final LocationService locations;

    @MessageMapping("/location")
    public void publish(Principal user, @Valid @Payload LocationMessage message) {
        locations.ingest(user.getName(), message);
    }

    /** Bad payloads are dropped; the next valid one 5 s later replaces them anyway. */
    @MessageExceptionHandler({MethodArgumentNotValidException.class, MessageConversionException.class})
    public void dropInvalid(Exception exception) {
        log.debug("Dropped invalid location: {}", exception.getMessage());
    }
}
