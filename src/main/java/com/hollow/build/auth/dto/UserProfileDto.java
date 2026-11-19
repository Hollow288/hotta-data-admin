package com.hollow.build.auth.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

public record UserProfileDto(Long userId, @JsonProperty("preferred_username") String preferredUsername,
                             List<String> roles) {
}
