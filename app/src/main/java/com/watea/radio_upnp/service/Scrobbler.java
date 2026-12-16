/*
 * Copyright (c) 2018-2026. Stephane Treuchot
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights to
 * use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies
 * of the Software, and to permit persons to whom the Software is furnished to
 * do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in
 * all copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND,
 * EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES
 * OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND
 * NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT
 * HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY,
 * WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING
 * FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR
 * OTHER DEALINGS IN THE SOFTWARE.
 */


package com.watea.radio_upnp.service;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.watea.radio_upnp.R;
import com.watea.radio_upnp.model.Radios;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

// Sends "now playing" and scrobbles to Last.fm and ListenBrainz.
// A track is scrobbled once it has been played for SCROBBLE_AFTER_MS.
public class Scrobbler {
  public static final String LAST_FM_URL = "https://ws.audioscrobbler.com/2.0/";
  public static final String LISTENBRAINZ_URL = "https://api.listenbrainz.org/1/";
  private static final String LOG_TAG = Scrobbler.class.getSimpleName();
  private static final long SCROBBLE_AFTER_MS = 30_000;
  private static final String CLIENT = "RadioUpnp";
  @NonNull
  private final Context context;
  @NonNull
  private final SharedPreferences sharedPreferences;
  private final ExecutorService executor = Executors.newSingleThreadExecutor();
  private final Handler handler = new Handler(Looper.getMainLooper());
  @Nullable
  private String artist = null;
  @Nullable
  private String title = null;
  private long startSeconds = 0;
  private long playedMs = 0;
  private long playingSince = -1;
  private boolean isScrobbled = false;
  private final Runnable scrobbleRunnable = this::scrobbleIfDue;
  // Album lookup cache, used on the executor thread only
  @NonNull
  private String albumKey = "";
  @Nullable
  private String album = null;

  public Scrobbler(@NonNull Context context) {
    this.context = context;
    sharedPreferences = Radios.getAppPreferences(context);
  }

  // API root, ending with "/": official server, or LB-like server URL (".../1/" added if missing)
  @NonNull
  public static String getListenBrainzUrl(@NonNull Context context, @NonNull SharedPreferences sharedPreferences) {
    if (sharedPreferences.getInt(context.getString(R.string.key_listenbrainz_server), 0) == 0) {
      return LISTENBRAINZ_URL;
    }
    String url = sharedPreferences.getString(context.getString(R.string.key_listenbrainz_url), "").trim();
    while (url.endsWith("/")) {
      url = url.substring(0, url.length() - 1);
    }
    if (url.isEmpty()) {
      return LISTENBRAINZ_URL;
    }
    if (!url.startsWith("http://") && !url.startsWith("https://")) {
      url = "https://" + url;
    }
    return (url.endsWith("/1") ? url : url + "/1") + "/";
  }

  // ICY title is usually "Artist - Title"; null if not in that form
  @Nullable
  public static String[] split(@Nullable String information) {
    if (information == null) {
      return null;
    }
    final int separator = information.indexOf(" - ");
    if (separator <= 0) {
      return null;
    }
    final String artist = information.substring(0, separator).trim();
    final String title = information.substring(separator + 3).trim();
    return (artist.isEmpty() || title.isEmpty()) ? null : new String[]{artist, title};
  }

  // Last.fm signature: md5 of sorted name+value pairs, then the shared secret
  @NonNull
  public static String sign(@NonNull Map<String, String> params, @NonNull String secret) throws Exception {
    final StringBuilder builder = new StringBuilder();
    for (final Map.Entry<String, String> entry : new TreeMap<>(params).entrySet()) {
      if (!entry.getKey().equals("format")) {
        builder.append(entry.getKey()).append(entry.getValue());
      }
    }
    builder.append(secret);
    final byte[] digest = MessageDigest.getInstance("MD5").digest(builder.toString().getBytes(StandardCharsets.UTF_8));
    final StringBuilder hex = new StringBuilder();
    for (final byte b : digest) {
      hex.append(String.format("%02x", b));
    }
    return hex.toString();
  }

  @NonNull
  public static String postForm(@NonNull String url, @NonNull Map<String, String> params) throws Exception {
    final StringBuilder body = new StringBuilder();
    for (final Map.Entry<String, String> entry : params.entrySet()) {
      if (body.length() > 0) {
        body.append('&');
      }
      body.append(URLEncoder.encode(entry.getKey(), "UTF-8")).append('=').append(URLEncoder.encode(entry.getValue(), "UTF-8"));
    }
    return post(url, body.toString(), "application/x-www-form-urlencoded", null);
  }

