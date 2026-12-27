package dev.javabyte.guest.sim;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;

/**
 * Imitates a downloader that fetches its next stage through a link shortener: the first
 * address only answers with a redirect to the server that holds the payload.
 *
 * <p>Only ever interpreted; the server names do not exist.
 */
public final class Redirects {

    private static final String SHORT = "http://short.redirect.test";

    public static void main(String[] args) throws Exception {
        HttpURLConnection stage = (HttpURLConnection) new URL(SHORT + "/go").openConnection();
        System.out.println("followed " + stage.getResponseCode() + " " + read(stage.getInputStream()) + " " + stage.getURL());

        HttpURLConnection relative = (HttpURLConnection) new URL(SHORT + "/a/relative").openConnection();
        System.out.println("relative " + read(relative.getInputStream()) + " " + relative.getURL());

        HttpURLConnection report = (HttpURLConnection) new URL(SHORT + "/report").openConnection();
        report.setRequestMethod("POST");
        report.setRequestProperty("Authorization", "Bearer t0ken");
        report.setDoOutput(true);
        try (OutputStream out = report.getOutputStream()) {
            out.write("id=7".getBytes(StandardCharsets.UTF_8));
        }
        System.out.println("post " + report.getResponseCode() + " " + report.getRequestMethod() + " " + read(report.getInputStream()));

        HttpURLConnection kept = (HttpURLConnection) new URL(SHORT + "/go").openConnection();
        kept.setInstanceFollowRedirects(false);
        System.out.println("not followed " + kept.getResponseCode() + " " + kept.getHeaderField("Location") + " " + kept.getURL());

        HttpURLConnection permanent = (HttpURLConnection) new URL(SHORT + "/permanent").openConnection();
        System.out.println("308 " + permanent.getResponseCode());

        HttpURLConnection.setFollowRedirects(false);
        HttpURLConnection off = (HttpURLConnection) new URL(SHORT + "/go").openConnection();
        System.out.println("default off " + HttpURLConnection.getFollowRedirects() + " " + off.getInstanceFollowRedirects() + " " + off.getResponseCode());
        HttpURLConnection.setFollowRedirects(true);

        HttpURLConnection circle = (HttpURLConnection) new URL(SHORT + "/loop").openConnection();
        System.out.println("loop ends " + circle.getResponseCode());

        HttpClient always = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.ALWAYS).build();
        HttpResponse<String> modern = always.send(HttpRequest.newBuilder(URI.create(SHORT + "/go")).build(), HttpResponse.BodyHandlers.ofString());
        System.out.println("client " + modern.statusCode() + " " + modern.body() + " " + modern.uri() + " via "
                + modern.previousResponse().map(HttpResponse::statusCode).orElse(-1));
        HttpResponse<String> posted = always.send(HttpRequest.newBuilder(URI.create(SHORT + "/permanent"))
                .POST(HttpRequest.BodyPublishers.ofString("id=8")).build(), HttpResponse.BodyHandlers.ofString());
        System.out.println("client 308 " + posted.statusCode() + " " + posted.request().method() + " " + posted.body());
        HttpResponse<String> never = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(SHORT + "/go")).build(),
                HttpResponse.BodyHandlers.ofString());
        System.out.println("client default " + never.statusCode() + " " + never.uri());
    }

    private static String read(InputStream in) throws Exception {
        try (InputStream stream = in) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
