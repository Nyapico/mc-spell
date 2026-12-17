package net.domcraft.domspell.bind;

import net.domcraft.domspell.DomSpellPlugin;
import net.domcraft.domspell.spell.SpellDef;
import org.bukkit.entity.Player;
import org.bukkit.plugin.messaging.PluginMessageListener;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * クライアント MOD との連携（チャンネル mcrpg:keys / protocol 4）。
 *
 * **本家 SRPG と同じ電文にしてある。** MOD 側に手を入れずにそのまま使える。
 * 形式は SRPG の ModChannel を読んで合わせた（DataInput/OutputStream、UTF は writeUTF）。
 *
 * <pre>
 * MOD → 鯖
 *   0 HELLO           int protocol, UTF version
 *   1 KEY             UTF キー名（MOD_1 … MOD_12）
 *   2 RESYNC          （本体なし）
 *   3 SELECT          UTF
 *   4 ACCESSORY_CLICK int, int
 *
 * 鯖 → MOD
 *   0 WELCOME   int protocol(4), int modKeys(12), bool 有効か
 *   1 SYNC      int 件数, 件ごとに { UTF キー名, UTF 割り当て名, double クールダウン秒 }
 *   2 COOLDOWN  UTF 割り当て名, double 残り秒
 * </pre>
 *
 * 呪文が 1 つしか無いので、SELECT / WHEEL / ACCESSORY / STATS は扱わない。
 * MOD はこれらが来なくても動く（本家でも「まだ無い」状態がありうる作り）。
 */
public final class ModChannel implements PluginMessageListener {

    public static final String CHANNEL = "mcrpg:keys";
    public static final int PROTOCOL = 4;
    /** MOD 専用キー MOD_1 … MOD_12 の数。WELCOME でこの数を伝える。 */
    public static final int MOD_KEYS = 12;

    private static final byte IN_HELLO = 0;
    private static final byte IN_KEY = 1;
    private static final byte IN_RESYNC = 2;

    private static final byte OUT_WELCOME = 0;
    private static final byte OUT_SYNC = 1;
    private static final byte OUT_COOLDOWN = 2;
    private static final byte OUT_WHEEL = 3;
    private static final byte OUT_SELECTED = 4;

    /** 連打で多重に走らないようにする下限。本家と同じ 50ms。 */
    private static final long MIN_KEY_INTERVAL_MS = 50L;

    private final DomSpellPlugin plugin;
    /** MOD を入れている人。値は MOD のバージョン文字列。 */
    private final Map<UUID, String> modUsers = new HashMap<>();
    /** MOD が名乗った protocol。WELCOME で同じ番号を返すのに使う。 */
    private final Map<UUID, Integer> modProtocol = new HashMap<>();
    private final Map<UUID, Long> lastKey = new HashMap<>();

