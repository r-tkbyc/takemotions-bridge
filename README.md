# TM Bridge

[日本語訳は下にあります](#日本語)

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

You don't have to move right away — the single-feature bridges keep working for now.
**NowPlaying users:** NowPlaying v2.3.0 still works with Media Bridge, but from its next
version it will support TM Bridge only — please move over. To move:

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

## 日本語

TakeMotions の Even Realities G2 用グラスアプリのための、ひとつにまとめた Android 補助アプリです。グラスアプリは Even Hub の WebView の中で動くため、スマホの再生中の情報・カメラ・メールに自分では手が届きません。TM Bridge がその部分を受け持ち、結果をこのスマホの中だけで渡します。

TM Bridge（TakeMotions Bridge）は、機能ごとに分かれていた補助アプリをひとつにまとめたものです。入れるアプリも、常駐の通知もひとつで済みます。

| 機能 | 使うグラスアプリ | ポート | 置き換えるもの |
|---|---|---|---|
| **メディア** — 再生中の情報と操作 | NowPlaying | 8766 | Media Bridge |
| **字幕** — 再生中の英語の文字起こし | NowPlaying | 8767 | Media Bridge（字幕） |
| **メッセージ** — Gmail・LINE・Discord | My Message Hub | 8769 | Message Bridge |
| **カメラ** — 背面カメラのプレビューと撮影 | SelfieFinder（ベータ版のみ） | 8768 | Camera Bridge |

ポート番号と受け渡しの形は分かれていた頃と同じなので、グラスアプリはどちらとでもそのまま動きます。

**機能ごとにスイッチがあり、最初はすべてオフです。** オフの機能はポートを開かず、許可も求めず、何も読みません。使うものだけオンにしてください。

> TM Bridge は TakeMotions が作った非公式の補助アプリです。Even Realities が作ったものではなく、関係もありません。

### インストール

1. [Releases](../../releases/latest) から APK をダウンロードしてインストールします（Play ストアの外のアプリなので、ブラウザやファイル管理アプリからのインストールを許可するよう聞かれます）。
2. **TM Bridge** を開きます。**メディア**・**メッセージ**・**カメラ** の 3 つのタブがあり、上部の **EN | 日本語** で言語を切り替えられます（最初は英語で開きます）。
3. 使う機能のタブでスイッチをオンにし、「状態」の欄が求める許可を出します。
4. （おすすめ）**バックグラウンド**を許可（電池の制限なし）すると、ポケットの中でスマホがスリープしても答え続けます。Xiaomi のスマホでは「アプリの設定」も開き、バッテリーセーバーを「制限なし」に、「自動起動」をオンにしてください。

Android 8.0 以上。字幕は Android 12 以上、カメラは Android 10 以上が必要です。それより古いスマホではその 2 つだけ使えない旨が表示され、ほかは普通に動きます。

### Media Bridge / Message Bridge / Camera Bridge から乗り換える場合

すぐに乗り換える必要はありません。機能ごとの Bridge も今は動きます。**NowPlaying をお使いの方へ:** NowPlaying v2.3.0 は Media Bridge でも動きますが、次の版からは TM Bridge のみの対応になります。早めに乗り換えてください。乗り換えるときは:

1. **先に古い Bridge のスイッチをオフにします。** 同じポートを使うので、答えられるのはどちらか一方です。古い方がポートを使っている間、TM Bridge は「休み中：ポート … を別のアプリが使っています」と表示し、空いてから 5 秒ほどで自動的に引き継ぎます。
2. TM Bridge で同じ機能をオンにします。
3. 動いたら、古い Bridge はアンインストールしてかまいません。

設定は引き継がれません（別のアプリのものなので）。**メッセージ**は Gmail のアカウントを追加し直し、TM Bridge の鍵を My Message Hub に 1 回貼り直してください。古い Message Bridge の鍵はここでは使えません。

### 各機能

**メディア（8766）** — スマホで再生中の情報（曲名・アーティスト・再生位置など）を NowPlaying に渡し、リングからの操作（再生・一時停止・次へ・前へ・音量・シーク）を中継します。Android は「通知へのアクセス」が無いと再生中のアプリを一覧できません。メディアの機能では、通知を読むことも、保存・送信することもありません。

**字幕（8767）** — 再生中の英語の話し声を文字にして NowPlaying に渡します（翻訳は NowPlaying 側）。Google の端末内の音声認識（ML Kit）を使い、音声はスマホの外に出ず、ファイルにも保存しません。Android は毎回、画面キャプチャの許可を求めます — 再生音を渡すための許可で、映像は使いません。マイクの許可も求めますが、**マイクは一度も開きません**（取り込んだ再生音にも同じ許可が使われるため）。スマホを再起動すると字幕はオフに戻ります。字幕が動いている間は、画面共有中と同じように通知の中身が隠れることがあります。

**メッセージ（8769）** — 新しいメッセージを My Message Hub に渡します。取り込み元ごとにスイッチがあります。

- **Gmail** — 最大 3 アカウント（Gmail または Google Workspace）。Google の**アプリ パスワード**でサインインします（2 段階認証をオンにしてから myaccount.google.com/apppasswords で作成）。アカウントを追加した後に届いた、メイン タブのメールだけを取り込みます。Gmail は**読み取り専用**で開き、既読にする・移動・削除・送信はしません。
- **LINE** / **Discord** — それぞれのスイッチがオンの間だけ、そのアプリの通知から読み取ります。

My Message Hub は、TM Bridge のメッセージ タブにある**鍵**を示さないと何も受け取れません。鍵をコピーし、Even アプリの My Message Hub の設定に貼ってください（1 回だけ）。

**カメラ（8768）** — ベータ版のみの SelfieFinder 用です。背面カメラの小さなグレーのプレビューを渡し、グラスアプリの合図で撮影します。写真はフル解像度で `DCIM/SelfieFinder` に保存されます。カメラはグラスアプリが求めている間だけ開き、15 秒間要求が無ければ自動で閉じます。

スマホの再起動後は TM Bridge を 1 回開いてください（アプリを開いている間に始めたサービスでないとカメラを使えない、という Android の決まりのため）。メディアとメッセージは自動で戻ります（Xiaomi では自動起動の許可が必要。アプリを開けばどのみち戻ります）。カメラ タブの**セルフテスト**で、グラスに送られる画像の確認とテスト撮影ができます（グラス不要）。

### プライバシー

- **やり取りはすべてスマホの中で完結します。** 外へつながるのは Gmail 本体の IMAP サーバー（`imap.gmail.com`）だけで、Gmail をオンにしている間だけです。
- サーバーはすべて **127.0.0.1 だけ**で待ち受け、スマホの外からは届きません。
- **通知へのアクセス**は、メディアとメッセージで共通の Android の許可です。それで何をするかは、すべて [`NotificationAccessService.kt`](app/src/main/java/com/takemotions/bridge/core/NotificationAccessService.kt) にあります:
  - メディア: 再生中のアプリを一覧するために Android が求める手続きだけ。通知は読みません。
  - Gmail: 呼び鈴として、通知を出したのが*どのアプリか*だけを見ます。通知の文面は読みません。
  - LINE / Discord: そのスイッチがオンの間だけ、そのアプリの通知の文面を読みます。
  - ほかのアプリの通知はすべて無視します。
- Gmail のアプリ パスワードは、このスマホのキーストアにある鍵で暗号化し、Gmail へのサインインにだけ使います。
- グラスのためにアプリ専用の保存領域に残すもの: Gmail はアカウントごとに最新 20 通（添付ファイルはダウンロードせず、名前だけ）、LINE / Discord はアプリごとに最新 30 件。取り込み元をオフにすると読み取りは止まりますが、残したものは消えません。メッセージ タブの「クリア」ボタンやアカウントの削除で消えます。
- カメラのプレビュー画像は、次の要求のためにメモリに置く小さなグレー画像で、保存はしません。写真は `DCIM/SelfieFinder` にだけ保存します。
- **注意:** どのローカル サーバーも同じですが、機能がオンの間、127.0.0.1 には同じスマホのほかのアプリも接続できます。メッセージは鍵が合うときだけ答えますが、メディア・字幕・カメラは誰にでも答えます。使わない機能はオフにしてください。

受け渡しの形とビルドの方法は、上の英語の節（Endpoint contract / Build）をご覧ください。

---

Made by TakeMotions · [@r_tkbyc](https://x.com/r_tkbyc)
