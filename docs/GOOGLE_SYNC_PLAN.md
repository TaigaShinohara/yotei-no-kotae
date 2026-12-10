# GOOGLE_SYNC_PLAN.md — Google Calendar 双方向同期（フェーズ2）方式確定

状態： **方式確定（2026-12-10）**。実装はまだ行っていない。本文書が方式と根拠の正本。
対象： 予定のこたえ v0.13.0（versionCode 14）時点のコードベース。

---

## 1. 結論：推奨は方式A（公式SDK / AuthorizationClient）

`com.google.android.gms:play-services-auth` の **AuthorizationClient**（`Identity.getAuthorizationClient(...).authorize(...)`）で認可し、Calendar API の呼び出し自体は既存と同じ素の HTTPS（HttpURLConnection）で行う。

理由（判断軸は §4 の比較表）：

1. **本人のコンソール作業が最小で、案内済みの手順がそのまま正解**。方式Aで必要なクライアントは「Android」種類のみで、すでに本人へ渡した手順カードのステップ4（Android種類＋パッケージ名＋SHA-1）は**訂正不要**。方式Bは追加で「デスクトップアプリ」種類のクライアント作成が必要になる（§3）。
2. **ワンタッチ接続の体験が最も良い**。アカウント選択と同意は Play services のネイティブUIで完結し、ブラウザへ飛ばない。2回目以降は `authorize()` が対話なしでアクセストークンを返す（同意が生きている限り）。
3. **端末に長期トークンを持たない**。リフレッシュトークンの保管・暗号化・失効処理を自前で持たずに済む（方式Bは自前保管が必須で、セキュリティ実装の保守が残る）。
4. **このVMでビルドが通ることを実地検証済み**（§2）。代償は AndroidX の混入と APK +約1.5MB。

GoogleSignIn（旧API）は非推奨であり、公式ドキュメント（Authorize access to Google user data｜Android Developers）が現行推奨として AuthorizationClient を挙げている。本計画もそれに従う。

---

## 2. 方式Aの実地検証（2026-12-10、このVMで実施）

本体ソースは壊さず、プロジェクトの使い捨てコピー（`.local/probe-auth/`、検証後に破棄可）で実施。

### 2.1 依存取得

- ローカルミラー（127.0.0.1:18080 の /google ルート）経由で `play-services-auth` のメタデータ・POM・AAR が取得できることを確認。バージョンは 22.0.0 まで存在。
- 21.4.0 の POM の直接依存： androidx.fragment 1.5.7 / androidx.loader 1.1.0 / play-services-auth-api-phone / play-services-auth-base / play-services-base 18.5.0 / play-services-basement 18.5.0 / play-services-fido / play-services-tasks。
- 22.0.0 の POM・AAR・basement 18.9.0 の POM もミラーから取得可（HTTP 200）を確認。22.0.0 は依存の形が 21.4.0 と同系統（fragment/loader＋GMS群＋kotlinx-coroutines 1.8.0）。

### 2.2 コンパイル・パッケージ検証（21.4.0）

- プローブ内容： `implementation("com.google.android.gms:play-services-auth:21.4.0")` を追加し、`Identity.getAuthorizationClient` / `AuthorizationRequest` / `Scope` を参照するだけの Kotlin ファイル（AuthProbe.kt）を追加。それ以外は v0.13.0 の実ソースそのまま。
- 結果： **BUILD SUCCESSFUL**（`:app:assembleRelease`、署名付き release APK を生成）。
  - 途中で1回失敗したが、原因は `:app:lintVitalAnalyzeRelease` の `For input string: "37.2"` で、これは ANDROID_BUILD_NOTES.md 既知の「AGP lint が android-37.2 プラットフォームの版文字列を読めない」問題で**アプリコード・依存追加とは無関係**（v0.13.0 の交付時にも同じ回避をした）。lint タスクを除外して再実行し成功。
  - Kotlin コンパイルは警告のみ（既存コード分）。AuthProbe のエラーなし＝SDK のクラス解決・API 面の確認OK。
- APK サイズ（minify 無効のまま、同条件比較）：
  - 現行 v0.13.0： 851,708 bytes
  - 方式Aプローブ： 2,411,718 bytes → **+1,560,010 bytes（約 +1.5MB、約2.8倍）**
