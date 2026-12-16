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


package com.watea.radio_upnp.activity;

import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.watea.radio_upnp.R;
import com.watea.radio_upnp.model.Radio;
import com.watea.radio_upnp.model.Radios;
import com.watea.radio_upnp.service.Scrobbler;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.NumberFormat;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

// Full now-playing card: blurred logo, title, artist, album and Last.fm stats
class NowPlayingCard {
  private static final String LOG_TAG = NowPlayingCard.class.getSimpleName();
  private static final String LAST_FM_URL = "https://ws.audioscrobbler.com/2.0/";
  @NonNull
  private final MainActivity mainActivity;
  @NonNull
  private final View cardView;
  @NonNull
  private final ImageButton expandImageButton;
  @NonNull
  private final ImageView backgroundImageView;
  @NonNull
  private final ImageView logoImageView;
  @NonNull
  private final TextView titleTextView;
  @NonNull
  private final TextView artistTextView;
  @NonNull
  private final TextView albumTextView;
  @NonNull
  private final TextView statsTextView;
  @NonNull
  private final TextView stationTextView;
  @NonNull
  private final View dividerView;
  @NonNull
  private final SharedPreferences sharedPreferences;
  private final ExecutorService executor = Executors.newSingleThreadExecutor();
  private final Handler handler = new Handler(Looper.getMainLooper());
  @Nullable
  private Radio radio = null;
  @NonNull
  private String information = "";
  // Network answers for an older track are dropped
  private int requestId = 0;
  // Last artwork found, for the information it was found for
  @NonNull
  private String artworkKey = "";
  @Nullable
  private Bitmap artwork = null;

  NowPlayingCard(@NonNull MainActivity mainActivity, @NonNull ImageButton expandImageButton) {
    this.mainActivity = mainActivity;
    this.expandImageButton = expandImageButton;
    cardView = mainActivity.findViewById(R.id.now_playing_card);
    backgroundImageView = cardView.findViewById(R.id.now_playing_background);
    logoImageView = cardView.findViewById(R.id.now_playing_logo);
    titleTextView = cardView.findViewById(R.id.now_playing_title);
    artistTextView = cardView.findViewById(R.id.now_playing_artist);
    albumTextView = cardView.findViewById(R.id.now_playing_album);
    statsTextView = cardView.findViewById(R.id.now_playing_stats);
    stationTextView = cardView.findViewById(R.id.now_playing_station);
    dividerView = cardView.findViewById(R.id.now_playing_divider);
    sharedPreferences = Radios.getAppPreferences(mainActivity);
    // Rounded logo, like the buttons
    final GradientDrawable logoBackground = new GradientDrawable();
    logoBackground.setCornerRadius(5 * mainActivity.getResources().getDisplayMetrics().density);
    logoImageView.setClipToOutline(true);
    logoImageView.setBackground(logoBackground);
    expandImageButton.setOnClickListener(v -> toggle());
  }

  boolean isShowing() {
    return cardView.getVisibility() == View.VISIBLE;
  }

  void toggle() {
    if (isShowing()) {
      hide();
    } else {
      show();
    }
  }

  void showFor(@NonNull Radio radio) {
    setRadio(radio);
    show();
  }

  void show() {
    // Already open (e.g. Play after Pause): nothing to do, no fade again
    if ((radio == null) || isShowing()) {
      return;
    }
    cardView.setVisibility(View.VISIBLE);
    cardView.setAlpha(0f);
    cardView.animate().alpha(1f).setDuration(150).start();
    // Info button available once the card has been opened
    expandImageButton.setVisibility(View.VISIBLE);
    refresh();
  }

  void hide() {
    cardView.setVisibility(View.GONE);
  }

  void setRadio(@Nullable Radio radio) {
    if (this.radio != radio) {
      this.radio = radio;
      information = "";
      if (radio == null) {
        hide();
        expandImageButton.setVisibility(View.GONE);
      } else if (isShowing()) {
        refresh();
      }
    }
  }

  void setInformation(@Nullable CharSequence displayTitle) {
    final String newInformation = (displayTitle == null) ? "" : displayTitle.toString().trim();
    if (!newInformation.equals(information)) {
      information = newInformation;
      if (isShowing()) {
        refresh();
      }
    }
  }

  private void refresh() {
    if (radio == null) {
      return;
    }
    final int id = ++requestId;
    final Bitmap icon = radio.getIcon();
    // Radio logo until (and unless) artwork is found
    final boolean hasArtwork = (artwork != null) && artworkKey.equals(radio.getId() + information);
    setArtwork(hasArtwork ? artwork : icon);
    // Real radio logo before the station name
    final int iconSize = Math.round(24 * mainActivity.getResources().getDisplayMetrics().density);
    final BitmapDrawable stationIcon = new BitmapDrawable(mainActivity.getResources(),
      Bitmap.createScaledBitmap(icon, iconSize, iconSize, true));
    stationTextView.setCompoundDrawablesRelativeWithIntrinsicBounds(stationIcon, null, null, null);
    stationTextView.setText(radio.getName());
    // ICY title is usually "Artist - Title"
    String artist = "";
    String title = information;
    final int separator = information.indexOf(" - ");
    if (separator > 0) {
      artist = information.substring(0, separator).trim();
      title = information.substring(separator + 3).trim();
    }
    setLine(titleTextView, title.isEmpty() ? null : title);
    setLine(artistTextView, artist.isEmpty() ? null : artist);
    setLine(albumTextView, null);
    setLine(statsTextView, null);
    if (artist.isEmpty() || title.isEmpty()) {
      return;
    }
    if (!hasArtwork) {
      fetchArtwork(id, radio.getId() + information, artist, title);
    }
    final String apiKey = sharedPreferences.getString(mainActivity.getString(R.string.key_lastfm_api_key), "").trim();
    if (!apiKey.isEmpty()) {
      fetchLastFm(id, apiKey, artist, title);
    }
  }

