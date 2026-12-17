package net.domcraft.domspell;

import net.domcraft.domspell.bind.ModChannel;
import net.domcraft.domspell.command.SpellCommand;
import net.domcraft.domspell.spell.Thunderbolt;
import net.domcraft.domspell.vfx.LightningBolts;
import net.kyori.adventure.text.Component;
import org.bukkit.Color;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.command.PluginCommand;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * 呪文「雷霆」を撃てるようにするだけのプラグイン。
 *
 * **何にも依存しない。** MythicLib / MMOCore / MMOItems を入れずに動くので、
 * サーバーのダメージ計算にも体力にも一切触らない。入れる前と後で、
 * 呪文を撃たない人の体験は変わらない。
 *
 * 撃てるのは domspell.use を持つ人だけ（既定 op）。
 */
public final class DomSpellPlugin extends JavaPlugin implements Listener {

    /** MOD へ伝える呪文の識別子。MOD 側のアイコン名やクールダウン表示の鍵になる。 */
    public static final String SPELL_ID = "SPELL_THUNDERBOLT";

    /** 杖かどうかの目印。名前や素材で見分けると、似た物を持っただけで反応してしまう。 */
    private NamespacedKey wandKey;
    private Thunderbolt thunderbolt;
    private ModChannel modChannel;
    private net.domcraft.domspell.spell.SpellRegistry spells;
    private net.domcraft.domspell.bind.BindManager binds;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        this.wandKey = new NamespacedKey(this, "wand");
        this.thunderbolt = new Thunderbolt(this);

        // 呪文の登録。増やすならここに足す。MOD の SYNC はこの一覧から作られる
        this.spells = new net.domcraft.domspell.spell.SpellRegistry();
        spells.register(new net.domcraft.domspell.spell.SpellDef(
                SPELL_ID, "雷霆",
                getConfig().getDouble("spell.cooldown", 1.0),
                // 第 2 引数は「詠唱するか」。MOD のキーからは詠唱を挟まず即撃つ
                (player, cast) -> {
                    if (cast) thunderbolt.beginCast(player, true);
                    else thunderbolt.castInstant(player);
                }));
        this.binds = new net.domcraft.domspell.bind.BindManager(this);

        getServer().getPluginManager().registerEvents(this, this);

        PluginCommand command = getCommand("domspell");
        if (command != null) {
            SpellCommand handler = new SpellCommand(this);
            command.setExecutor(handler);
            command.setTabCompleter(handler);
        }

        if (getConfig().getBoolean("mod.enabled", true)) {
            // 既存のクライアント MOD がこのチャンネルで話しかけてくる
            this.modChannel = new ModChannel(this);
            getServer().getMessenger().registerIncomingPluginChannel(
                    this, ModChannel.CHANNEL, modChannel);
            getServer().getMessenger().registerOutgoingPluginChannel(this, ModChannel.CHANNEL);
            getLogger().info("MOD 連携を有効にしました（" + ModChannel.CHANNEL
                    + " / protocol " + ModChannel.PROTOCOL + "）");
        }
        getLogger().info("雷霆を読み込みました");
    }

    // ---------------------------------------------------------------- 杖

    public ItemStack createWand() {
        Material material = Material.matchMaterial(
                getConfig().getString("spell.wand-material", "BLAZE_ROD"));
        ItemStack item = new ItemStack(material == null ? Material.BLAZE_ROD : material);
        item.editMeta(meta -> {
            meta.displayName(Component.text("§e雷霆の杖"));
            meta.lore(java.util.List.of(
                    Component.text("§7右クリック長押しで詠唱。"),
                    Component.text("§7視線の先に魔法陣を敷き、雷を落とす。")));
            meta.getPersistentDataContainer().set(wandKey, PersistentDataType.BYTE, (byte) 1);
        });
        return item;
    }

    /** 目印が入っているかだけを見る。見た目を真似ただけの物では反応しない。 */
    public boolean isWand(ItemStack item) {
        if (item == null || item.getType() == Material.AIR || !item.hasItemMeta()) return false;
        return item.getItemMeta().getPersistentDataContainer()
                .has(wandKey, PersistentDataType.BYTE);
    }

    @EventHandler
    public void onInteract(PlayerInteractEvent event) {
        if (!isWand(event.getItem())) return;
        Action action = event.getAction();
        if (action == Action.RIGHT_CLICK_AIR || action == Action.RIGHT_CLICK_BLOCK) {
            // 杖を振っても手を出さない。ブロックを置く・使う操作と喧嘩しないため
            event.setCancelled(true);
            thunderbolt.beginCast(event.getPlayer());
        }
    }

    // ---------------------------------------------------------------- 設定の橋渡し

    public Thunderbolt thunderbolt() {
        return thunderbolt;
    }

    public ModChannel modChannel() {
        return modChannel;
    }

    public net.domcraft.domspell.spell.SpellRegistry spells() {
        return spells;
    }

    public net.domcraft.domspell.bind.BindManager binds() {
        return binds;
    }

    @EventHandler
    public void onHeldItemChange(org.bukkit.event.player.PlayerItemHeldEvent event) {
        // 杖を持ち替えたら MOD の一覧を更新する。
        // 1 tick 遅らせるのは、このイベントの時点ではまだ手の中が切り替わっていないため
        if (modChannel == null) return;
        getServer().getScheduler().runTaskLater(this,
                () -> modChannel.sendWheel(event.getPlayer()), 1L);
    }

    @EventHandler
    public void onQuit(org.bukkit.event.player.PlayerQuitEvent event) {
        // MOD を入れている人の記録を残したままにすると、再入場時に
        // hello を受けずに KEY が通ってしまう
        if (modChannel != null) modChannel.forget(event.getPlayer());
    }

    /** 陣の色。白ならモデル本来の見た目のまま出る。 */
    public org.bukkit.Color circleColor() {
        return parseColor(getConfig().getString("vfx.circle.color", "FFFFFF"));
    }

    /**
     * 落雷の見た目。既定は本家 LightningBolts.Options.defaults() と同じ値で、
     * 設定で上書きできるところだけ差し替える。
     */
    public LightningBolts.Options lightningOptions() {
        LightningBolts.Options base = LightningBolts.Options.defaults();
        int warnTicks = (int) (getConfig().getDouble("spell.warn", 0.7) * 20);
        return base
                .with(getConfig().getInt("vfx.lightning.strokes", base.strokes()),
                        getConfig().getDouble("vfx.lightning.height", base.height()),
                        getConfig().getString("vfx.lightning.item-model", "srpg:lightning"))
                .withWarn(warnTicks);
    }

    /** "FFE040" 形式。読めなければ既定の黄色に落とす。 */
    public static Color parseColor(String hex) {
        try {
            int rgb = Integer.parseInt(hex.replace("#", ""), 16);
            return Color.fromRGB(rgb);
        } catch (Exception e) {
            return Color.fromRGB(0xFF, 0xE0, 0x40);
        }
    }
}