- 引き込まれる AndroidX（releaseRuntimeClasspath の解決結果）： activity / annotation / arch.core / collection / concurrent-futures / core / core-ktx / customview / fragment / lifecycle（common・livedata-core・runtime・viewmodel・viewmodel-savedstate）/ loader / savedstate / tracing / versionedparcelable / viewpager の約17グループ。他に kotlinx-coroutines 1.6.1 が入る。
  - つまり「アプリコードに AndroidX 無し」という現在の性質は、方式Aを採ると**依存としては崩れる**（自前コードは引き続き素の View で書けるが、クラスパスと APK には AndroidX が入る）。この代償を受け入れるのが方式Aの前提。
- 22.0.0 の Gradle 解決ランは、VM内の他プロジェクトのビルドとビルドロックが競合し時間内に回らなかった。実装着手時に 22.0.0 で同じプローブを再実行してから本採用すること（§7）。

### 2.3 方式Aの前提・制約

- 端末に **Google Play services が必要**（ストア公開前提の本アプリでは実質問題なし。Play services の無い端末では同期だけが無効になり、アプリ単体機能は従来通り動く設計にする）。
- 公式手順では、バックエンドサーバと連携する場合にのみ「Web application」クライアントが追加で必要。本アプリはサーバを持たないので**不要**。
- アクセストークンの有効期限は約1時間。同期のたびに `authorize()` を呼んで取り直す（同意済みなら無対話）。端末に保存するのは「接続済みアカウントのメールアドレス」と同期状態だけ。

---

## 3. 方式Bの裏取り（SDK無し・Custom Tab＋PKCE）

Google 公式ドキュメント（OAuth 2.0 for Mobile & Desktop Apps／同 Installed apps 系ページ、2026-12-10 閲覧）で確認した事実：

1. **Android 種類のクライアントIDは、素の認可エンドポイント＋カスタムスキームのリダイレクトでは使えない。**
   - 公式ドキュメントのエラー解説に「Custom URI scheme is not supported on Android or Chrome apps」というエラーが明記されている。Android 種類のクライアントは SDK（Play services）経由のフローを前提にしており、ブラウザから直接 `https://accounts.google.com/o/oauth2/v2/auth` に投げる方式とは組み合わせられない。
   - したがって「Android 種類のクライアントをウェブの認可エンドポイントで使う」は**不可**。ここが今回の裏取りの要点。
2. **方式Bで作るべきクライアントは「デスクトップアプリ（Desktop app）」種類。**
   - Installed apps の公式フロー（認可コード＋PKCE、カスタムURIスキームのリダイレクト）はこの種類を前提に書かれている。リダイレクトURIは `com.example.app:/oauth2redirect` 形式（ピリオドを含む逆DNSスキーム）か、クライアントIDの逆表記スキーム。
   - **リダイレクトURIのコンソール登録は不要**（デスクトップアプリ種類には登録欄自体がなく、カスタムスキーム／ループバックは登録なしで受け付けられる）。アプリ側の AndroidManifest の intent-filter で受ける。なおループバックIPのリダイレクトはモバイルでは非推奨・廃止済みなので使わない。
   - トークン交換（`https://oauth2.googleapis.com/token`）で `client_secret` は任意（公式ドキュメントのパラメータ表で Optional。Android/iOS/Chrome 種類では「適用外」と明記）。デスクトップ種類にはシークレットが発行されるが、インストール型アプリは「秘密を保持できない公開クライアント」であり PKCE が必須とされている。
   - リフレッシュトークンは「installed applications では常に返される」（公式ドキュメント明記）。端末側で暗号化保管する実装が必須になる。
3. **「ウェブアプリケーション」種類は方式Bでは使えない。** リダイレクトURIの事前登録が必須で、登録できるのは http(s) のみ。カスタムスキームは登録できないため Custom Tab の戻り先にできない。
4. Google の現在のドキュメント構成自体が、モバイルアプリには SDK ガイド（developer.android.com/identity/authorization）へ誘導し、ループバック／OOB の廃止経緯でも「モバイルは推奨SDKへ移行」を繰り返している。方式B（デスクトップ種類を Android から使う）は**動作はするが Google の想定用途からは外れる**ため、将来のポリシー変更で塞がれるリスクが方式Aより高い。

### 方式Bを選ぶ場合の追加手順（参考）

- コンソールで「デスクトップアプリ」種類のクライアントを**追加で**作成（名前は任意）。Android 種類は方式Bでは使わない。
- 発行されたクライアントIDをアプリに埋め込む（シークレットは埋め込まない）。
- リダイレクトURIは `com.taigashinohara.yoteinokotae:/oauth2redirect` とし、Manifest に受信用 Activity の intent-filter を追加。

