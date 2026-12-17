# domspell — 呪文「雷霆」

SRPG の `SPELL_THUNDERBOLT` を、**MythicLib / MMOCore / MMOItems に一切依存せず**
再現したもの。本鯖（hub / main / sigen）に入れても**バニラの挙動は変わらない**。

## なぜ作ったか

SRPG をそのまま本鯖へ入れると、`MythicLib` がサーバー内の全ダメージ計算に介入し、
`MMOCore` が全プレイヤーの体力・マナ・スタミナを置き換える。**これは権限では切れない。**
「RPG 要素は op だけ」という形にはできなかった。

そこで、見せたい 1 つの呪文だけを Bukkit API で書き直した。

| | SRPG 本体 | domspell |
|---|---|---|
| 依存 | MythicLib（hard）+ MMO 系 3 つ | **なし** |
| ダメージ計算 | MythicLib が全面的に置き換える | **バニラのまま**（`damage()` を呼ぶだけ） |
| 体力・マナ | MMOCore が置き換える | **触らない** |
| 撃てる人 | `mcrpg.use`（既定 true） | `domspell.use`（**既定 op**） |

## 使い方

```
/domspell give     杖を受け取る
/domspell cast     その場で詠唱する
/domspell reload   設定を読み直す
```

杖（既定 `BLAZE_ROD`）を持って**右クリック長押し**で詠唱。2 秒で視線の先に魔法陣が出て、
0.7 秒後に雷が落ちる。着弾点 2.5m に 14 ダメージ。再使用まで 18 秒。

杖は**見た目ではなく PDC の目印**で判定する。似たアイテムを持っただけでは反応しない。

## クライアント MOD 連携

チャンネル `mcrpg:keys` / protocol 4 で、**既存の MOD をそのまま使える**。
MOD 側に手を入れる必要はない。

```
MOD → 鯖 : HELLO=0 / KEY=1 / RESYNC=2 / SELECT=3 / ACCESSORY_CLICK=4
鯖 → MOD : WELCOME=0 / SYNC=1 / COOLDOWN=2 / WHEEL=3 / SELECTED=4 / ACCESSORY=5 / STATS=6
```

実装しているのは `HELLO → WELCOME` と `KEY → 詠唱開始` だけ。呪文が 1 つしか無いので
選択（WHEEL / SELECTED）は要らない。残りは MOD 側が返事無しでも動くので捨てている。

`mod.enabled: false` で切れる。切っても右クリックで撃てる。

## 見た目

リソースパックの `srpg` 名前空間を使う（`srpg:magic_circle` / `srpg:lightning`）。
**パックが無い環境では `vfx.particle-only: true`** にすると DUST パーティクルで描く。
見た目は変わるが動く。

稲妻の形は本家と同じ **midpoint displacement**:

```
上空 30m・半径 6m 内のランダム点から着弾点へ線を引き、
5 回 subdivide（中点を区間長 × 0.3 だけ垂直方向にランダムへずらす）。
さらに幹の 15%〜75% から枝を 4 本生やす。
```

`vfx.lightning` の各値は本家 `LightningBolts.Options.defaults()` と同じにしてある。

## 統合版（Bedrock）

ItemDisplay は Geyser の **`GeyserDisplayEntity` 拡張**が変換する（自作不要）。
proxy の `Geyser-Velocity/extensions/` に置き、Bedrock パックと mappings に
`srpg` を足せば統合版でも見える。生成は `rp-tool bedrock` で行う。

## ビルド

```bash
bash build.sh
java -cp dist/domspell-1.0.0.jar:<paper-api>:<joml> net.domcraft.domspell.SelfTest
```

JOML は paper-api に同梱されていないので、build.sh が Gradle キャッシュか
Paper の `libraries/` から拾う。

## 検証状況

- SelfTest 8/8 OK（稲妻の骨格生成・枝・垂直ベクトル）
- 開発鯖で起動確認（`MOD 連携を有効にしました` / `雷霆を読み込みました`）
- **未確認**: 実際に撃ったときの見た目、ダメージ、MOD からの発動、統合版での表示。
  **いずれもゲーム内でしか確かめられない**
