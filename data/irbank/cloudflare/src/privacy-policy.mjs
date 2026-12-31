const POLICY_HTML = `<!doctype html>
<html lang="ja">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <meta name="description" content="Diview Androidアプリのプライバシーポリシー。端末内データ、市場データ通信、お問い合わせ、Google Driveバックアップの取扱いを説明します。">
  <title>Diview プライバシーポリシー</title>
  <style>
    :root { color-scheme: light; font-family: system-ui, -apple-system, "Noto Sans JP", sans-serif; }
    body { margin: 0; background: #f5f7f6; color: #182522; line-height: 1.75; }
    main { box-sizing: border-box; max-width: 800px; margin: 0 auto; padding: 32px 20px 64px; }
    h1 { line-height: 1.35; font-size: clamp(1.7rem, 5vw, 2.3rem); }
    h2 { margin-top: 2rem; font-size: 1.2rem; }
    p, li { font-size: 1rem; }
    .updated { color: #50625c; font-size: .9rem; }
    a { color: #08764f; }
  </style>
</head>
<body>
<main>
  <h1>Diview プライバシーポリシー</h1>
  <p class="updated">最終更新日：2026年12月9日</p>
  <p>このポリシーは、Diview Androidアプリが利用者の情報をどのように保存・送信・削除するかを説明します。</p>

  <h2>1. 端末内で管理する情報</h2>
  <p>保有数量、取得単価、口座種別、資産額、配当・株価の補正値、通知設定などは、通常のアプリ利用では利用者の端末内に保存します。保有中またはウォッチリストに登録した銘柄の市場データ取得では、対象の銘柄コードが市場データ要求に含まれることがありますが、保有数量や取得単価は送信しません。利用者が選んだ保存先へ出力するCSV・JSONファイルは、出力先で平文として扱われることがあります。</p>

  <h2>2. 市場データ通信と技術情報</h2>
  <p>銘柄検索、市場データ、財務情報、配当情報、為替レートを提供するため、検索語、銘柄コード、対象期間、通貨ペアなど機能に必要なリクエスト情報をDiviewのオンラインサービスや情報提供先へ送信します。保有中またはウォッチリストに登録した銘柄の市場データを取得する場合、その対象銘柄コードがリクエストに含まれます。保有数量、取得単価、口座種別、資産額は市場データ要求に含めません。通信先のインフラでは、通信の処理・保護・障害対応のため、IPアドレス、アクセス日時、リクエスト情報が処理または記録される場合があります。</p>

  <h2>3. お問い合わせ</h2>
  <p>お問い合わせを送信すると、入力したカテゴリ・本文と、任意で入力した氏名・メールアドレスが受付サーバーへ送信されます。診断情報の添付を有効にした場合は、AndroidのAPIレベルとアプリのバージョンも送信されます。送信前の下書きは端末内に保存されます。問い合わせ内容は対応のため受付サーバー（Cloudflare D1）に保存し、D1内の受付情報は作成から90日後に削除します。メール通知機能が有効な場合、本文や入力した連絡先を含む受付内容をメール配信サービス経由で開発者へ通知します。通知メールの写しは受信アカウントにも保存される場合があり、その保管・削除はメールサービスと受信アカウントの設定に従います。</p>

  <h2>4. Google Driveバックアップ</h2>
  <p>この機能は任意です。利用者がGoogleアカウントを選び、バックアップまたは復元を実行した場合に、Googleの認証サービスとDrive APIを利用します。アプリが要求するDrive権限は、アプリが作成したファイルと利用者が選択したファイルを扱うためのものです。</p>
  <p>新形式のバックアップには、銘柄、株数、取得単価、ウォッチリスト、編集データが含まれます。ファイルは端末上で、利用者が設定したパスフレーズからPBKDF2-HMAC-SHA-256で導出した鍵を使ってAES-256-GCMで暗号化してからGoogle Driveへ送ります。パスフレーズはアプリに保存せず、Diviewのサーバーへ送信しません。パスフレーズを忘れると新形式のファイルを復元できません。Google Driveに保存されたファイルの保管・削除はGoogleのサービス条件にも従います。</p>
  <p>以前の形式で保存したDVMバックアップは新形式のパスフレーズ保護へ自動変換されません。新形式の書き出しは別のファイル名で作成するため、古いファイルがGoogle Driveに残ることがあります。不要になった古いファイルは、利用者がGoogle Driveから削除してください。</p>

  <h2>5. Androidのバックアップと端末間転送</h2>
  <p>アプリは復元用の自動バックアップファイルをアプリ専用領域に作成します。このファイルは主要な保存データと同じ暗号化方式ではありません。Androidのバックアップ設定、端末の暗号化機能、OSの仕様によって、アプリデータがGoogleのバックアップまたは端末間転送の対象になることがあります。バックアップの実行・保持・消去はAndroidとGoogleの設定に従い、アプリの「ローカルデータ完全消去」だけでは既存のクラウドバックアップを直ちに消去できない場合があります。</p>

  <h2>6. 利用目的、第三者提供、広告</h2>
  <p>情報は市場・財務データの提供、お問い合わせへの対応、サービスの安全な運用に必要な範囲で取り扱います。Google Driveバックアップは利用者が明示的に開始した場合にGoogleへ送信されます。アプリには広告配信や行動分析用のSDKを組み込んでいません。各外部サービスは、それぞれのプライバシーポリシーに基づいて情報を取り扱います。</p>

  <h2>7. 保存期間と削除</h2>
  <p>端末内データは、利用者がアプリ内で削除するか、アプリをアンインストールするまで保存されます。問い合わせ情報は前述の期間で削除します。Google Driveに保存したバックアップや利用者が出力したファイルは、利用者が各保存先で削除してください。通信記録やOSが保持するバックアップは、アプリから個別に削除できない場合があります。</p>

  <h2>8. お問い合わせ先と改定</h2>
  <p>本ポリシーに関する問い合わせは、アプリ内の「お問い合わせ」から送信してください。アプリを利用できない場合は、Google PlayのDiview掲載ページに記載されたデベロッパー連絡先をご利用ください。本ポリシーの内容を変更した場合は、このページの最終更新日を改定します。</p>
</main>
</body>
</html>`;

export function privacyPolicyResponse(method = 'GET') {
  const headers = new Headers({
    'content-type': 'text/html; charset=utf-8',
    'content-language': 'ja',
    'cache-control': 'public, max-age=3600',
    'x-content-type-options': 'nosniff',
    'x-frame-options': 'DENY',
    'referrer-policy': 'no-referrer',
    'content-security-policy': "default-src 'none'; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'",
  });
  return new Response(method === 'HEAD' ? null : POLICY_HTML, { status: 200, headers });
}