---

## 4. 比較表

| 判断軸 | 方式A（公式SDK・AuthorizationClient） | 方式B（SDK無し・Custom Tab＋PKCE） |
|---|---|---|
| 本人のコンソール作業 | **Android 種類のみ。案内済み手順のまま（訂正なし）** | デスクトップアプリ種類を**追加作成**し、クライアントIDの伝達が必要 |
| このVMでのビルド | **実証済み**（21.4.0 でフルビルド成功）。ただし AndroidX 約17グループ混入、APK +約1.5MB | 依存ゼロ〜小（Custom Tab を素のブラウザ起動で代替すればゼロ）。APK サイズ不変 |
| ワンタッチ接続の体験 | Play services のネイティブなアカウント選択＋同意UI。2回目以降は無対話でトークン取得 | ブラウザ／Custom Tab へ遷移。ブラウザ側で未ログインだとID・パスワード入力から。戻りの失敗モードも多い |
| トークン保管 | **端末に長期トークンを持たない**（Play services が管理） | リフレッシュトークンを端末に暗号化保管（AndroidKeyStore＋AES-GCM の自前実装と保守） |
| 保守性・将来リスク | Google の現行推奨API。ポリシー変更リスク低。代わりに GMS／AndroidX の版数追随が継続的に発生 | 依存ゼロで自前コードのみ。ただし Google の想定用途外（デスクトップ種類の流用）で、ポリシー変更リスクが相対的に高い。OAuth 実装そのものの保守も自前 |
| Play services の無い端末 | 同期不可（アプリ単体は動作） | 同期可能 |
| 既存アーキテクチャへの影響 | 「AndroidX 無し」が崩れる。マニフェストマージで GMS のメタデータ等が入る | 現行の性質を維持できる |

**判定： 方式Aを推奨。** 決め手は (1) 本人の作業が増えず案内済み手順が正解のまま、(2) 「ほかのユーザーもワンタッチで接続」という本人の目標に対して体験が最良、(3) 長期トークンの自前保管を避けられる、の3点。AndroidX 混入と +1.5MB は、ストア公開と他ユーザー提供を見据えると許容範囲と判断する。方式Bは「AndroidX を絶対に入れたくない／Play services の無い端末でも同期したい」が最優先になった場合の代替として残す。

---

## 5. 本人の手順（ステップ4の差し替え文面）

すでに渡した手順カードのステップ4は、推奨方式（A）では**内容の訂正は不要**。ただし「他の種類は作らなくてよい」ことを明示した完成文面に差し替える。ステップ1〜3・5は従来通り（プロジェクト作成／Calendar API 有効化／OAuth 同意画面＋テストユーザー追加＋**公開ステータスにすること**）。

> ### ステップ4： OAuth クライアントを作成（Android 種類・これ1つだけ）
> 1. 左メニュー「APIとサービス」→「認証情報」（新しい画面では「クライアント」）を開く
> 2. 「認証情報を作成」→「OAuth クライアント ID」を選ぶ
> 3. アプリケーションの種類は **「Android」** を選ぶ
> 4. 名前は自由（例： 予定のこたえ Android)
> 5. パッケージ名に `com.taigashinohara.yoteinokotae` を入れる
> 6. SHA-1 証明書フィンガープリントに `64:35:6F:05:44:86:E1:EB:26:1E:A0:93:54:AA:5C:41:05:D7:4F:81` を入れる
> 7. 「作成」を押す
>
> ※作るのはこの Android 種類 **1つだけ** でOK。「ウェブアプリケーション」や「デスクトップアプリ」は作らなくて大丈夫（アプリにサーバが無いため）。作成後にクライアントIDが表示されたら、その文字列をパソパソに教えてね（Android 用の ID は秘密情報ではないので、そのまま貼ってOK)。

補足（ステップ3に関わる既報の注意）： 同意画面が「テスト」のままだと、接続の同意は **7日で失効** して再ログインが必要になる。本人が使う分にも公開ステータス化が必要。警告なしの一般公開には別途 Google の OAuth 審査（プライバシーポリシーURL等）が必要で、これはストア公開の準備と合わせて行う（§7）。

---

## 6. アプリ側の実装計画（方式A）

### 6.1 依存と土台

