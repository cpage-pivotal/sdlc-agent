package org.tanzu.agent.a2a.client;

import java.util.List;
import java.util.function.BiFunction;

import org.a2aproject.sdk.spec.Artifact;
import org.a2aproject.sdk.spec.DataPart;
import org.a2aproject.sdk.spec.Part;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.ai.agent.ExecutionContext;
import org.springframework.core.ParameterizedTypeReference;

/**
 * The output converter of a remote agent answering with a typed value: the one artifact
 * of the completed task, with one data part, read as the output type. It is what a
 * {@code ConvertingAgent} on the server answers for any output that isn't a
 * {@code String}; {@code A2ARemoteAgent}'s default converter only reads text.
 */
public final class DataPartOutput {

	private DataPartOutput() {
	}

	/**
	 * A converter to the given type.
	 */
	public static <O> BiFunction<List<Artifact>, ExecutionContext, O> of(Class<O> type) {
		return of(ParameterizedTypeReference.forType(type));
	}

	/**
	 * A converter to the given type, generic ones included.
	 */
	public static <O> BiFunction<List<Artifact>, ExecutionContext, O> of(ParameterizedTypeReference<O> type) {
		return (artifacts, context) -> {
			JsonMapper mapper = context.getJsonMapper();
			JavaType javaType = mapper.constructType(type.getType());
			return mapper.convertValue(data(artifacts), javaType);
		};
	}

	private static Object data(List<Artifact> artifacts) {
		if (artifacts.size() != 1) {
			throw new IllegalStateException("Expected one artifact, got " + artifacts.size());
		}
		List<Part<?>> parts = artifacts.get(0).parts();
		if (parts.size() != 1 || !(parts.get(0) instanceof DataPart(Object data, var metadata))) {
			throw new IllegalStateException("Expected an artifact with one data part, got " + parts);
		}
		return data;
	}

}
