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
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.CompoundButton;
import android.widget.Spinner;
import android.widget.EditText;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.watea.radio_upnp.R;
import com.watea.radio_upnp.model.Radios;
import com.watea.radio_upnp.service.Scrobbler;

import org.json.JSONObject;

import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

// Scrobbling page: Last.fm and ListenBrainz accounts
class ScrobbleController {
  @NonNull
  private final MainActivity mainActivity;
  @NonNull
  private final SharedPreferences sharedPreferences;
  private final ExecutorService executor = Executors.newSingleThreadExecutor();
  private final Handler handler = new Handler(Looper.getMainLooper());
  @Nullable
  private Page page;

  ScrobbleController(@NonNull MainActivity mainActivity) {
    this.mainActivity = mainActivity;
    sharedPreferences = Radios.getAppPreferences(mainActivity);
  }

  void show() {
    if (page == null) {
      page = build();
    }
    page.show();
  }

  @NonNull
  private String get(int key) {
    return sharedPreferences.getString(mainActivity.getString(key), "");
  }

  private void put(int key, @NonNull String value) {
    sharedPreferences.edit().putString(mainActivity.getString(key), value).apply();
  }

  // Field saved as typed
  private void bind(@NonNull EditText editText, int key, @Nullable Runnable onChange) {
    editText.setText(get(key));
    editText.addTextChangedListener(new TextWatcher() {
      @Override
      public void beforeTextChanged(CharSequence s, int start, int count, int after) {
      }

      @Override
      public void onTextChanged(CharSequence s, int start, int before, int count) {
      }

      @Override
      public void afterTextChanged(Editable editable) {
        put(key, editable.toString().trim());
        if (onChange != null) {
          onChange.run();
        }
      }
    });
  }

  private void bind(@NonNull CompoundButton compoundButton, int key) {
    compoundButton.setChecked(sharedPreferences.getBoolean(mainActivity.getString(key), false));
    compoundButton.setOnCheckedChangeListener((button, isChecked) ->
      sharedPreferences.edit().putBoolean(mainActivity.getString(key), isChecked).apply());
  }