    public ModChannel(DomSpellPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        if (!CHANNEL.equals(channel)) return;

        // 何が届いているか分からないと切り分けられないので、生のまま残せるようにする
        if (plugin.getConfig().getBoolean("mod.debug", false)) {
            StringBuilder hex = new StringBuilder();
            for (int i = 0; i < Math.min(message.length, 32); i++) {
                hex.append(String.format("%02x ", message[i]));
            }
            plugin.getLogger().info("[MOD受信] " + player.getName()
                    + " len=" + message.length + " : " + hex);
        }

        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(message))) {
            switch (in.readByte()) {
                case IN_HELLO -> hello(player, in.readInt(), in.readUTF());
                case IN_KEY -> key(player, in.readUTF());
                case IN_RESYNC -> {
                    if (hasMod(player)) sync(player);
                }
                default -> {
                    // SELECT / ACCESSORY_CLICK はこの軽量版では扱わない
                }
            }
        } catch (IOException e) {
            plugin.getLogger().fine(() ->
                    "MOD からの壊れたパケット (" + player.getName() + "): " + e.getMessage());
        }
    }

    // ---------------------------------------------------------------- 受信

    private void hello(Player player, int protocol, String version) {
        modUsers.put(player.getUniqueId(), version);
        modProtocol.put(player.getUniqueId(), protocol);
        plugin.getLogger().info(player.getName()
                + " のクライアント MOD を検出 (v" + version + " / protocol " + protocol + ")");
        welcome(player);
        sync(player);
        sendWheel(player);
        // MOD 側の初期化が終わる前に送ると取りこぼすことがあるので、1 秒後にもう一度。
        // 本家も同じ理由で 20 tick 後に送り直している
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
            if (player.isOnline() && hasMod(player)) {
                sync(player);
                sendWheel(player);
            }
        }, 20L);
    }

    /**
     * キーが押された。
     * **MOD 専用キー（MOD_1 … MOD_12）だけを受ける。** F や SLOT_n は
     * クライアント側の通常操作と重なるので、本家でも modOnly のものしか通さない。
     */
    private void key(Player player, String keyName) {
        if (!hasMod(player)) return;
        if (!player.hasPermission("domspell.use")) return;

        long now = System.currentTimeMillis();
        Long prev = lastKey.get(player.getUniqueId());
        if (prev != null && now - prev < MIN_KEY_INTERVAL_MS) return;
        lastKey.put(player.getUniqueId(), now);

        if (plugin.getConfig().getBoolean("mod.debug", false)) {
            plugin.getLogger().info("[MOD受信] KEY=" + keyName
                    + " → 割り当て=" + plugin.binds().spellFor(player, keyName));
        }
        if (!isModKey(keyName)) return;

        String spellId = plugin.binds().spellFor(player, keyName);
        if (spellId == null) return;
        var spell = plugin.spells().get(spellId);
        if (spell == null) return;
        spell.castFromMod(player);   // 手ぶらでも撃てる
    }

    /** MOD_1 … MOD_12 かどうか。大文字小文字は問わない。 */
    public static boolean isModKey(String name) {
        String s = name.trim().toUpperCase(Locale.ROOT);
        if (!s.startsWith("MOD_")) return false;
        try {
            int n = Integer.parseInt(s.substring(4));
            return n >= 1 && n <= MOD_KEYS;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    // ---------------------------------------------------------------- 送信

    /** 対応版だと名乗る。MOD はこれを受けるまで KEY を送らない。 */
    private void welcome(Player player) {
        send(player, out -> {
            out.writeByte(OUT_WELCOME);
            // **MOD が名乗った番号をそのまま返す。** こちらが古い番号を返すと、
            // 新しい MOD が「非対応サーバー」と見なして KEY を送らないことがある
            out.writeInt(modProtocol.getOrDefault(player.getUniqueId(), PROTOCOL));
            out.writeInt(MOD_KEYS);
            out.writeBoolean(true);   // このワールドで有効か。制限を設けていないので常に true
        });
    }

    /**
     * どのキーに何が割り当たっているかを伝える。
     * MOD はこれを見てキー設定画面に名前とクールダウンを出す。
     */
    public void sync(Player player) {
        if (!hasMod(player)) return;
        Map<String, String> table = plugin.binds().bindsOf(player);
        send(player, out -> {
            out.writeByte(OUT_SYNC);
            out.writeInt(table.size());
            for (Map.Entry<String, String> e : table.entrySet()) {
                var spell = plugin.spells().get(e.getValue());
                out.writeUTF(e.getKey());
                out.writeUTF(e.getValue());
                out.writeDouble(spell == null ? 0.0 : spell.cooldown());
            }
        });
    }

    /**
     * 手に持っているもので撃てる呪文の一覧。**MOD はこれを受けて初めて呪文を認識する。**
     * 送らないと「呪文が無い」状態のままで、キーを押しても何も起きない。
     *
     * 本家 wheelPacket と同じ並び:
     *   UTF 識別子, int 件数, int 選択中, 件ごとに
     *   { UTF id, UTF 表示名, UTF アイコン, int 色argb, double 詠唱, double 再使用, double マナ }
     */
    public void sendWheel(Player player) {
        if (!hasMod(player)) return;

        boolean holdingWand = plugin.isWand(player.getInventory().getItemInMainHand());
        List<SpellDef> list = holdingWand
                ? new ArrayList<>(plugin.spells().all()) : List.of();
        // 識別子は「いま何を持っているか」の目印。空なら MOD 側が一覧を消す
        String wheelId = list.isEmpty() ? "" : "domspell:wand";

        send(player, out -> {
            out.writeByte(OUT_WHEEL);
            out.writeUTF(wheelId);
            out.writeInt(list.size());
            out.writeInt(0);                        // 選択中。呪文が 1 つなので常に先頭
            for (SpellDef spell : list) {
                out.writeUTF(spell.id());
                out.writeUTF(spell.name());
                out.writeUTF(plugin.getConfig().getString("vfx.icon-material", "LIGHTNING_ROD"));
                out.writeInt(0xFFFFE040);           // 雷の色（argb）
                out.writeDouble(plugin.getConfig().getDouble("spell.cast-time", 2.0));
                out.writeDouble(spell.cooldown());
                out.writeDouble(0.0);               // マナは使わない
            }
        });
        if (!list.isEmpty()) {
            send(player, out -> {
                out.writeByte(OUT_SELECTED);
                out.writeUTF(list.get(0).id());
            });
        }
    }

    /** 残りクールダウンを伝える。MOD 側のアイコンが暗くなる。 */
    public void sendCooldown(Player player, double remainSeconds) {
        if (!hasMod(player)) return;
        send(player, out -> {
            out.writeByte(OUT_COOLDOWN);
            out.writeUTF(DomSpellPlugin.SPELL_ID);
            out.writeDouble(Math.max(0.0, remainSeconds));
        });
    }

    public boolean hasMod(Player player) {
        return modUsers.containsKey(player.getUniqueId());
    }

    public void forget(Player player) {
        modUsers.remove(player.getUniqueId());
        modProtocol.remove(player.getUniqueId());
        lastKey.remove(player.getUniqueId());
    }

    // ---------------------------------------------------------------- 下回り

    private interface Body {
        void write(DataOutputStream out) throws IOException;
    }

    private void send(Player player, Body body) {
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream();
             DataOutputStream out = new DataOutputStream(bytes)) {
            body.write(out);
            out.flush();
            player.sendPluginMessage(plugin, CHANNEL, bytes.toByteArray());
        } catch (IOException e) {
            plugin.getLogger().warning("MOD への送信に失敗: " + e.getMessage());
        }
    }
}
