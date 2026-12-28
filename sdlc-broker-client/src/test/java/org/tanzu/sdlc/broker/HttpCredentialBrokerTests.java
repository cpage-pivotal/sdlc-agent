package org.tanzu.sdlc.broker;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import javax.net.ssl.SSLContext;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

/**
 * The broker's three calls on the wire, against a loopback stand-in for the broker.
 */
class HttpCredentialBrokerTests {

	private static final InstanceIdentity.Reader UNREADABLE = (certificates, privateKey) -> {
		throw new IOException("No instance identity here");
	};

	private HttpServer server;

	private final List<Request> requests = new ArrayList<>();

	private volatile int status = 200;

	private volatile String answer = "{}";

	private CredentialBroker broker;

	@BeforeEach
	void start() throws IOException {
		this.server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		this.server.createContext("/", this::handle);
		this.server.start();
		this.broker = new HttpCredentialBroker("http://127.0.0.1:" + this.server.getAddress().getPort(), null, false);
	}

	@AfterEach
	void stop() {
		this.server.stop(0);
	}

	@Test
	void exchangesTheUsersTokenForADelegationOfTheSystems() {
		this.answer = """
				{"access_token":"delegation-1","issued_token_type":"urn:ietf:params:oauth:token-type:jwt",
				 "token_type":"Bearer","expires_in":600}""";

		CredentialBroker.Delegation delegation = this.broker.createDelegation("user-jwt",
				List.of("github", "cloud-foundry"));

		assertThat(delegation.token()).isEqualTo("delegation-1");
		assertThat(delegation.expiresAt()).isCloseTo(Instant.now().plus(Duration.ofMinutes(10)),
				within(Duration.ofSeconds(5)));
		assertThat(delegation.toString()).doesNotContain("delegation-1");
		Request request = this.requests.getFirst();
		assertThat(request.method() + " " + request.path()).isEqualTo("POST /api/delegations/token");
		assertThat(request.form()).containsEntry("grant_type", "urn:ietf:params:oauth:grant-type:token-exchange")
			.containsEntry("subject_token", "user-jwt")
			.containsEntry("subject_token_type", "urn:ietf:params:oauth:token-type:jwt")
			.containsEntry("scope", "github cloud-foundry");
	}

	@Test
	void readsACredentialWithTheDelegationAsBearer() {
		this.answer = """
				{"type":"resource_access_token","token":"gh-token","expiresAt":null,"headerName":"Authorization",
				 "headerValue":"Bearer gh-token","mcpServerUrl":"https://api.githubcopilot.com/mcp/"}""";

		CredentialBroker.CredentialResponse response = this.broker.requestAccess("github", "delegation-1");

		assertThat(response).isInstanceOfSatisfying(CredentialBroker.ResourceAccessToken.class, token -> {
			assertThat(token.token()).isEqualTo("gh-token");
			assertThat(token.toString()).doesNotContain("gh-token");
		});
		Request request = this.requests.getFirst();
		assertThat(request.method() + " " + request.path()).isEqualTo("POST /api/credentials/request");
		assertThat(request.authorization()).isEqualTo("Bearer delegation-1");
		assertThat(request.body()).isEqualTo("{\"targetSystem\":\"github\"}");
	}

	@Test
	void readsASystemNotGrantedYet() {
		this.answer = """
				{"type":"user_delegation_required","targetSystem":"cloud-foundry","brokerAuthorizationUrl":"/grants"}""";

		CredentialBroker.CredentialResponse response = this.broker.requestAccess("cloud-foundry", "delegation-1");

		assertThat(response).isInstanceOfSatisfying(CredentialBroker.UserDelegationRequired.class,
				required -> assertThat(required.grantUrl("https://broker.example.com"))
					.hasToString("https://broker.example.com/grants"));
	}