- `app/build.gradle.kts` に `implementation("com.google.android.gms:play-services-auth:22.0.0")` を追加（着手時に 22.0.0 のプローブ再検証から。問題があれば検証済みの 21.4.0 を使う）。
- INTERNET 権限は既存（iCal 取り込みで宣言済み）。追加権限なし。
- 公式サンプルは Fragment＋ActivityResultLauncher 前提だが、本アプリは AndroidX 無しの単一 Activity 構成なので、`startIntentSenderForResult` ＋ `onActivityResult` で読み替える（AuthorizationClient の API 自体はそれで完結する）。

### 6.2 サインイン／認可フロー

- 設定画面の既存「Googleカレンダーとつなぐ」節（現在は iCal URL 貼り付け方式）に「Googleで接続」ボタンを置く。
- スコープは最小に： `https://www.googleapis.com/auth/calendar.events` ＋ `https://www.googleapis.com/auth/calendar.calendarlist.readonly`（同期対象カレンダーの一覧取得用）。アカウントのメールアドレス表示のため `openid email` も同時に要求し、userinfo エンドポイントでメールを取得して設定に表示する。
- `authorize()` の結果が `hasResolution()` のときだけ同意UI（PendingIntent）を起動。結果は `getAuthorizationResultFromIntent` で受ける。
- 切断は `revokeAccess()` ＋ ローカルの同期状態（対応表・syncToken）の消去。Google 側の予定は消さない。

### 6.3 トークン保管

- **長期トークンは端末に保存しない。** 同期の実行ごとに `authorize()` でアクセストークンを取得する（同意が生きていれば無対話、約1時間有効・Play services 側でキャッシュ）。
- 端末に保存するのは： 接続アカウントのメールアドレス、同期対象カレンダーの対応表、カレンダーごとの syncToken、最終同期時刻。いずれも既存の保存の仕組み（アプリ内ファイル）に載せる。

### 6.4 同期エンジン（新規ファイル `GoogleSync.kt` を想定）

- API 呼び出しは既存と同じ HttpURLConnection＋org.json（テストでも使っている素の JSON）で REST を直接叩く。Google API クライアントライブラリ（google-api-client 等）は入れない。
- **カレンダーの対応付け**： `calendarList.list` で取得した Google カレンダーと、アプリの名前付きカレンダー（CalDef）を対応付ける。既定は Google の primary ↔ アプリの既定カレンダー。設定で対応の変更・対象の追加ができるようにする。
- **取り込み（pull）**： カレンダーごとに `events.list`。
  - 初回はフル同期（期間は当面「過去3か月〜未来1年」を既定とし、ページングを最後まで回して `nextSyncToken` を保存）。
  - 2回目以降は `syncToken` で増分同期。削除された予定は `status=cancelled` で返るので、ローカル側は即消去せず**ゴミ箱へ**（既存の30日保持の仕組みに載せ、誤同期から復旧できるようにする）。
  - `410 Gone`（syncToken 失効）が返ったら、そのカレンダーの対応表をリセットしてフル同期からやり直す（公式ガイドの指定通り）。
  - 繰り返し予定は `singleEvents=false` でシリーズ本体＋例外（EXDATE／RECURRENCE-ID 相当）を受け取り、アプリの既存の繰り返しモデル（Core.kt の repeat 系フィールドと IcsCodec の写像規則）へ変換する。展開はアプリ側の既存ロジックに任せる。
- **送り出し（push）**： ローカルで作成・編集・削除した予定のうち、Google 対応カレンダーに属するものを `events.insert / patch / delete` で反映。
  - ローカル予定と Google 予定の対応表（ローカルID ↔ Google イベントID、カレンダーID、etag、Google の `updated`、ローカルの変更時刻、未送信フラグ）を保持する。
  - 更新時は etag を `If-Match` に付けて楽観ロック。`412` が返ったら競合として §6.5 の処理へ。
- **実行タイミング**： 設定の「今すぐ同期」ボタン＋アプリ起動時（前回から一定時間経過していれば）＋既存の AlarmManager の仕組みでの定期実行（数時間間隔）。Google の push 通知（watch チャネル）は Webhook を受けるサーバが必要なので使わない。
- **失敗の見せ方**： USE-04 の方針通り、黙って失敗しない。最終同期時刻と失敗理由を設定画面に表示し、リトライ可能にする。オフライン時は次回に送る未送信キューとして保持する。

### 6.5 競合解決の方針

