package org.tanzu.sdlc.host.toolchain;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * JDKs from the Adoptium API (Eclipse Temurin) and Node from nodejs.org, each with the
 * checksum its publisher gives.
 */
final class PublicToolchainSource implements ToolchainSource {

	private final URI adoptium;

	private final URI nodeDist;

	private final HttpClient http = HttpClient.newBuilder()
		.connectTimeout(Duration.ofSeconds(10))
		.followRedirects(HttpClient.Redirect.NORMAL)
		.build();

	private final JsonMapper json = new JsonMapper();

	PublicToolchainSource(URI adoptium, URI nodeDist) {
		this.adoptium = adoptium;
		this.nodeDist = nodeDist;
	}

	@Override
	public Download jdk(int major, Platform platform) throws IOException {
		URI url = URI.create(this.adoptium + "/v3/assets/latest/" + major + "/hotspot?architecture="
				+ platform.arch() + "&image_type=jdk&os=" + platform.os() + "&vendor=eclipse");
		JsonNode assets = this.json.readTree(text(url));
		for (JsonNode asset : assets) {
			JsonNode pkg = asset.path("binary").path("package");
			String link = pkg.path("link").asString("");
			String checksum = pkg.path("checksum").asString("");
			if (link.endsWith(".tar.gz") && !checksum.isEmpty()) {
				return new Download(URI.create(link), checksum);
			}
		}
		throw new IOException("Adoptium has no JDK " + major + " for " + platform);
	}

	@Override
	public List<NodeRelease> nodeReleases() throws IOException {
		JsonNode index = this.json.readTree(text(URI.create(this.nodeDist + "/index.json")));
		List<NodeRelease> releases = new ArrayList<>();
		for (JsonNode release : index) {
			JsonNode lts = release.path("lts");
			releases.add(new NodeRelease(release.path("version").asString(), lts.isString() ? lts.asString() : null));
		}
		return releases;
	}

	@Override
	public Download node(String version, Platform platform) throws IOException {
		String file = "node-" + version + "-" + platform.nodeOs() + "-" + platform.nodeArch() + ".tar.gz";
		String sums = text(URI.create(this.nodeDist + "/" + version + "/SHASUMS256.txt"));
		for (String line : sums.split("\n")) {
			String[] fields = line.trim().split("\\s+");
			if (fields.length == 2 && fields[1].equals(file)) {
				return new Download(URI.create(this.nodeDist + "/" + version + "/" + file), fields[0]);
			}
		}
		throw new IOException("nodejs.org has no " + file);
	}

	@Override
	public InputStream open(URI url) throws IOException {
		HttpResponse<InputStream> response = send(url, HttpResponse.BodyHandlers.ofInputStream());
		return response.body();
	}

	private String text(URI url) throws IOException {
		return send(url, HttpResponse.BodyHandlers.ofString()).body();
	}

	private <T> HttpResponse<T> send(URI url, HttpResponse.BodyHandler<T> handler) throws IOException {
		HttpRequest request = HttpRequest.newBuilder(url).timeout(Duration.ofMinutes(10)).GET().build();
		try {
			HttpResponse<T> response = this.http.send(request, handler);
			if (response.statusCode() != 200) {
				if (response.body() instanceof InputStream stream) {
					stream.close();
				}
				throw new IOException("GET " + url.getHost() + url.getPath() + " answered " + response.statusCode());
			}
			return response;
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new IOException("Interrupted while downloading from " + url.getHost(), ex);
		}
	}

}