  @NonNull
  public static String post(@NonNull String url, @NonNull String body, @NonNull String contentType, @Nullable String authorization) throws Exception {
    final HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
    try {
      connection.setConnectTimeout(10000);
      connection.setReadTimeout(10000);
      connection.setRequestMethod("POST");
      connection.setDoOutput(true);
      connection.setRequestProperty("Content-Type", contentType);
      if (authorization != null) {
        connection.setRequestProperty("Authorization", authorization);
      }
      try (OutputStream outputStream = connection.getOutputStream()) {
        outputStream.write(body.getBytes(StandardCharsets.UTF_8));
      }
      return read(connection);
    } finally {
      connection.disconnect();
    }
  }

  @NonNull
  public static String get(@NonNull String url, @Nullable String authorization) throws Exception {
    final HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
    try {
      connection.setConnectTimeout(10000);
      connection.setReadTimeout(10000);
      if (authorization != null) {
        connection.setRequestProperty("Authorization", authorization);
      }
      return read(connection);
    } finally {
      connection.disconnect();
    }
  }

  @NonNull
  private static String read(@NonNull HttpURLConnection connection) throws Exception {
    final int code = connection.getResponseCode();
    try (BufferedReader reader = new BufferedReader(new InputStreamReader(
      (code >= 400) ? connection.getErrorStream() : connection.getInputStream(), StandardCharsets.UTF_8))) {
      final StringBuilder result = new StringBuilder();
      String line;
      while ((line = reader.readLine()) != null) {
        result.append(line);
      }
      if (code >= 400) {
        throw new Exception("HTTP " + code + ": " + result);
      }
      return result.toString();
    }
  }

  // New stream information (main thread)
  public void onInformation(@Nullable String information) {
    final String[] parts = split(information);
    final String newArtist = (parts == null) ? null : parts[0];
    final String newTitle = (parts == null) ? null : parts[1];
    if ((newArtist != null) && newArtist.equals(artist) && newTitle.equals(title)) {
      return;
    }
    // Previous track: scrobble if it was played long enough
    scrobbleIfDue();
    handler.removeCallbacks(scrobbleRunnable);
    artist = newArtist;
    title = newTitle;
    startSeconds = System.currentTimeMillis() / 1000;
    playedMs = 0;
    isScrobbled = false;
    if (playingSince >= 0) {
      playingSince = System.currentTimeMillis();
      scheduleScrobble();
      sendNowPlaying();
    }
  }

  // Playback started or stopped (main thread)
  public void onPlaying(boolean isPlaying) {
    final long now = System.currentTimeMillis();
    if (isPlaying && (playingSince < 0)) {
      playingSince = now;
      scheduleScrobble();
      sendNowPlaying();
    } else if (!isPlaying && (playingSince >= 0)) {
      playedMs += now - playingSince;
      playingSince = -1;
      handler.removeCallbacks(scrobbleRunnable);
    }
  }

  private long getPlayedMs() {
    return playedMs + ((playingSince < 0) ? 0 : System.currentTimeMillis() - playingSince);
  }

  private void scheduleScrobble() {
    handler.removeCallbacks(scrobbleRunnable);
    if ((artist != null) && !isScrobbled) {
      handler.postDelayed(scrobbleRunnable, Math.max(0, SCROBBLE_AFTER_MS - getPlayedMs()));
    }
  }

  private void scrobbleIfDue() {
    if ((artist == null) || (title == null) || isScrobbled || (getPlayedMs() < SCROBBLE_AFTER_MS)) {
      return;
    }
    isScrobbled = true;
    send(artist, title, startSeconds);
  }

  private void sendNowPlaying() {
    if ((artist != null) && (title != null)) {
      send(artist, title, -1);
    }
  }

