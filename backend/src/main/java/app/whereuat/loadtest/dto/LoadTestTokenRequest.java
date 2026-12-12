package app.whereuat.loadtest.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

import java.util.List;

public record LoadTestTokenRequest(@NotEmpty @Size(max = 1000) List<@NotBlank String> userIds) {
}
