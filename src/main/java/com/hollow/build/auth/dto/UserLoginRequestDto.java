package com.hollow.build.auth.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;
import jakarta.validation.constraints.NotBlank;
import lombok.Getter;
import lombok.Setter;

import java.io.Serializable;

@Getter
@Setter
@Schema(title = "UserLoginRequest", accessMode = Schema.AccessMode.WRITE_ONLY)
public class UserLoginRequestDto implements Serializable {

	@NotBlank(message = "preferred_username must not be empty")
	@JsonProperty("preferred_username")
	@Schema(name = "preferred_username", requiredMode = RequiredMode.REQUIRED, example = "alice", description = "Login name of an existing local user")
	private String preferredUsername;

	@NotBlank(message = "password must not be empty")
	@Schema(requiredMode = RequiredMode.REQUIRED, example = "password", description = "password corresponding to provided email-id")
	private String password;

}