  // Album for a track, looked up once: Last.fm (if API key), then Deezer, then iTunes. Executor thread.
  @Nullable
  private String getAlbum(@NonNull String apiKey, @NonNull String artist, @NonNull String title) {
    final String key = artist + "\n" + title;
    if (key.equals(albumKey)) {
      return album;
    }
    String result = null;
    if (!apiKey.isEmpty()) {
      try {
        final JSONObject track = new JSONObject(get(android.net.Uri.parse(LAST_FM_URL).buildUpon()
          .appendQueryParameter("method", "track.getInfo")
          .appendQueryParameter("api_key", apiKey)
          .appendQueryParameter("artist", artist)
          .appendQueryParameter("track", title)
          .appendQueryParameter("autocorrect", "1")
          .appendQueryParameter("format", "json")
          .build().toString(), null)).optJSONObject("track");
        final JSONObject albumObject = (track == null) ? null : track.optJSONObject("album");
        result = (albumObject == null) ? null : emptyToNull(albumObject.optString("title"));
      } catch (Exception exception) {
        Log.d(LOG_TAG, "Last.fm album lookup failed", exception);
      }
    }
    if (result == null) {
      try {
        final JSONArray data = new JSONObject(get(android.net.Uri.parse("https://api.deezer.com/search").buildUpon()
          .appendQueryParameter("q", "artist:\"" + artist + "\" track:\"" + title + "\"")
          .appendQueryParameter("limit", "1")
          .build().toString(), null)).optJSONArray("data");
        if ((data != null) && (data.length() > 0)) {
          final JSONObject albumObject = data.getJSONObject(0).optJSONObject("album");
          result = (albumObject == null) ? null : emptyToNull(albumObject.optString("title"));
        }
      } catch (Exception exception) {
        Log.d(LOG_TAG, "Deezer album lookup failed", exception);
      }
    }
    if (result == null) {
      try {
        final JSONArray results = new JSONObject(get(android.net.Uri.parse("https://itunes.apple.com/search").buildUpon()
          .appendQueryParameter("term", artist + " " + title)
          .appendQueryParameter("entity", "song")
          .appendQueryParameter("limit", "1")
          .build().toString(), null)).optJSONArray("results");
        if ((results != null) && (results.length() > 0)) {
          // iTunes marks singles and EPs in the album name
          result = emptyToNull(results.getJSONObject(0).optString("collectionName"));
        }
      } catch (Exception exception) {
        Log.d(LOG_TAG, "iTunes album lookup failed", exception);
      }
    }
    // Whatever the source
    result = cleanAlbum(result);
    albumKey = key;
    album = result;
    return result;
  }

  // Drops release-type suffixes some catalogues add: "X - Single", "X - EP", "X (Single)", "X [EP]"
  @Nullable
  public static String cleanAlbum(@Nullable String album) {
    if (album == null) {
      return null;
    }
    final String cleaned = album
      .replaceAll("(?i)\\s*[-\u2013\u2014]\\s*(single|ep)\\s*$", "")
      .replaceAll("(?i)\\s*[(\\[]\\s*(single|ep)\\s*[)\\]]\\s*$", "")
      .trim();
    return cleaned.isEmpty() ? null : cleaned;
  }

  @Nullable
  private static String emptyToNull(@Nullable String string) {
    return ((string == null) || string.isEmpty()) ? null : string;
  }

  @NonNull
  private String pref(int key) {
    return sharedPreferences.getString(context.getString(key), "").trim();
  }

  // timestamp < 0: "now playing"
  private void send(@NonNull String artist, @NonNull String title, long timestamp) {
    final boolean isLastFm = sharedPreferences.getBoolean(context.getString(R.string.key_lastfm_enabled), false);
    final boolean isListenBrainz = sharedPreferences.getBoolean(context.getString(R.string.key_listenbrainz_enabled), false);
    final String apiKey = pref(R.string.key_lastfm_api_key);
    final String secret = pref(R.string.key_lastfm_secret);
    final String session = pref(R.string.key_lastfm_session);
    final String token = pref(R.string.key_listenbrainz_token);
    final String listenBrainzUrl = getListenBrainzUrl(context, sharedPreferences);
    executor.execute(() -> {
      final String trackAlbum = getAlbum(apiKey, artist, title);
      if (isLastFm && !apiKey.isEmpty() && !secret.isEmpty() && !session.isEmpty()) {
        try {
          final Map<String, String> params = new TreeMap<>();
          params.put("method", (timestamp < 0) ? "track.updateNowPlaying" : "track.scrobble");
          params.put("artist", artist);
          params.put("track", title);
          if (trackAlbum != null) {
            params.put("album", trackAlbum);
          }
          if (timestamp >= 0) {
            params.put("timestamp", Long.toString(timestamp));
          }
          params.put("api_key", apiKey);
          params.put("sk", session);
          params.put("api_sig", sign(params, secret));
          params.put("format", "json");
          postForm(LAST_FM_URL, params);
        } catch (Exception exception) {
          Log.w(LOG_TAG, "Last.fm submission failed", exception);
        }
      }
      if (isListenBrainz && !token.isEmpty()) {
        try {
          final JSONObject additionalInfo = new JSONObject()
            .put("submission_client", CLIENT)
            .put("media_player", CLIENT);
          final JSONObject trackMetadata = new JSONObject()
            .put("artist_name", artist)
            .put("track_name", title)
            .put("additional_info", additionalInfo);
          if (trackAlbum != null) {
            trackMetadata.put("release_name", trackAlbum);
          }
          final JSONObject listen = new JSONObject().put("track_metadata", trackMetadata);
          if (timestamp >= 0) {
            listen.put("listened_at", timestamp);
          }
          final JSONObject body = new JSONObject()
            .put("listen_type", (timestamp < 0) ? "playing_now" : "single")
            .put("payload", new JSONArray().put(listen));
          post(listenBrainzUrl + "submit-listens", body.toString(), "application/json", "Token " + token);
        } catch (Exception exception) {
          Log.w(LOG_TAG, "ListenBrainz submission failed", exception);
        }
      }
    });
  }
}
