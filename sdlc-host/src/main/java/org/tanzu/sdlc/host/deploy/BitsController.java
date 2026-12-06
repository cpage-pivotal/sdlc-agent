package org.tanzu.sdlc.host.deploy;

import java.nio.file.Files;
import java.nio.file.Path;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * Serves a build to cloud-foundry-mcp, a few times at most, at {@code /bits/<token>}: the token is the
 * credential, so the security chain lets the path through without a bearer. Registered
 * on the deployer only.
 */
@RestController
@ConditionalOnProperty(name = "sdlc.host.role", havingValue = "deployer")
class BitsController {

	private final BitsTokens tokens;

	BitsController(BitsTokens tokens) {
		this.tokens = tokens;
	}

	@GetMapping("/bits/{token}")
	ResponseEntity<Resource> bits(@PathVariable String token) {
		return this.tokens.claim(token)
			.filter(Files::isRegularFile)
			.map(BitsController::zip)
			.orElseGet(() -> ResponseEntity.notFound().build());
	}

	// A jar is a zip, and cloud-foundry-mcp uploads either as the app's package
	private static ResponseEntity<Resource> zip(Path file) {
		return ResponseEntity.ok()
			.contentType(MediaType.parseMediaType("application/zip"))
			.body(new FileSystemResource(file));
	}

}
