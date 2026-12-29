# Feeds: a self-hosted RSS reader

A small RSS reader for one person: a single-file Python backend that runs on a NAS or any always-on machine,
and an Android app that reads from it.

- **Backend** (`app.py`): Python 3.8+, standard library only, SQLite. Polls your feeds politely (conditional GET,
  per-host spacing, backoff), keeps read/star state, finds a site's feed from its address, serves a JSON API.
- **App** (`android/`): Kotlin + Jetpack Compose. Unread list, per-feed colours and icons, in-app browser, add a
  feed by address or by sharing a page to the app, Hacker News comments screen.
- **Hacker News tab**: subscribe to `https://news.ycombinator.com/rss` and its front page becomes a tab of its
  own, like the site (rank, points, comment counts), instead of filling the unread list. The server reads the
  30 front-page stories from the official Hacker News API every 10 minutes; they still take part in the rating
  and the daily digest, and an unread story is marked read 3 days after it left the front page.
- **Optional AI** (free Gemini API key): article summaries, a topic and an interest score for every post
  ("Sort by interest", Topics), and a daily digest of the best new posts.

## Backend

```sh
cp rss-reader.config.example rss-reader.config && chmod 600 rss-reader.config
python3 -c "import secrets; print(secrets.token_urlsafe(32))"    # put this in TOKEN=
sh run.sh                                                         # or: python3 app.py
```

Start `run.sh` at boot (cron `@reboot`, a NAS task scheduler, ...). Data lives in the `data/` folder.
`python3 app.py --import <file>` imports a Feeder export; `python3 app.py --repair` looks for feeds that moved.

The API has no accounts: one long random key (`X-Reader-Key` header). Keep it on your own network, or put it
behind a tunnel or VPN. The app can also send Cloudflare Access service-token headers to its "away" address.

### Daily digest notification

With `GEMINI_KEY` set, the reader makes a digest at `DIGEST_AT` and, if `DIGEST_WEBHOOK` is set, POSTs
`{"title", "message", "count"}` to it. A Home Assistant automation for that:

```yaml
- id: feeds_morning_digest
  alias: "Feeds: morning digest"
  triggers:
    - trigger: webhook
      webhook_id: REPLACE_WITH_A_LONG_RANDOM_ID
      allowed_methods: [POST]
      local_only: true
  actions:
    - action: notify.mobile_app_YOUR_PHONE
      data:
        title: "{{ trigger.json.title }}"
        message: "{{ trigger.json.message }}"
        data:
          clickAction: app://com.muthuraj.feeds
```

## App

```sh
cd android
./gradlew :app:assembleDebug
```

Enter the backend address and key on first start. A release build is signed when a keystore settings file exists
next to the build (see `android/app/build.gradle.kts`).

The Gradle property `feeds.personal=true` bakes your own addresses, key and Cloudflare token (from the private
settings file described in `android/server.properties.example`) into the APK so nothing has to be typed.
**Never publish an APK built that way.**

## Privacy

The backend talks only to the sites you subscribe to (for the Hacker News front page: the official Hacker News
API) and, if you set a key, to the Gemini API (article text, post titles and your interest text are sent to Google). The app talks to your backend and, for the comments
screen, to the public Hacker News APIs.
