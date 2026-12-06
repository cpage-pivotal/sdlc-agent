package org.tanzu.sdlc.host.deploy;

import java.net.URI;
import java.time.Duration;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.tanzu.sdlc.broker.CredentialBroker;
import org.tanzu.sdlc.host.identity.RunDelegations;
import org.tanzu.sdlc.host.identity.RunUser;

import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * A released run's dev app is deleted, and with it the routes it alone had.
 */
class TeardownTests {

	@Test
	void deletesTheDevAppAndTheRoutesNoOtherAppHas() {
		RestClient.Builder client = RestClient.builder();
		MockRestServiceServer cf = MockRestServiceServer.bindTo(client).build();
		RunDelegations delegations = mock(RunDelegations.class);
		RunUser user = new RunUser("u1", "token", "User", "user@example.com");
		when(delegations.credential(eq("run1"), any(), eq("cloud-foundry"))).thenReturn(Optional.of(
				new CredentialBroker.ResourceAccessToken("cf", null, "Authorization", "bearer cf", null)));
		DeployProperties properties = new DeployProperties(URI.create("http://localhost:8080"), Duration.ofMinutes(30),
				3, Duration.ofMinutes(15), URI.create("https://api.cf.example"), "dev-");

		cf.expect(requestTo("https://api.cf.example/v3/apps?names=dev-shop-run1"))
			.andRespond(withSuccess("""
					{"resources":[{"guid":"app-1","name":"dev-shop-run1"}]}""", MediaType.APPLICATION_JSON));
		cf.expect(requestTo("https://api.cf.example/v3/apps/app-1/routes"))
			.andRespond(withSuccess("""
					{"resources":[
					  {"guid":"route-own","destinations":[{"app":{"guid":"app-1"}}]},
					  {"guid":"route-shared","destinations":[{"app":{"guid":"app-1"}},{"app":{"guid":"app-2"}}]}]}""",
					MediaType.APPLICATION_JSON));
		cf.expect(requestTo("https://api.cf.example/v3/apps/app-1")).andExpect(method(HttpMethod.DELETE))
			.andRespond(withSuccess());
		cf.expect(requestTo("https://api.cf.example/v3/routes/route-own")).andExpect(method(HttpMethod.DELETE))
			.andRespond(withSuccess());

		new Teardown(properties, delegations, client).cleanUp(null, "run1", "shop", user);

		cf.verify();
	}

}