	@Test
	void readsWhichSystemsTheUserGranted() {
		this.answer = """
				{"github":"connected","cloud-foundry":"not_connected"}""";

		Map<String, Boolean> grants = this.broker.grants("delegation-1");

		assertThat(grants).containsExactly(Map.entry("github", true), Map.entry("cloud-foundry", false));
		Request request = this.requests.getFirst();
		assertThat(request.method() + " " + request.path()).isEqualTo("GET /api/credentials/status");
		assertThat(request.authorization()).isEqualTo("Bearer delegation-1");
	}

	@Test
	void aRefusalIsABrokerException() {
		this.status = 401;
		this.answer = "{\"error\":\"Invalid delegation token\"}";

		assertThatThrownBy(() -> this.broker.grants("expired")).isInstanceOf(CredentialBroker.BrokerException.class)
			.hasMessageContaining("HTTP 401");
		assertThatThrownBy(() -> this.broker.createDelegation("jwt", List.of("github")))
			.isInstanceOf(CredentialBroker.BrokerException.class);
	}

	@Test
	void anUnreachableBrokerIsABrokerException() {
		this.server.stop(0);

		assertThatThrownBy(() -> this.broker.grants("delegation-1")).isInstanceOf(CredentialBroker.BrokerException.class)
			.hasMessageContaining("Failed to contact");
	}

	@Test
	void onlyHttpsUnlessLoopback() {
		assertThatIllegalArgumentException()
			.isThrownBy(() -> new HttpCredentialBroker("http://broker.apps.internal:8443", null, false));
		assertThatIllegalArgumentException()
			.isThrownBy(() -> new HttpCredentialBroker("https://user:pw@broker.example.com", null, false));
		assertThatIllegalArgumentException()
			.isThrownBy(() -> HttpCredentialBroker.connect("https://broker.example.com", UNREADABLE, true))
			.withMessageContaining(".apps.internal");
	}

	@Test
	void grantPagesResolveAgainstTheBrokersPublicAddress() {
		assertThat(CredentialBroker.UserDelegationRequired.grantUrl("https://broker.example.com/", null))
			.hasToString("https://broker.example.com/grants");
		assertThat(CredentialBroker.UserDelegationRequired.grantUrl("https://broker.example.com/acb", "/grants"))
			.hasToString("https://broker.example.com/acb/grants");
	}

	/** Diego replaces the certificate and the key one after the other. */
	@Test
	void keepsItsClientUntilARotatedCertificateCanBeRead(@TempDir Path dir) throws Exception {
		Path cert = Files.writeString(dir.resolve("instance.crt"), "");
		SSLContext first = sslContext();
		SSLContext rotated = sslContext();
		AtomicReference<SSLContext> readable = new AtomicReference<>(first);
		HttpCredentialBroker broker = new HttpCredentialBroker("https://broker.example.com", readable::get, false,
				cert.toString());
		assertThat(broker.httpClient().sslContext()).isSameAs(first);

		readable.set(null);
		Files.setLastModifiedTime(cert, FileTime.from(Instant.now().plusSeconds(60)));
		assertThat(broker.httpClient().sslContext()).isSameAs(first);

		readable.set(rotated);
		assertThat(broker.httpClient().sslContext()).isSameAs(rotated);
	}

	private static SSLContext sslContext() throws Exception {
		SSLContext context = SSLContext.getInstance("TLS");
		context.init(null, null, null);
		return context;
	}

	private void handle(HttpExchange exchange) throws IOException {
		String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
		this.requests.add(new Request(exchange.getRequestMethod(), exchange.getRequestURI().getPath(),
				exchange.getRequestHeaders().getFirst("Authorization"), body));
		byte[] answer = this.answer.getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().add("Content-Type", "application/json");
		exchange.sendResponseHeaders(this.status, answer.length);
		exchange.getResponseBody().write(answer);
		exchange.close();
	}

	private record Request(String method, String path, String authorization, String body) {

		Map<String, String> form() {
			return Arrays.stream(this.body.split("&"))
				.map(pair -> pair.split("=", 2))
				.collect(Collectors.toMap(pair -> URLDecoder.decode(pair[0], StandardCharsets.UTF_8),
						pair -> URLDecoder.decode(pair[1], StandardCharsets.UTF_8)));
		}

	}

}
