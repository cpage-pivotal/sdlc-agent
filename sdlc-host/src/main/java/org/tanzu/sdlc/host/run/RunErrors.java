package org.tanzu.sdlc.host.run;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * The host's answer to a REST call about a run of another user.
 */
@RestControllerAdvice
class RunErrors {

	@ExceptionHandler(NotTheOwnerException.class)
	@ResponseStatus(HttpStatus.FORBIDDEN)
	void notTheOwner() {
	}

}