- 原則： **最終更新の新しい方が勝つ**（Google 側は `updated`、ローカル側は変更時刻で比較）。
- 両方が前回同期以降に変わっていた場合は競合とみなし、新しい方を正とし、**負けた方をゴミ箱に残す**（黙って上書きで消さない）。設定画面に「同期で競合した予定」の件数が出るようにする。
- 削除 vs 編集の競合： 編集側を優先して復活させる（削除の取り消しはゴミ箱から可能なため、データを失わない側に倒す）。
- Google 由来の予定は新しい origin（例： `google`）で管理する。現行の `isReadOnly = origin != "local"` の規則のままだと Google 由来の予定が編集できなくなるため、**origin と編集可否を分離**する（Google 対応カレンダーに属する予定は編集可。iCal URL 由来は従来通り読み取り専用）。これは Core の小さな設計変更として実装時にテストを足す。

### 6.6 設定UI

- 既存の「Googleカレンダーとつなぐ」節を拡張する（新しい画面は作らない）：
  - 未接続： 「Googleで接続」ボタン＋説明（iCal 方式との違いを1行）。
  - 接続済み： アカウントのメールアドレス、同期対象カレンダーの対応表、「今すぐ同期」、最終同期時刻（失敗時は理由）、「接続を切る」。
- iCal URL 方式との重複注意： 同じ Google カレンダーを iCal 取り込みと API 同期の両方で入れると予定が二重になる。API 同期を接続した時点で、同じカレンダーと思われる iCal 取り込みは停止を案内する（自動で消すことはしない）。

### 6.7 テスト計画

- 同期エンジンの純ロジック部分（Google JSON ↔ CalEvent の写像、競合判定、syncToken の状態遷移、410 リカバリ）は Robolectric／単体テストで検証する（HTTP は差し替え可能な薄い層にする）。
- 画面のゴールデンは設定画面の接続状態表示が変わる分だけ再記録。
- 実機での同意フロー・実同期は実機待ち行列（このVMでは Play services の実挙動を確認できない）。

---

## 7. 未確定事項

1. **22.0.0 のフルビルド再検証**： 本書の実証は 21.4.0。実装の最初に 22.0.0 で同じプローブ（依存追加＋AuthProbe 相当）を回し、成功すれば 22.0.0 を採用、失敗すれば 21.4.0 で開始する。
2. **同意画面の公開と OAuth 審査**： 「テスト」のままだと同意が7日で失効する。一般公開（警告なし）には Google の OAuth 審査が必要で、プライバシーポリシーのURL・アプリのホームページ等の素材が要る。ストア公開準備と合わせて進める。本人の個人利用フェーズでは「公開ステータス＋未審査（警告画面は出るが使える）」が現実解。
3. **TimeTree の予定が入っている Google カレンダー**： 本人の TimeTree→Google 同期の設定に依存する。同期対象の既定（primary のみ／複数）を決める際に本人確認が要る。
4. **同期する期間の既定**： 初回フル同期の範囲（本書では過去3か月〜未来1年を仮置き）。大量の過去予定を取り込むかの判断は実装時に本人と確認。
5. **複数アカウント対応**： v1 の同期は1アカウントのみとする（複数アカウントは将来拡張）。
6. **CalDAV**： 本計画の対象外（CONCEPT の削減順では同期＞共有＞MCP書き込みで、Google 双方向を先に成立させる）。必要になったら別途方式検討。

---

## 参照（2026-12-10 閲覧）

- Authorize access to Google user data｜Android Developers（developer.android.com/identity/authorization）— AuthorizationClient の推奨、依存 `play-services-auth:22.0.0`、Android クライアント作成手順、Web クライアントはサーバ連携時のみ。
- OAuth 2.0 for Mobile & Desktop Apps／Installed apps｜Google for Developers（developers.google.com/identity/protocols/oauth2/native-app ほか）— installed app フロー、PKCE、カスタムスキーム、「Custom URI scheme is not supported on Android or Chrome apps」、client_secret の扱い、リフレッシュトークンは installed apps では常時返却。
- Loopback／OOB flow Migration Guide｜Google for Developers — モバイルは推奨 SDK へ移行、ループバックは Android クライアントで廃止。
- Synchronize resources efficiently｜Google Calendar API（developers.google.com/workspace/calendar/api/guides/sync）— syncToken による増分同期、410 Gone での全同期やり直し。
- プローブのビルドログ： `.local/probe-auth/probe-build.log`（1回目・lint既知問題で失敗）、`.local/probe-auth/probe-build2.log`（成功・依存ツリー含む）。プローブ一式は `.local/probe-auth/` にあり、破棄してよい使い捨て。
