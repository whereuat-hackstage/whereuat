package app.whereuat.beacon;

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
public class SightingController {
    private final RelayService relay;

    @MessageMapping("/sightings")
    public void report(Principal user, @Valid @Payload SightingMessage message) {
        relay.ingest(user.getName(), message);
    }

    @MessageExceptionHandler({MethodArgumentNotValidException.class, MessageConversionException.class})
    public void dropInvalid(Exception exception) {
        log.debug("Dropped invalid sightings: {}", exception.getMessage());
    }
}
