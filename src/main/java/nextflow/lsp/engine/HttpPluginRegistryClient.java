/*
 * Copyright 2024-2025, Seqera Labs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package nextflow.lsp.engine;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.time.Duration;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import nextflow.lsp.spec.PluginSpec;
import nextflow.lsp.util.Logger;

import static java.net.http.HttpResponse.BodyHandlers;

/**
 * Fetch plugin specs from the Nextflow plugin registry over HTTP.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
class HttpPluginRegistryClient implements PluginRegistryClient {

    private static Logger log = Logger.getInstance();

    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    private final String registryUrl;

    private HttpClient client;

    HttpPluginRegistryClient(String registryUrl) {
        this.registryUrl = registryUrl;
    }

    private synchronized HttpClient client() {
        if( client == null ) {
            client = HttpClient.newBuilder()
                .connectTimeout(TIMEOUT)
                .build();
        }
        return client;
    }

    @Override
    public Result fetch(String name, String version) throws InterruptedException {
        try {
            var path = version != null
                ? String.format("v1/plugins/%s/%s", name, version)
                : String.format("v1/plugins/%s", name);
            var uri = URI.create(registryUrl).resolve(path);

            log.debug("fetch plugin " + uri);

            var request = HttpRequest.newBuilder()
                .uri(uri)
                .timeout(TIMEOUT)
                .GET()
                .header("Accept", "application/json")
                .build();
            var httpResponse = client().send(request, BodyHandlers.ofString());
            var status = httpResponse.statusCode();
            if( status == 404 )
                return new NotFound();
            if( status != 200 )
                return new Failed("HTTP " + status);
            return parseResponse(httpResponse.body());
        }
        catch( IOException | RuntimeException e ) {
            return new Failed(e.toString());
        }
    }

    /**
     * Parse the body of a successful registry response.
     *
     * @param body
     */
    static Result parseResponse(String body) {
        if( !(JsonParser.parseString(body) instanceof JsonObject response) )
            return new Failed("unexpected response from registry");

        // select plugin release (or latest if not specified)
        var release = pluginRelease(response);
        return release != null
            ? new Found(PluginSpec.fromJson(asString(release.get("spec"))))
            : new NotFound();
    }

    private static JsonObject pluginRelease(JsonObject response) {
        if( response.has("plugin") ) {
            var plugin = response.getAsJsonObject("plugin");
            var releases = plugin.getAsJsonArray("releases");
            return releases.get(0).getAsJsonObject();
        }
        if( response.has("pluginRelease") ) {
            return response.getAsJsonObject("pluginRelease");
        }
        return null;
    }

    private static String asString(JsonElement el) {
        return el instanceof JsonPrimitive jp && jp.isString() ? jp.getAsString() : null;
    }

}