  // Front image and blurred, dimmed background
  private void setArtwork(@NonNull Bitmap bitmap) {
    logoImageView.setImageBitmap(bitmap);
    // Cheap strong blur: tiny copy, scaled up with filtering
    backgroundImageView.setImageBitmap(Bitmap.createScaledBitmap(bitmap, 8, 8, true));
  }

  // Deezer first, then iTunes; no key needed
  private void fetchArtwork(int id, @NonNull String key, @NonNull String artist, @NonNull String title) {
    executor.execute(() -> {
      Bitmap bitmap = null;
      try {
        String imageUrl = null;
        final JSONObject deezer = new JSONObject(get(Uri.parse("https://api.deezer.com/search").buildUpon()
          .appendQueryParameter("q", "artist:\"" + artist + "\" track:\"" + title + "\"")
          .appendQueryParameter("limit", "1")
          .build().toString()));
        final JSONArray deezerData = deezer.optJSONArray("data");
        if ((deezerData != null) && (deezerData.length() > 0)) {
          final JSONObject album = deezerData.getJSONObject(0).optJSONObject("album");
          if (album != null) {
            imageUrl = album.optString("cover_xl", album.optString("cover_big", ""));
          }
        }
        if ((imageUrl == null) || imageUrl.isEmpty()) {
          final JSONObject itunes = new JSONObject(get(Uri.parse("https://itunes.apple.com/search").buildUpon()
            .appendQueryParameter("term", artist + " " + title)
            .appendQueryParameter("entity", "song")
            .appendQueryParameter("limit", "1")
            .build().toString()));
          final JSONArray results = itunes.optJSONArray("results");
          if ((results != null) && (results.length() > 0)) {
            imageUrl = results.getJSONObject(0).optString("artworkUrl100", "").replace("100x100", "600x600");
          }
        }
        if ((imageUrl != null) && !imageUrl.isEmpty()) {
          final HttpURLConnection connection = (HttpURLConnection) new URL(imageUrl).openConnection();
          connection.setConnectTimeout(8000);
          connection.setReadTimeout(8000);
          try (InputStream inputStream = connection.getInputStream()) {
            bitmap = BitmapFactory.decodeStream(inputStream);
          } finally {
            connection.disconnect();
          }
        }
      } catch (Exception exception) {
        Log.d(LOG_TAG, "Artwork request failed", exception);
      }
      final Bitmap finalBitmap = bitmap;
      handler.post(() -> {
        if (finalBitmap != null) {
          artwork = finalBitmap;
          artworkKey = key;
        }
        if ((id == requestId) && isShowing() && (finalBitmap != null)) {
          setArtwork(finalBitmap);
        }
      });
    });
  }

  @NonNull
  private static String get(@NonNull String url) throws Exception {
    final HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
    connection.setConnectTimeout(8000);
    connection.setReadTimeout(8000);
    try (BufferedReader reader = new BufferedReader(
      new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8))) {
      final StringBuilder body = new StringBuilder();
      String line;
      while ((line = reader.readLine()) != null) {
        body.append(line);
      }
      return body.toString();
    } finally {
      connection.disconnect();
    }
  }

  private void setLine(@NonNull TextView textView, @Nullable String text) {
    textView.setText(text);
    textView.setVisibility((text == null) ? View.GONE : View.VISIBLE);
    dividerView.setVisibility(View.VISIBLE);
  }

  // track.getInfo: album and listeners / plays
  private void fetchLastFm(int id, @NonNull String apiKey, @NonNull String artist, @NonNull String title) {
    final String url = Uri.parse(LAST_FM_URL).buildUpon()
      .appendQueryParameter("method", "track.getInfo")
      .appendQueryParameter("api_key", apiKey)
      .appendQueryParameter("artist", artist)
      .appendQueryParameter("track", title)
      .appendQueryParameter("autocorrect", "1")
      .appendQueryParameter("format", "json")
      .build().toString();
    executor.execute(() -> {
      String album = null;
      String stats = null;
      HttpURLConnection connection = null;
      try {
        connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(8000);
        connection.setReadTimeout(8000);
        final StringBuilder body = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(
          new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8))) {
          String line;
          while ((line = reader.readLine()) != null) {
            body.append(line);
          }
        }
        final JSONObject track = new JSONObject(body.toString()).optJSONObject("track");
        if (track != null) {
          final JSONObject albumObject = track.optJSONObject("album");
          if (albumObject != null) {
            final String albumTitle = albumObject.optString("title");
            album = Scrobbler.cleanAlbum(albumTitle);
          }
          final long listeners = track.optLong("listeners", -1);
          final long plays = track.optLong("playcount", -1);
          if ((listeners >= 0) && (plays >= 0)) {
            final NumberFormat numberFormat = NumberFormat.getInstance();
            stats = mainActivity.getString(R.string.lastfm_stats,
              numberFormat.format(listeners), numberFormat.format(plays));
          }
        }
      } catch (Exception exception) {
        Log.d(LOG_TAG, "Last.fm request failed", exception);
      } finally {
        if (connection != null) {
          connection.disconnect();
        }
      }
      final String finalAlbum = album;
      final String finalStats = stats;
      handler.post(() -> {
        if ((id == requestId) && isShowing()) {
          setLine(albumTextView, finalAlbum);
          setLine(statsTextView, finalStats);
        }
      });
    });
  }
}
