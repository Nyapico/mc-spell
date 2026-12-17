package net.domcraft.domspell.spell;

import net.domcraft.domspell.DomSpellPlugin;
import net.domcraft.domspell.vfx.LightningBolts;
import net.domcraft.domspell.vfx.MagicCircles;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitRunnable;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 呪文「雷霆」。
 *
 *   詠唱を始めると足元に陣が組み上がる
 *     → cast-time 秒たつと、視線の先に陣を敷いて予告
 *       → warn 秒後にそこへ落雷。半径ぶんにダメージ
 *
 * 見た目は SRPG の LightningBolts / MagicCircles をそのまま使う。
 * **strike() が予告の陣から落雷まで面倒を見る**ので、ここは組み立てと
 * ダメージだけを持つ。
 *
 * ダメージは **バニラの damage() で入れる**。独自の計算式は持たない。
 */
public final class Thunderbolt {

    private final DomSpellPlugin plugin;
    private final MagicCircles circles;
    private final LightningBolts lightning;

    /** 詠唱中の人。 */
    private final Map<UUID, Long> casting = new HashMap<>();
    /** 再使用の待ち。値は使える時刻（ms）。 */
    private final Map<UUID, Long> cooldown = new HashMap<>();

    public Thunderbolt(DomSpellPlugin plugin) {
        this.plugin = plugin;
        this.circles = new MagicCircles(plugin);
        this.lightning = new LightningBolts(plugin, circles);
    }

    /** 杖から。押し続けている間だけ続く。 */
    public void beginCast(Player player) {
        beginCast(player, true);
    }

    /**
     * 詠唱を挟まずその場で撃つ。**MOD のキーから撃つときはこちら。**
     * 押した瞬間の視線がそのまま着弾点になる。
     */
    public void castInstant(Player player) {
        if (!player.hasPermission("domspell.use")) return;
        UUID id = player.getUniqueId();
        long now = System.currentTimeMillis();

        Long ready = cooldown.get(id);
        if (ready != null && now < ready) {
            player.sendActionBar(net.kyori.adventure.text.Component.text(
                    "再使用まで " + Math.max(1, (ready - now) / 1000) + " 秒"));
            return;
        }
        if (casting.containsKey(id)) return;
        fire(player);
    }

    /**
     * @param requireWand 杖を持ち続けることを条件にするか。
     *        **MOD のキーから撃つときは false。** 本家も所持を見ておらず、手ぶらで撃てる。
     */
    public void beginCast(Player player, boolean requireWand) {
        if (!player.hasPermission("domspell.use")) return;
        UUID id = player.getUniqueId();
        long now = System.currentTimeMillis();

        Long ready = cooldown.get(id);
        if (ready != null && now < ready) {
            player.sendActionBar(net.kyori.adventure.text.Component.text(
                    "再使用まで " + Math.max(1, (ready - now) / 1000) + " 秒"));
            return;
        }
        if (casting.containsKey(id)) return;
        casting.put(id, now);

        long castTicks = (long) (plugin.getConfig().getDouble("spell.cast-time", 2.0) * 20);

        // **詠唱と同時に足元へ陣を出す。** 無いと押してから数秒が無反応に見える
        ItemDisplay castCircle = circles.spawnFixed(player.getLocation(), null,
                MagicCircles.Options.of(
                        plugin.getConfig().getDouble("vfx.circle.cast-radius", 1.7),
                        (int) castTicks + 4,
                        plugin.circleColor()));

        new BukkitRunnable() {
            long elapsed = 0;

            @Override
            public void run() {
                boolean lostWand = requireWand
                        && !plugin.isWand(player.getInventory().getItemInMainHand());
                if (!player.isOnline() || !casting.containsKey(id) || lostWand) {
                    casting.remove(id);
                    if (castCircle != null && castCircle.isValid()) castCircle.remove();
                    cancel();
                    return;
                }
                if (elapsed >= castTicks) {
                    casting.remove(id);
                    if (castCircle != null && castCircle.isValid()) castCircle.remove();
                    cancel();
                    fire(player);
                    return;
                }
                elapsed += 2;
                if (elapsed % 10 == 0) {
                    player.playSound(player.getLocation(), Sound.BLOCK_BEACON_AMBIENT, 0.4f,
                            1.0f + (float) elapsed / castTicks);
                }
            }
        }.runTaskTimer(plugin, 0L, 2L);
    }

    public void cancelCast(Player player) {
        casting.remove(player.getUniqueId());
    }

    /** 詠唱完了。視線の先へ落とす。 */
    private void fire(Player player) {
        double range = plugin.getConfig().getDouble("spell.range", 48.0);
        Location target = LightningBolts.lookImpact(player, range);
        if (target == null) return;

        UUID id = player.getUniqueId();
        double cdSeconds = plugin.getConfig().getDouble("spell.cooldown", 1.0);
        cooldown.put(id, System.currentTimeMillis() + (long) (cdSeconds * 1000));
        if (plugin.modChannel() != null) plugin.modChannel().sendCooldown(player, cdSeconds);

        // strike が「陣で予告 → 落雷」まで面倒を見る。
        // 第 3 引数は落ちきったあとに呼ばれるので、ダメージはそこで入れる
        lightning.strike(target, plugin.lightningOptions(), () -> applyDamage(player, target));
    }

    /**
     * 着弾点の周りにダメージ。
     *
     * **術者自身は巻き込まない**（足元に落として自爆する事故を防ぐ）。
     * **この攻撃では死なない**。体力が 1 残るところまでしか削らない。
     */
    private void applyDamage(Player caster, Location center) {
        double radius = plugin.getConfig().getDouble("spell.radius", 2.5);
        double damage = plugin.getConfig().getDouble("spell.damage", 5.0);
        boolean lethal = plugin.getConfig().getBoolean("spell.lethal", false);

        for (Entity e : center.getWorld().getNearbyEntities(center, radius, radius, radius)) {
            if (!(e instanceof LivingEntity living)) continue;
            if (living.equals(caster)) continue;

            double give = damage;
            if (!lethal) {
                // 防具や耐性で実際の減り方はこれより小さくなる。
                // **与える側を体力 -1 に抑えておけば、軽減がどう効いても死なない。**
                // 体力が既に 1 以下なら何もしない
                double room = living.getHealth() - 1.0;
                if (room <= 0.0) continue;
                give = Math.min(damage, room);
            }
            living.damage(give, caster);
        }
    }
}
