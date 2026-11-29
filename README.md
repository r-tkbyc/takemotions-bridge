# TM Bridge

One Android helper app for the TakeMotions glasses apps on Even Realities G2.
Glasses apps run inside Even Hub's WebView and can't reach the phone's media sessions,
camera or mail on their own, so TM Bridge does that part and hands the result over on
this phone only.

TM Bridge (TakeMotions Bridge) puts the single-feature helpers into one app — one app to
install, one ongoing notification:

| Feature | For the glasses app | Port | Replaces |
|---|---|---|---|
| **Media** — now playing & controls | NowPlaying | 8766 | Media Bridge |
| **Captions** — English transcription of what's playing | NowPlaying | 8767 | Media Bridge (captions) |
| **Message** — Gmail · LINE · Discord | My Message Hub | 8769 | Message Bridge |
| **Camera** — rear camera preview & shutter | SelfieFinder (beta only) | 8768 | Camera Bridge |

The ports and every answer are the same as the single-feature bridges, so the glasses apps
work with either one unchanged.

**Every feature has its own switch, and all of them are off at first.** A feature that is
off opens no port, asks for no permission and reads nothing. Turn on only what you use.

> TM Bridge is an unofficial companion app made by TakeMotions. It is not made by or
> affiliated with Even Realities.

## Install

1. Download the APK from [Releases](../../releases/latest) and install it (sideload — your
   phone will ask you to allow installs from your browser or file manager).
2. Open **TM Bridge**. The screen has three tabs — **Media**, **Message**, **Camera** — and an
   **EN | 日本語** language switch at the top.
3. In each tab you need: turn on its switch, then allow what the **Status** section asks for.
4. (Recommended) Allow **Background** (no battery restrictions) so the bridge keeps answering
   while the phone sleeps in a pocket. On Xiaomi phones, also open App settings, set Battery
   saver to *No restrictions* and turn on *Autostart*.

Android 8.0 or newer. Captions need Android 12+, Camera needs Android 10+; on older phones
those two say so and everything else works as usual.

### Moving from Media Bridge / Message Bridge / Camera Bridge

You don't have to move — the single-feature bridges keep working. If you do:

1. **Turn the old bridge's switch off first.** Both apps use the same port, so only one can
   answer. While the old one holds the port, TM Bridge shows *Resting — port … is in use* and
   takes over by itself within about 5 seconds once the port is free.
2. Turn on the same feature in TM Bridge.
3. Once it works, you can uninstall the old bridge.

Settings are not carried over (they belong to the other app). For **Message**, add your
Gmail accounts again and paste TM Bridge's key into My Message Hub once — the old Message
Bridge's key does not work here.

## The features

### Media (port 8766)

Gives NowPlaying what's playing on this phone (title, artist, position…) and lets the ring
control it: play / pause / next / previous / volume / seek.

Android only lets an app list media sessions if it has **Notification access**. For Media,
no notification is read, stored or sent.

### Captions (port 8767)

Turns English speech in whatever is playing into text for NowPlaying (NowPlaying does any
translation). Uses Google's on-device speech recognition (ML Kit); the audio never leaves
the phone and is never written to a file.

Android asks for screen-capture permission each session — that permission is how it hands
over the playback sound; no picture is used. Captions also ask for the microphone
permission, but **the microphone is never opened**: Android routes captured playback sound
through that same permission. Captions switch themselves off when the phone restarts.
While captions run, Android may hide the text of your notifications, as it does during
screen sharing.

### Message (port 8769)

Gives My Message Hub your new messages. Each source has its own switch:

- **Gmail** — up to 3 accounts (Gmail or Google Workspace). Signs in with a Google
  **app password** (2-Step Verification must be on, then create one at
  myaccount.google.com/apppasswords). Only mail in the Primary tab that arrives after you
  added the account is picked up. Gmail is opened **read-only**: nothing is marked read,
  moved, deleted or sent.
- **LINE** / **Discord** — read from their notifications, only while that switch is on.

My Message Hub must show the **key** from TM Bridge's Message tab before it gets anything.
Copy it there and paste it into My Message Hub's settings in the Even app (once).

### Camera (port 8768)

For SelfieFinder, which is available as a beta only. Serves a small grey preview of the
rear camera and takes the photo when the glasses app asks; photos are saved to
`DCIM/SelfieFinder` at full resolution. The camera is opened only while the glasses app asks
for it, and closed by itself after 15 seconds without a request.

After a reboot, open TM Bridge once: Android only lets the camera be used by a service that
was started while the app was open. (Media and Message come back by themselves — on Xiaomi
phones only with Autostart allowed. Opening the app brings them back in any case.)

The tab has a **self test** that shows the exact frame the glasses would get and can take a
test photo — no glasses needed.

## Privacy

- **Everything stays on the phone.** The only connection that leaves it is Gmail's own
  IMAP server (`imap.gmail.com`), and only while Gmail is switched on.
- All servers listen on **127.0.0.1 only** — never reachable from outside the phone.
- **Notification access** is one Android permission shared by Media and Message. What the
  app does with it is all in
  [`NotificationAccessService.kt`](app/src/main/java/com/takemotions/bridge/core/NotificationAccessService.kt):
  - Media: only the handle Android requires to list media sessions — no notification is read.
  - Gmail: a doorbell — only *which app* posted is checked, never the notification's text.
  - LINE / Discord: the text of that app's notifications is read only while its switch is on.
  - Notifications of every other app are ignored.
