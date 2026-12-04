package org.tanzu.sdlc.host.progress;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.agentclientprotocol.sdk.spec.AcpSchema;
import org.jspecify.annotations.Nullable;
import org.springaicommunity.acp.harness.agent.AcpHarnessAgentEvent;
import org.springaicommunity.acp.harness.event.AcpHarnessEvent;
import org.tanzu.agent.a2a.progress.EncodedEvent;
import org.tanzu.agent.a2a.progress.EventCodec;

import org.springframework.ai.agent.AgentEvent;

/**
 * Encodes an {@link AcpHarnessAgentEvent} as JSON, version {@value #VERSION}: what the
 * UI shows of an agent at work besides its text.
 *
 * <table>
 * <tr><th>type</th><th>data</th></tr>
 * <tr><td>{@value #TOOL_CALL_STARTED}</td><td>{@code id, title?, kind?, status}</td></tr>
 * <tr><td>{@value #TOOL_CALL_UPDATED}</td><td>{@code id, status?}</td></tr>
 * <tr><td>{@value #PLAN}</td><td>{@code entries: [{content, priority, status}]}</td></tr>
 * <tr><td>{@value #USAGE}</td><td>{@code contextUsed, contextSize, costAmount?,
 * costCurrency?}</td></tr>
 * <tr><td>{@value #MODE}</td><td>{@code modeId}</td></tr>
 * </table>
 *
 * Every event also carries {@code v} and {@code runtime}. A tool call's content (diffs,
 * terminal output) is not forwarded: it can be large, and it is the agent's workspace,
 * not progress. Text and thoughts travel as model frames, and the terminal events end the
 * task, so neither is encoded here.
 */
public final class AcpHarnessEventCodec implements EventCodec {

	public static final int VERSION = 1;

	public static final String TOOL_CALL_STARTED = "acp.tool-call.started";

	public static final String TOOL_CALL_UPDATED = "acp.tool-call.updated";

	public static final String PLAN = "acp.plan";

	public static final String USAGE = "acp.usage";

	public static final String MODE = "acp.mode";

	@Override
	public Optional<EncodedEvent> encode(AgentEvent event) {
		if (!(event instanceof AcpHarnessAgentEvent(String path, String runtimeId, AcpHarnessEvent harnessEvent))) {
			return Optional.empty();
		}
		Map<String, Object> data = new HashMap<>();
		data.put("v", VERSION);
		data.put("runtime", runtimeId);
		String type = switch (harnessEvent) {
			case AcpHarnessEvent.ToolCallStarted started -> {
				data.put("id", started.id());
				putIfPresent(data, "title", started.title());
				putIfPresent(data, "kind", (started.kind() != null) ? started.kind().value() : null);
				data.put("status", started.status().value());
				yield TOOL_CALL_STARTED;
			}
			case AcpHarnessEvent.ToolCallUpdated updated -> {
				data.put("id", updated.id());
				putIfPresent(data, "status", (updated.status() != null) ? updated.status().value() : null);
				yield TOOL_CALL_UPDATED;
			}
			case AcpHarnessEvent.PlanUpdated plan -> {
				data.put("entries", plan.entries().stream().map(AcpHarnessEventCodec::entry).toList());
				yield PLAN;
			}
			case AcpHarnessEvent.UsageUpdated usage -> {
				data.put("contextUsed", usage.contextUsed());
				data.put("contextSize", usage.contextSize());
				putIfPresent(data, "costAmount", usage.costAmount());
				putIfPresent(data, "costCurrency", usage.costCurrency());
				yield USAGE;
			}
			case AcpHarnessEvent.ModeChanged mode -> {
				data.put("modeId", mode.modeId());
				yield MODE;
			}
			default -> null;
		};
		return (type != null) ? Optional.of(new EncodedEvent(type, path, data)) : Optional.empty();
	}

	@Override
	public Optional<AgentEvent> decode(EncodedEvent event, String path) {
		Map<String, Object> data = event.data();
		String runtime = text(data, "runtime");
		AcpHarnessEvent decoded = switch (event.type()) {
			case TOOL_CALL_STARTED -> new AcpHarnessEvent.ToolCallStarted(required(data, "id"), text(data, "title"),
					(text(data, "kind") != null) ? AcpSchema.ToolKind.of(text(data, "kind")) : null,
					AcpSchema.ToolCallStatus.of(required(data, "status")));
			case TOOL_CALL_UPDATED -> new AcpHarnessEvent.ToolCallUpdated(required(data, "id"),
					(text(data, "status") != null) ? AcpSchema.ToolCallStatus.of(text(data, "status")) : null, null);
			case PLAN -> new AcpHarnessEvent.PlanUpdated(entries(data.get("entries")));
			case USAGE -> new AcpHarnessEvent.UsageUpdated(number(data, "contextUsed").longValue(),
					number(data, "contextSize").longValue(),
					(data.get("costAmount") instanceof Number cost) ? cost.doubleValue() : null,
					text(data, "costCurrency"));
			case MODE -> new AcpHarnessEvent.ModeChanged(required(data, "modeId"));
			default -> null;
		};
		return Optional.ofNullable(decoded)
			.map(e -> new AcpHarnessAgentEvent(path, (runtime != null) ? runtime : "unknown", e));
	}

	private static Map<String, Object> entry(AcpSchema.PlanEntry entry) {
		Map<String, Object> data = new HashMap<>();
		data.put("content", entry.content());
		putIfPresent(data, "priority", (entry.priority() != null) ? entry.priority().value() : null);
		putIfPresent(data, "status", (entry.status() != null) ? entry.status().value() : null);
		return data;
	}

	private static List<AcpSchema.PlanEntry> entries(@Nullable Object value) {
		List<AcpSchema.PlanEntry> entries = new ArrayList<>();
		if (value instanceof List<?> list) {
			for (Object item : list) {
				if (item instanceof Map<?, ?> map) {
					Object content = map.get("content");
					Object priority = map.get("priority");
					Object status = map.get("status");
					entries.add(new AcpSchema.PlanEntry((content != null) ? content.toString() : "",
							(priority != null) ? AcpSchema.PlanEntryPriority.of(priority.toString()) : null,
							(status != null) ? AcpSchema.PlanEntryStatus.of(status.toString()) : null));
				}
			}
		}
		return entries;
	}

	private static void putIfPresent(Map<String, Object> data, String key, @Nullable Object value) {
		if (value != null) {
			data.put(key, value);
		}
	}

	private static @Nullable String text(Map<String, Object> data, String key) {
		Object value = data.get(key);
		return (value != null) ? value.toString() : null;
	}

	private static String required(Map<String, Object> data, String key) {
		String value = text(data, key);
		if (value == null) {
			throw new IllegalArgumentException("Encoded event lacks '" + key + "'");
		}
		return value;
	}

	private static Number number(Map<String, Object> data, String key) {
		return (data.get(key) instanceof Number number) ? number : 0;
	}

}