  @NonNull
  private Page build() {
    final View view = LayoutInflater.from(mainActivity).inflate(R.layout.view_scrobble, null);
    // Last.fm
    final TextView lastFmStatus = view.findViewById(R.id.lastfm_status_text_view);
    final Runnable showLastFmStatus = () -> lastFmStatus.setText(get(R.string.key_lastfm_session).isEmpty() ?
      mainActivity.getString(R.string.scrobble_not_connected) :
      mainActivity.getString(R.string.scrobble_connected, get(R.string.key_lastfm_session_user)));
    final CompoundButton lastFmSwitch = view.findViewById(R.id.lastfm_enabled_switch);
    bind(lastFmSwitch, R.string.key_lastfm_enabled);
    bind(view.findViewById(R.id.lastfm_username_edit_text), R.string.key_lastfm_username, null);
    bind(view.findViewById(R.id.lastfm_api_key_edit_text), R.string.key_lastfm_api_key, null);
    bind(view.findViewById(R.id.lastfm_secret_edit_text), R.string.key_lastfm_secret, null);
    final EditText passwordEditText = view.findViewById(R.id.lastfm_password_edit_text);
    showLastFmStatus.run();
    view.findViewById(R.id.lastfm_connect_button).setOnClickListener(v -> {
      final String username = get(R.string.key_lastfm_username).trim();
      final String apiKey = get(R.string.key_lastfm_api_key).trim();
      final String secret = get(R.string.key_lastfm_secret).trim();
      final String password = passwordEditText.getText().toString();
      lastFmStatus.setText(R.string.scrobble_connecting);
      executor.execute(() -> {
        String error = null;
        try {
          // auth.getMobileSession: password is used once, only the session key is kept
          final Map<String, String> params = new TreeMap<>();
          params.put("method", "auth.getMobileSession");
          params.put("username", username);
          params.put("password", password);
          params.put("api_key", apiKey);
          params.put("api_sig", Scrobbler.sign(params, secret));
          params.put("format", "json");
          final JSONObject answer = new JSONObject(Scrobbler.postForm(Scrobbler.LAST_FM_URL, params));
          final JSONObject session = answer.optJSONObject("session");
          if (session == null) {
            error = answer.optString("message", "?");
          } else {
            put(R.string.key_lastfm_session, session.getString("key"));
            put(R.string.key_lastfm_session_user, session.optString("name", username));
          }
        } catch (Exception exception) {
          error = exception.getMessage();
        }
        final String finalError = error;
        handler.post(() -> {
          passwordEditText.setText("");
          if (finalError == null) {
            showLastFmStatus.run();
            // Connected: scrobbling on
            lastFmSwitch.setChecked(true);
          } else {
            lastFmStatus.setText(mainActivity.getString(R.string.scrobble_failed, finalError));
          }
        });
      });
    });
    // ListenBrainz
    final TextView listenBrainzStatus = view.findViewById(R.id.listenbrainz_status_text_view);
    final CompoundButton listenBrainzSwitch = view.findViewById(R.id.listenbrainz_enabled_switch);
    bind(listenBrainzSwitch, R.string.key_listenbrainz_enabled);
    bind(view.findViewById(R.id.listenbrainz_username_edit_text), R.string.key_listenbrainz_username, null);
    // Server: official ListenBrainz or a compatible one at a given URL
    final Spinner serverSpinner = view.findViewById(R.id.listenbrainz_server_spinner);
    final View urlGroup = view.findViewById(R.id.listenbrainz_url_group);
    serverSpinner.setAdapter(new ArrayAdapter<>(mainActivity, R.layout.view_spinner_item,
      new String[]{mainActivity.getString(R.string.listenbrainz_server_official), mainActivity.getString(R.string.listenbrainz_server_custom)}));
    final int server = sharedPreferences.getInt(mainActivity.getString(R.string.key_listenbrainz_server), 0);
    serverSpinner.setSelection(server, false);
    urlGroup.setVisibility((server == 1) ? View.VISIBLE : View.GONE);
    serverSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
      @Override
      public void onItemSelected(AdapterView<?> parent, View itemView, int position, long id) {
        sharedPreferences.edit().putInt(mainActivity.getString(R.string.key_listenbrainz_server), position).apply();
        urlGroup.setVisibility((position == 1) ? View.VISIBLE : View.GONE);
        listenBrainzStatus.setText("");
      }

      @Override
      public void onNothingSelected(AdapterView<?> parent) {
      }
    });
    bind(view.findViewById(R.id.listenbrainz_url_edit_text), R.string.key_listenbrainz_url, () -> listenBrainzStatus.setText(""));
    bind(view.findViewById(R.id.listenbrainz_token_edit_text), R.string.key_listenbrainz_token, () -> listenBrainzStatus.setText(""));
    view.findViewById(R.id.listenbrainz_check_button).setOnClickListener(v -> {
      final String token = get(R.string.key_listenbrainz_token).trim();
      final String username = get(R.string.key_listenbrainz_username).trim();
      listenBrainzStatus.setText(R.string.scrobble_connecting);
      executor.execute(() -> {
        String message;
        boolean isValid = false;
        try {
          final JSONObject answer = new JSONObject(Scrobbler.get(
            Scrobbler.getListenBrainzUrl(mainActivity, sharedPreferences) + "validate-token", "Token " + token));
          if (answer.optBoolean("valid", false)) {
            isValid = true;
            final String user = answer.optString("user_name");
            message = (username.isEmpty() || username.equalsIgnoreCase(user)) ?
              mainActivity.getString(R.string.scrobble_connected, user) :
              mainActivity.getString(R.string.listenbrainz_user_mismatch, user, username);
          } else {
            message = mainActivity.getString(R.string.scrobble_failed, answer.optString("message", "?"));
          }
        } catch (Exception exception) {
          message = mainActivity.getString(R.string.scrobble_failed, exception.getMessage());
        }
        final String finalMessage = message;
        final boolean finalIsValid = isValid;
        handler.post(() -> {
          listenBrainzStatus.setText(finalMessage);
          // Valid token: scrobbling on
          if (finalIsValid) {
            listenBrainzSwitch.setChecked(true);
          }
        });
      });
    });
    // Last submission per service, refreshed each time the page is shown
    final TextView lastFmLast = view.findViewById(R.id.lastfm_last_text_view);
    final TextView listenBrainzLast = view.findViewById(R.id.listenbrainz_last_text_view);
    final Runnable showLast = () -> {
      final String lastFm = get(R.string.key_lastfm_status);
      final String listenBrainz = get(R.string.key_listenbrainz_status);
      lastFmLast.setText(lastFm.isEmpty() ? mainActivity.getString(R.string.scrobble_none_yet) : mainActivity.getString(R.string.scrobble_last, lastFm));
      listenBrainzLast.setText(listenBrainz.isEmpty() ? mainActivity.getString(R.string.scrobble_none_yet) : mainActivity.getString(R.string.scrobble_last, listenBrainz));
    };
    showLast.run();
    return new Page(mainActivity, R.string.title_scrobble).setView(view).setOnShow(showLast);
  }
}