- Gmail app passwords are encrypted with a key kept in this phone's keystore and are used
  only to sign in to Gmail.
- Kept in the app's private storage, for the glasses: the newest 20 mails per Gmail account
  (attachments are never downloaded — only their names) and the newest 30 LINE / Discord
  messages per app. Switching a source off stops reading it but keeps what was kept; the
  *Clear* buttons in the Message tab and removing an account delete it.
- Camera preview frames are small grey images kept in memory for the next request; they are
  never stored. Photos are saved only to `DCIM/SelfieFinder`.
- **Note:** like any local server, 127.0.0.1 can be reached by other apps on the same phone
  while a feature is on. Message answers only to its key; Media, Captions and Camera answer
  anyone on the phone. Turn off what you don't use.

## Endpoint contract

Same as the single-feature bridges. CORS `*` and `Cache-Control: no-store` on every
response, so an Even Hub WebView can `fetch()` it. The HTTP method is not checked.
A feature that is off = its port is closed (connection refused).

```
Media — 127.0.0.1:8766
GET /media
  -> {"playing":bool,"state":"playing|paused|stopped|buffering|unknown|none",
      "package":..,"app":..,"title":..,"artist":..,"album":..,
      "position":ms,"duration":ms,"live":bool,
      "canSeek":bool,"volume":n,"volumeMax":n,"enabled":true}
GET /media/<play|pause|playpause|next|prev|volup|voldown|seek>
  -> {"ok":bool,"action":..}      seek takes ?pos=<ms> or ?by=<ms> and adds "position"
GET /health
  -> {"ok":true,"media":bool,"caption":bool,"captionRunning":bool,"version":".."}

Captions — 127.0.0.1:8767 (open only while captions run)
GET /caption
  -> {"app":"caption-bridge","running":bool,"status":"starting|ok|silent|stopped",
      "engine":..,"language":"en","translation":false,"silentForSec":n,"seq":n,
      "partial":"…","lines":[{"id":n,"text":..,"ja":null,"t":ms}, …]}   last 10, oldest first
     "seq" bumps on every change; the same seq means nothing new.
GET /health
  -> {"ok":true,"caption":true,"running":bool}

Camera — 127.0.0.1:8768
GET /health   -> {"ok":true,"app":"camera-bridge","version":"..","camera":"closed|opening|open|error"}
GET /state    -> camera state, settings, zoom / exposure and their ranges, rotation, frameSeq, photos
GET /camera/open?aspect=4:3&size=large&quality=soft6&zoom=1.0&ev=0    (all optional)
     aspect = 4:3 | 16:9 | 1:1, size = large | small, quality = photo | soft8 | soft6
GET /camera/set?...      same parameters, applied live
GET /camera/close
GET /preview?since=N&wait=M
  -> image/png (8-bit grey) newer than N, waiting up to M ms (default 600, max 3000)
     204 = no new frame yet, 503 = camera not open. Headers: X-Seq, X-Width, X-Height, X-Orientation
GET /capture  -> {"ok":true,"name":"SF_….jpg","uri":"content://…","photos":n,"error":null}

Message — 127.0.0.1:8769
Every endpoint except /health needs the header  X-Bridge-Key: <key shown in the app>  (401 otherwise)
GET /health
  -> {"ok":true,"app":"message-bridge","version":"..","authorized":bool,"accounts":[Account…]}
     accounts are listed only with the right key
GET /messages?rev=R
  -> {"ok":true,"rev":"R2","accounts":[Account…],"messages":[Message…]}   newest first, ≤20 per account
     when R is the current rev: {"ok":true,"rev":"R","unchanged":true,"accounts":[…]}
GET /check    -> {"ok":true}   starts a Gmail check right away
GET /chats?rev=R
  -> {"ok":true,"rev":"R2","capture":bool,"chats":[Chat…]}   newest first, ≤30 per app
     capture = LINE or Discord is switched on. Same "unchanged" shortcut as /messages.

Account = {address, state:"idle|checking|ok|error", lastCheck, lastOk (epoch ms, 0 = never), error}
Message = {id, source:"gmail", account, from:{name,address}, to:[..], cc:[..], date:"ISO 8601",
           subject, body (plain text), attachments:[file names], read:bool}
Chat    = {id, source:"line|discord", conversation ("" = one-to-one), sender, text,
           date:"ISO 8601", capture:{via, length, notifTextLength, notifBigTextLength}}
```

The `"app"` values (`caption-bridge`, `camera-bridge`, `message-bridge`) are kept from the
single-feature bridges so existing clients keep parsing; `"version"` is TM Bridge's version.

## Build

Open in Android Studio and Run, or:

```
./gradlew assembleDebug      # debug APK
./gradlew assembleRelease    # release APK (unsigned unless keystore.properties is present)
./gradlew test               # mail parsing checks, run on the PC
```

- Package: `com.takemotions.bridge`
- minSdk 26 (Android 8.0), targetSdk 36

Built with [NanoHTTPD](https://github.com/NanoHttpd/nanohttpd),
[CameraX](https://developer.android.com/media/camera/camerax),
[ML Kit](https://developers.google.com/ml-kit) (on-device speech recognition),
[Eclipse Angus Mail](https://github.com/eclipse-ee4j/angus-mail) and
[jsoup](https://jsoup.org/).

---

Made by TakeMotions · [@r_tkbyc](https://x.com/r_tkbyc)
