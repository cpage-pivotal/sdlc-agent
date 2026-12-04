package org.tanzu.sdlc.contract;

import java.util.List;

import org.jspecify.annotations.Nullable;

/**
 * The checks the records share.
 */
final class Contract {

	private Contract() {
	}

	static void requireText(@Nullable String value, String name) {
		if (value == null || value.isBlank()) {
			throw new IllegalArgumentException(name + " must not be empty");
		}
	}

	static <T> List<T> listOf(@Nullable List<T> values) {
		return (values != null) ? List.copyOf(values) : List.of();
	}

}
