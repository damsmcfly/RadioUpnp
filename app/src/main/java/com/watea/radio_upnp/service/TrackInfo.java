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

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.util.Log;
import android.util.LruCache;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

// Album, artwork and Last.fm stats for a track, looked up once and cached.
// Album: Last.fm (if API key), else Deezer, else iTunes. Artwork: Deezer, else iTunes.
// Lookups block: call them off the main thread.
public final class TrackInfo {
  public static final String LAST_FM = "Last.fm";
  public static final String DEEZER = "Deezer";
  public static final String ITUNES = "iTunes";
  private static final String LOG_TAG = TrackInfo.class.getSimpleName();
  private static final LruCache<String, TrackInfo> INFOS = new LruCache<>(100);
  private static final LruCache<String, Bitmap> BITMAPS = new LruCache<>(60);
  @Nullable
  public String album = null;
  @Nullable
  public String albumSource = null;
  @Nullable
  public String artworkUrl = null;
  @Nullable
  public String thumbnailUrl = null;
  @Nullable
  public String artworkSource = null;
  public long listeners = -1;
  public long plays = -1;

  private TrackInfo() {
  }

  @NonNull
  private static String key(@NonNull String artist, @NonNull String title) {
    return artist.toLowerCase() + "\n" + title.toLowerCase();
  }

  // Already known, without network
  @Nullable
  public static TrackInfo getCached(@NonNull String artist, @NonNull String title) {
    return INFOS.get(key(artist, title));
  }

  @NonNull
  public static TrackInfo lookup(@NonNull String lastFmApiKey, @NonNull String artist, @NonNull String title) {
    final String key = key(artist, title);
    final TrackInfo cached = INFOS.get(key);
    // A cached result without Last.fm data is refreshed once a key is available
    if ((cached != null) && (lastFmApiKey.isEmpty() || (cached.listeners >= 0) || LAST_FM.equals(cached.albumSource))) {
      return cached;
    }
    final TrackInfo trackInfo = new TrackInfo();
    if (!lastFmApiKey.isEmpty()) {
      try {
        final JSONObject track = new JSONObject(Scrobbler.get(Uri.parse(Scrobbler.LAST_FM_URL).buildUpon()
          .appendQueryParameter("method", "track.getInfo")
          .appendQueryParameter("api_key", lastFmApiKey)
          .appendQueryParameter("artist", artist)
          .appendQueryParameter("track", title)
          .appendQueryParameter("autocorrect", "1")
          .appendQueryParameter("format", "json")
          .build().toString(), null)).optJSONObject("track");
        if (track != null) {
          final JSONObject albumObject = track.optJSONObject("album");
          if (albumObject != null) {
            trackInfo.setAlbum(albumObject.optString("title"), LAST_FM);
          }
          trackInfo.listeners = track.optLong("listeners", -1);
          trackInfo.plays = track.optLong("playcount", -1);
        }
      } catch (Exception exception) {
        Log.d(LOG_TAG, "Last.fm lookup failed", exception);
      }
    }
    try {
      final JSONArray data = new JSONObject(Scrobbler.get(Uri.parse("https://api.deezer.com/search").buildUpon()
        .appendQueryParameter("q", "artist:\"" + artist + "\" track:\"" + title + "\"")
        .appendQueryParameter("limit", "1")
        .build().toString(), null)).optJSONArray("data");
      if ((data != null) && (data.length() > 0)) {
        final JSONObject albumObject = data.getJSONObject(0).optJSONObject("album");
        if (albumObject != null) {
          trackInfo.setAlbum(albumObject.optString("title"), DEEZER);
          trackInfo.setArtwork(albumObject.optString("cover_xl", albumObject.optString("cover_big", "")),
            albumObject.optString("cover_small", ""), DEEZER);
        }
      }
    } catch (Exception exception) {
      Log.d(LOG_TAG, "Deezer lookup failed", exception);
    }
    if ((trackInfo.album == null) || (trackInfo.artworkUrl == null)) {
      try {
        final JSONArray results = new JSONObject(Scrobbler.get(Uri.parse("https://itunes.apple.com/search").buildUpon()
          .appendQueryParameter("term", artist + " " + title)
          .appendQueryParameter("entity", "song")
          .appendQueryParameter("limit", "1")
          .build().toString(), null)).optJSONArray("results");
        if ((results != null) && (results.length() > 0)) {
          final JSONObject result = results.getJSONObject(0);
          trackInfo.setAlbum(result.optString("collectionName"), ITUNES);
          final String artwork100 = result.optString("artworkUrl100", "");
          trackInfo.setArtwork(artwork100.replace("100x100", "600x600"), artwork100, ITUNES);
        }
      } catch (Exception exception) {
        Log.d(LOG_TAG, "iTunes lookup failed", exception);
      }
    }
    INFOS.put(key, trackInfo);
    return trackInfo;
  }

  // Downloaded image, cached
  @Nullable
  public static Bitmap getBitmap(@Nullable String url) {
    if ((url == null) || url.isEmpty()) {
      return null;
    }
    final Bitmap cached = BITMAPS.get(url);
    if (cached != null) {
      return cached;
    }
    try {
      final HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
      connection.setConnectTimeout(8000);
      connection.setReadTimeout(8000);
      try (InputStream inputStream = connection.getInputStream()) {
        final Bitmap bitmap = BitmapFactory.decodeStream(inputStream);
        if (bitmap != null) {
          BITMAPS.put(url, bitmap);
        }
        return bitmap;
      } finally {
        connection.disconnect();
      }
    } catch (Exception exception) {
      Log.d(LOG_TAG, "Image download failed", exception);
      return null;
    }
  }

  // First source wins
  private void setAlbum(@Nullable String newAlbum, @NonNull String source) {
    final String cleaned = Scrobbler.cleanAlbum(newAlbum);
    if ((album == null) && (cleaned != null)) {
      album = cleaned;
      albumSource = source;
    }
  }

  private void setArtwork(@Nullable String url, @Nullable String thumbnail, @NonNull String source) {
    if ((artworkUrl == null) && (url != null) && !url.isEmpty()) {
      artworkUrl = url;
      thumbnailUrl = ((thumbnail == null) || thumbnail.isEmpty()) ? url : thumbnail;
      artworkSource = source;
    }
  }
}
