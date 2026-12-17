package net.domcraft.domspell.vfx;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.DyedItemColor;
import net.kyori.adventure.key.Key;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.LivingEntity;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 足元に出す「魔法陣」の VFX。パーティクルではなく、
 * <b>リソースパックのテクスチャを貼った {@link ItemDisplay} 1 体</b>で出す。
 *
 * <p>アセットは SRPG 側 ({@code /opt/mcrpg/pack/assets/srpg/...}) にあり、
 * AnimLLM のリソースパックへ相乗りして配られる
 * ({@code /opt/animllm/tools/build_resourcepack.py} の「相乗りアセット」)。
 * 生成は {@code /opt/mcrpg/tools/gen_magic_circle.py}。
 *
 * <h2>大きさの決まり方（実測ではなく定義から）</h2>
 * モデルは 16x16 ピクセルの板 1 枚 = <b>1 ブロック四方</b>で、モデル中心 (8,8,8) に
 * 置いてある。ItemDisplay はモデル中心をエンティティ位置へ置くので、
 * {@code scale = 1} のときちょうど<b>直径 1 ブロック（半径 0.5）</b>。
 * よって <b>半径 R ブロックにしたければ {@code scale = 2R}</b>。
 *
 * <h2>{@code setGlowing} は使わない</h2>
 * <b>あれは「発光」ではなく輪郭線で、ブロックも mob も貫通して見える。</b>
 * スペクテイター用の可視化と同じ仕組みなので、壁の向こうの陣が透けて出る
 * （2026-09-06 に実機で「陣がすべてを貫通する」として発見）。
 * 陣を暗い場所でも暗くしないのは {@link Display.Brightness}(15, 15) の役目で、
 * こちらは奥行きの判定を素通りしない。{@code glow} 引数は<b>この全光量の指定</b>を意味する
 * （{@code glow=false} なら周囲の明るさに従う）。
 *
 * <h2>AnimLLM の「絶対に踏んではいけない 5 点」との関係</h2>
 * <ul>
 *   <li><b>3. ItemDisplay は描画時にモデルを Y 軸 180 度回す。</b> 円は回転対称なので
 *       見た目には出ないが、<b>回っている位相が 180 度ずれる</b>。
 *       ここでは {@code leftRotation} に右から R180 を掛けて打ち消してある
 *       （打ち消さなくても見えないが、次に非対称な図形を足したときに黙って壊れる）。</li>
 *   <li><b>4. 補間の窓は回線のジッタより広く取る。</b> 毎 tick 姿勢を送ると
 *       ping のジッタでかくつく。<b>{@link #STEP} tick 先の姿勢を
 *       {@code duration = STEP} で送り直す</b>（AnimLLM の {@code LOOKAHEAD_TICKS} と同じ考え方）。</li>
 *   <li><b>5. Location の yaw / pitch を 0 にする。</b> 変換はエンティティのローカル空間へ
 *       適用されるので、向きが入っていると<b>陣ごと傾いて宙に浮く</b>。
 *       {@link #flat(Location)} で必ず 0 にしてから出す。</li>
 * </ul>
 *
 * <h2>空中に向きを付けて出す（{@link Facing}）</h2>
 * 陣の法線（モデルの +Y）を狙う相手へ向ける。回転は
 * {@code leftRotation = R_align · Ry(spin) · Ry(π)} で、<b>R_align は +Y を法線へ
 * 向ける最小回転</b>（{@link Quaternionf#rotationTo}）。Ry(π) は上の 3 の打ち消しで、
 * 一番内側（モデル座標に一番近い側）に置く。位置は足元ではなく
 * 「土台 + 前方 forward + 上 height」で、{@link Facing#LOOK} だけは土台が目の位置で
 * 前方が視線そのもの（十字線の先に出る）。
 *
 * <h2>弾を撃つ</h2>
 * 陣そのものは撃ち方を知らない。{@link #spawnAimed} に渡した {@link Consumer} を
 * {@code shotDelay} tick 後から {@code shotInterval} tick ごとに {@code shots} 回呼ぶだけで、
 * 何を飛ばすかは呼ぶ側（{@code srpgcircle{fire=...}} が MythicMobs のスキルへ橋渡し）。
 * {@link Shot} に陣の中心と法線を渡すので、そこから法線方向へ撃てば「陣から出る」。
 *
 * <h2>色</h2>
 * テクスチャは白一色で、アイテムモデル定義の {@code tints: [{type: minecraft:dye}]} と
 * 面の {@code tintindex: 0} を通して、アイテムスタックの
 * {@code minecraft:dyed_color}（{@link DataComponentTypes#DYED_COLOR}）が色として掛かる。
 * <b>下地のアイテムが染色可能である必要は無い</b>（{@code minecraft:item_model} が
 * 描画そのものを差し替えているので、下地は何でもよい。ここでは PAPER）。
 */
public final class MagicCircles {

    /** 陣の実体に付ける印。<b>置き去りを見つける唯一の手掛かり</b>（{@link #sweep}）。 */
    private static final org.bukkit.NamespacedKey MARK =
            new org.bukkit.NamespacedKey("mcrpg", "circle");

    /** アイテムモデル定義のキー。{@code assets/srpg/items/magic_circle.json} に対応する。 */
    public static final String ITEM_MODEL = "srpg:magic_circle";

    /**
     * 姿勢を送り直す間隔 [tick]。これがそのまま補間の窓になる。
     * 3 tick = 150ms。実測 ping 53〜194ms のジッタに対して 1 tick (50ms) では
     * 常時かくつく（AnimLLM で実測済み）。
     */
    public static final int STEP = 3;

    /**
     * 追従する陣を送り直す間隔 [tick]。<b>補間の窓 ({@link #STEP}) とは別物。</b>
     *
     * <p>窓は回線のジッタより広く取る必要がある（{@link #STEP} = 150ms）が、
     * <b>送る間隔まで広げる理由は無い</b>。毎 tick「{@link #STEP} tick 先」を送り直せば、
     * 1 通落ちても遅れても次の tick で直る（AnimLLM の {@code LOOKAHEAD_TICKS} と同じ形）。
     */
    private static final int SEND_PERIOD = 1;

    /**
     * 速度の指数移動平均の重み。1.0 にすると 1 tick ぶんの位置のばらつきがそのまま
     * 先読みに乗って<b>陣が震える</b>。小さくすると急な方向転換で置いていかれる。
     */
    private static final double DRIFT_BLEND = 0.5;

    /** 先読みに使う速度の上限 [ブロック/tick]。ワープしたときに陣を飛ばさないため。 */
    private static final double DRIFT_MAX = 1.0;

    /**
     * 何 tick 先の居場所を送るか。<b>{@link #STEP} と同じにすると遅れが理屈のうえで 0 になる。</b>
     *
     * <p>代償は、<b>速度が変わる瞬間だけ逆に行き過ぎる</b>こと（歩き出し・急停止・
     * 視線の振り）。{@link #DRIFT_BLEND} の均しがそれを鈍らせている。
     * 先走って見えるならここを下げる（遅れて見えるなら上げる）。
     */
    private static final int LEAD_TICKS = STEP;

    /** モデル 1 ブロック四方 -> 半径 R にするための倍率。 */
    public static final double SCALE_PER_RADIUS = 2.0;

    private final Plugin plugin;
    /**
     * 生きている陣。プラグインが落ちるときに消すために持つ。
     *
     * <p><b>弱参照にしない。</b> CraftEntity のラッパは GC され得るので、
     * WeakHashMap に入れると「まだワールドに居るのに集合から消えていて、
     * onDisable で片付けられない陣」が出る。寿命は duration で必ず尽きるうえ、
     * 進行役が終わるときに自分で抜けるので、強参照でも溜まらない。
     */
    private final Set<ItemDisplay> live = new LinkedHashSet<>();

    /** 置き去りの枚数の作り置き（{@link #strayCount}）。 */
    private static final long STRAY_CACHE_MS = 5000L;
    private int strayCache = -1;
    private long strayCacheAt;

    public MagicCircles(Plugin plugin) {
        this.plugin = plugin;
    }

    /** 陣の向き。{@link #FLAT} 以外は空中に出す。 */
    public enum Facing {
        /** 床に寝かせる（従来）。 */
        FLAT,
        /** キャスターの視線へ垂直。土台は目の位置、forward は視線に沿う。 */
        LOOK,
        /** 相手の目へ向ける。相手が居なければ {@link #LOOK}。 */
        TARGET,
        /** キャスターの目へ向ける（相手の頭上から術者を見返す陣）。 */
        CASTER;

        /** {@code flat/look/target/caster}。読めなければ null。 */
        public static Facing parse(String text) {
            try {
                return valueOf(text.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
    }

    /** {@code srpgcircle} の引数一式。 */
    public record Options(double radius, int durationTicks, double rpm, Color color,
                          double yOffset, int fadeInTicks, int fadeOutTicks,
                          boolean glow, boolean follow, float viewRange,
                          Facing facing, double height, double forward, boolean atTarget,
                          int shots, int shotInterval, int shotDelay, boolean track) {

        public static Options of(double radius, int durationTicks, Color color) {
            return new Options(radius, durationTicks, 15.0, color, 0.05, 5, 10, true, false, 4.0f,
                    Facing.FLAT, 0.0, 0.0, true, 0, 4, 5, false);
        }

        /** 視線の先 1.8 ブロックに出す試射用。弾は撃たない。 */
        public static Options aimed(double radius, int durationTicks, Color color) {
            return new Options(radius, durationTicks, 15.0, color, 0.0, 5, 10, true, false, 4.0f,
                    Facing.LOOK, 0.0, 1.8, false, 0, 4, 5, false);
        }

        /**
         * 発射と寿命を {@code ticks} tick だけ後ろへずらした複製。
         * <b>見た目 (半径・色・fadein・rpm) は一切変えない。</b>
         *
         * <p>詠唱中に陣を先に開いておくためのもの。<b>「発動時の陣」をそのまま
         * 「詠唱中の陣」として使う</b>ので、詠唱用に別の陣を定義しない
         * （2 か所に書くと必ず片方だけ直して食い違う）。
         */
        public Options held(int ticks) {
            if (ticks <= 0) {
                return this;
            }
            return new Options(radius, durationTicks + ticks, rpm, color, yOffset, fadeInTicks, fadeOutTicks,
                    glow, follow, viewRange, facing, height, forward, atTarget,
                    shots, shotInterval, shotDelay + ticks, track);
        }

        /** 位置はそのままで向きだけ相手を追う（{@code follow=false;track=true}）。 */
        public boolean tracksOnly() {
            return !follow && track && facing != Facing.FLAT;
        }

        public boolean aimed() {
            return facing != Facing.FLAT;
        }
    }

    /** 陣の置き場。中心（yaw/pitch 0）と法線（単位ベクトル）。 */
    public record Placement(Location center, Vector normal) {
    }

    /** 1 発ぶんの情報。{@code direction} は陣の法線（単位ベクトル）。{@code target} は無ければ null。 */
    public record Shot(Location origin, Vector direction, Entity target, int index) {
    }

    /**
     * 陣を出す。呼び出しは<b>主スレッド</b>であること（エンティティを生成するため）。
     *
     * @param at     出す場所。yaw / pitch はここで 0 に落とす
     * @param follow 追従させる相手（{@code null} ならその場に固定）
     */
    public ItemDisplay spawn(Location at, Options options, Entity follow) {
        Location origin = flat(at).add(0.0, options.yOffset(), 0.0);
        ItemDisplay display = create(origin, options, UP);
        Supplier<Placement> tracker = options.follow() && follow != null
                ? () -> follow.isValid()
                        ? new Placement(flat(follow.getLocation()).add(0.0, options.yOffset(), 0.0), UP)
                        : null
                : null;
        return start(display, options, tracker, null, null);
    }

    /**
     * <b>その場に、指定した向きで固定して出す。</b>追従も再照準もしない。
     *
     * <p>{@link #spawn} は法線が {@link #UP} 固定（床に敷く陣）なので、
     * <b>立てた陣</b>——設置型の壁のようなもの——には使えない。
     * 置いた瞬間の向きがそのまま残るのが要点で、
     * <b>置いた人が動いても向きが変わらない</b>から「置いてくる」防御が成立する。
     *
     * @param center 陣の中心。yaw / pitch はここで 0 に落とす
     * @param normal 陣の法線。長さ 0 なら {@link #UP}
     */
    public ItemDisplay spawnFixed(Location center, Vector normal, Options options) {
        Vector n = normal == null || normal.lengthSquared() < 1.0e-6 ? UP.clone() : normal.clone().normalize();
        Placement fixed = new Placement(flat(center), n);
        ItemDisplay display = create(fixed.center(), options, fixed.normal());
        // **tracker を null にしない。** {@link #start} は tracker が無いと法線を UP に落とすので、
        // 出した瞬間だけ正しい向きで、次の tick に寝てしまう
        // （2026-09-10。設置した壁が地面に水平に出た）。
        // 動かない陣も「毎回同じ Placement を返す tracker」で表すのが spawnAimed と同じ流儀
        return start(display, options, () -> fixed, null, null);
    }

    /**
     * 向きを付けて空中に出し、必要なら弾を撃つ。呼び出しは<b>主スレッド</b>であること。
     *
     * @param caster  術者。{@link Facing#LOOK} の視線と {@code at=caster} の土台
     * @param target  狙う相手。{@code null} か術者自身なら「相手なし」（視線で撃つ）
     * @param shooter 1 発ごとに呼ばれる。{@code null} か {@code shots=0} なら撃たない
     * @return 土台が消えていて出せなければ null
     */
    public ItemDisplay spawnAimed(Entity caster, Entity target, Options options, Consumer<Shot> shooter) {
        Entity aim = target == null || target.equals(caster) ? null : target;
        Placement first = place(caster, aim, options);
        if (first == null) {
            return null;
        }
        ItemDisplay display = create(first.center(), options, first.normal());
        Supplier<Placement> tracker;
        if (options.follow()) {
            tracker = () -> place(caster, aim, options);
        } else if (options.tracksOnly()) {
            tracker = () -> reaim(first, caster, aim, options);
        } else {
            tracker = () -> first;
        }
        return start(display, options, tracker, shooter, aim);
    }

    /**
     * 相手を囲む輪に {@code count} 個並べる。各陣は相手の目へ向き、{@code stagger} tick ずつ
     * ずらして撃つ（0 番から順に 1 発ずつ回る）。相手が居なければ（術者自身への @self）
     * 術者を囲んで**外向き**に撃つ。
     *
     * @param ring    輪の半径 [ブロック]。中心は相手の足元
     * @param stagger 隣の陣との発射のずれ [tick]
     */
    public List<ItemDisplay> spawnRing(Entity caster, Entity target, Options options,
                                       int count, double ring, int stagger, Consumer<Shot> shooter) {
        Entity aim = target == null || target.equals(caster) ? null : target;
        Entity center = aim != null ? aim : caster;
        List<ItemDisplay> out = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            double theta = 2.0 * Math.PI * i / count;
            Options mine = new Options(options.radius(), options.durationTicks(), options.rpm(), options.color(),
                    options.yOffset(), options.fadeInTicks(), options.fadeOutTicks(), options.glow(),
                    options.follow(), options.viewRange(), options.facing(), options.height(),
                    options.forward(), options.atTarget(), options.shots(),
                    Math.max(1, stagger * count), options.shotDelay() + i * stagger, options.track());
            Placement first = placeOnRing(center, aim, mine, theta, ring);
            if (first == null) {
                break;
            }
            ItemDisplay display = create(first.center(), mine, first.normal());
            Supplier<Placement> tracker;
            if (mine.follow()) {
                tracker = () -> placeOnRing(center, aim, mine, theta, ring);
            } else if (mine.tracksOnly()) {
                tracker = () -> reaim(first, caster, aim, mine);
            } else {
                tracker = () -> first;
            }
            out.add(start(display, mine, tracker, shooter, aim));
        }
        return out;
    }

    /** 輪の上の 1 か所。{@code theta} は真上から見た角度、{@code height} は足元からの高さ。 */
    static Placement placeOnRing(Entity center, Entity aim, Options o, double theta, double ring) {
        if (center == null || !center.isValid()) {
            return null;
        }
        Vector offset = new Vector(Math.cos(theta) * ring, 0.0, Math.sin(theta) * ring);
        double up = o.facing() == Facing.FLAT ? o.yOffset() : o.height();
        Location at = flat(center.getLocation()).add(offset).add(0.0, up, 0.0);
        Vector normal;
        if (o.facing() == Facing.FLAT) {
            normal = UP.clone();
        } else if (aim != null) {
            normal = eye(aim).toVector().subtract(at.toVector());
        } else {
            normal = offset.clone();                        // 外向き
        }
        if (normal.lengthSquared() < 1.0e-6) {
            normal = UP.clone();
        }
        return new Placement(at, normal.normalize());
    }

    /** エンティティを作るところまで。{@code origin} は yaw / pitch 0 であること。 */
    private ItemDisplay create(Location origin, Options options, Vector normal) {
        ItemStack item = new ItemStack(Material.PAPER);
        // 1.21.4 以降のアイテムモデル定義。ItemMeta#setItemModel でも同じだが、
        // 色 (DYED_COLOR) と揃えてデータコンポーネント側で書く
        item.setData(DataComponentTypes.ITEM_MODEL, Key.key(ITEM_MODEL));
        item.setData(DataComponentTypes.DYED_COLOR, DyedItemColor.dyedItemColor(options.color()));

        ItemDisplay display = origin.getWorld().spawn(origin, ItemDisplay.class, d -> {
            d.setItemStack(item);
            d.setBillboard(Display.Billboard.FIXED);          // 向きは自前で決める。カメラへ向けない
            d.setViewRange(options.viewRange());
            d.setTeleportDuration(STEP);                      // follow の移動も補間で滑らかに
            d.setInterpolationDelay(0);
            d.setInterpolationDuration(STEP);
            d.setPersistent(false);                           // 落ちても世界に残さない
            // **印を付ける。** 進行役だけが死んで実体が残った時に、これが唯一の手掛かり
            d.getPersistentDataContainer().set(MARK,
                    org.bukkit.persistence.PersistentDataType.BYTE, (byte) 1);
            if (options.glow()) {
                d.setBrightness(new Display.Brightness(15, 15));  // 洞窟でも暗くならない
            }
            // 出た瞬間は点。fadein で開く
            apply(d, 0.0, options.fadeInTicks() > 0 ? 0.001 : options.radius(), normal);
        });
        live.add(display);
        return display;
    }

    /**
     * 置き場を決める。純粋に幾何だけ（エンティティは位置と視線を読むだけ）。
     * 土台が消えていれば null。
     */
    public static Placement place(Entity caster, Entity target, Options o) {
        if (caster == null || !caster.isValid()) {
            return null;
        }
        if (o.facing() == Facing.FLAT) {
            Entity anchor = o.atTarget() && target != null ? target : caster;
            return new Placement(flat(anchor.getLocation()).add(0.0, o.yOffset(), 0.0), UP);
        }
        Location center;
        if (o.facing() == Facing.LOOK && (target == null || !o.atTarget())) {
            // 十字線の先。視線に沿って前へ出し、height はそのうえで上下
            Location eye = eye(caster);
            center = flat(eye).add(eye.getDirection().multiply(o.forward())).add(0.0, o.height(), 0.0);
        } else {
            Entity anchor = o.atTarget() && target != null ? target : caster;
            Vector ahead;
            if (target != null) {
                ahead = target.getLocation().toVector().subtract(caster.getLocation().toVector());
            } else {
                ahead = caster.getLocation().getDirection();
            }
            ahead.setY(0.0);
            if (ahead.lengthSquared() < 1.0e-6) {
                ahead = new Vector(0.0, 0.0, 1.0);
            }
            ahead.normalize();
            // 相手を土台にするときは「相手から術者へ向かって forward」（術者側に浮く）
            if (anchor == target) {
                ahead.multiply(-1.0);
            }
            center = flat(anchor.getLocation()).add(ahead.multiply(o.forward())).add(0.0, o.height(), 0.0);
        }
        Vector normal = switch (o.facing()) {
            case TARGET -> target != null ? eye(target).toVector().subtract(center.toVector())
                                          : eye(caster).getDirection();
            case CASTER -> eye(caster).toVector().subtract(center.toVector());
            default -> eye(caster).getDirection();
        };
        if (normal.lengthSquared() < 1.0e-6) {
            normal = UP.clone();
        }
        return new Placement(center, normal.normalize());
    }

    /** 位置は {@code fixed} のまま、法線だけ今の相手（居なければ術者の視線）へ向け直す。 */
    static Placement reaim(Placement fixed, Entity caster, Entity aim, Options o) {
        Vector normal;
        if (aim != null && aim.isValid()) {
            normal = eye(aim).toVector().subtract(fixed.center().toVector());
        } else if (o.facing() == Facing.CASTER && caster != null && caster.isValid()) {
            normal = eye(caster).toVector().subtract(fixed.center().toVector());
        } else {
            return fixed;
        }
        if (normal.lengthSquared() < 1.0e-6) {
            return fixed;
        }
        return new Placement(fixed.center(), normal.normalize());
    }

    private static Location eye(Entity entity) {
        return entity instanceof LivingEntity living ? living.getEyeLocation() : entity.getLocation();
    }

    /** 陣ごとの進行役。差し替えのために持つ。 */
    private final java.util.Map<ItemDisplay, BukkitTask> tickers = new java.util.HashMap<>();

    /**
     * 陣ごとの発射役。
     *
     * <p><b>進行役と別に持つ。</b>撃つのを止めたいときが「陣を消したいとき」と一致するとは
     * 限らない——詠唱を中断したら<b>その tick のうちに撃つのを止めねばならない</b>が、
     * 陣は数 tick かけて閉じて見せたい。発射役を掴んでいないと、閉じている最中に
     * 予定の弾が出る（中断したのに撃たれる、という一番まずい形）。
     */
    private final java.util.Map<ItemDisplay, BukkitTask> guns = new java.util.HashMap<>();

    /**
     * 発射役を作り直すのに要るもの。<b>{@link #withhold} で止めた陣を {@link #arm} で撃たせる</b>ため。
     *
     * <p>詠唱中の陣がこれを使う。<b>「詠唱の残り tick だけ発射を遅らせる」ではなく、
     * 「発射役をそもそも作らない」</b>のが肝——遅らせる形だと、詠唱の長さの見積もりが
     * 1 tick でも狂えば早く撃つ。作らなければ、詠唱が終わらない限り 1 発も出ない。
     */
    private final java.util.Map<ItemDisplay, GunSpec> specs = new java.util.HashMap<>();

    /** 発射役 1 つぶんの材料。{@code rearmDelay} だけ後から変わる。 */
    private static final class GunSpec {
        final Options options;
        final Consumer<Shot> shooter;
        final Entity aim;
        /** 進行役が書き換える「今の置き場」。撃つ瞬間の中心と法線はここから読む。 */
        final Placement[] current;
        /** {@link #arm} で作り直すときの遅れ [tick]。 */
        int rearmDelay = 1;

        GunSpec(Options options, Consumer<Shot> shooter, Entity aim, Placement[] current) {
            this.options = options;
            this.shooter = shooter;
            this.aim = aim;
            this.current = current;
        }
    }

    /**
     * 進行役。{@link #STEP} tick ごとに「{@code STEP} tick 先」の姿勢を送り直す。
     *
     * @param tracker 追従先。毎回呼んで置き場を取り直す。null なら動かさない。
     *                null を返したら（土台が消えた）その場で止まる
     * @param shooter 弾。{@code options.shots()} 回呼ぶ
     * @param aim     弾に渡す相手（無ければ null）
     */
    /**
     * <b>向きが動く陣。</b>{@code tracker} が毎 tick 返す法線のほうへ面が向く。
     *
     * <p>{@link #spawnFixed} は「同じ Placement を返し続ける」形なので、
     * <b>返す法線を変えれば面ごと傾く</b>——球の陣をジャイロのように回すのに使う。
     */
    public ItemDisplay spawnTracked(Supplier<Placement> tracker, Options options) {
        Placement first = tracker.get();
        ItemDisplay display = create(first.center(), options, first.normal());
        return start(display, options, tracker, null, null);
    }

    private ItemDisplay start(ItemDisplay display, Options options, Supplier<Placement> tracker,
                              Consumer<Shot> shooter, Entity aim) {
        final int[] elapsed = {0};
        final Placement[] current = {tracker == null ? null : tracker.get()};
        /** 1 tick あたりの移動量（指数移動平均）。先読みに使う。 */
        final Vector[] drift = {new Vector()};
        final BukkitTask[] task = {null};
        // **動く陣は毎 tick 送り直す。** 位置が「今」のままだと構造的に 1 窓遅れる
        final boolean moving = tracker != null && (options.follow() || options.tracksOnly());
        final int period = moving ? SEND_PERIOD : STEP;
        task[0] = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            elapsed[0] += period;
            int t = elapsed[0];
            if (!display.isValid() || t >= options.durationTicks()) {
                remove(display);
                task[0].cancel();
                return;
            }
            if (tracker != null) {
                Placement next = tracker.get();
                if (next != null) {
                    drift[0] = blendDrift(drift[0], current[0], next, period);
                    current[0] = next;
                }
            }
            // **tracker が無いと向きを失う。** 呼ぶ側は動かない陣でも
            // 「同じ Placement を返す tracker」を渡すこと（{@link #spawnFixed} 参照）
            Vector normal = current[0] == null ? UP : current[0].normal();
            // **送るのは「今」ではなく STEP tick 先の姿勢。**
            // setInterpolationDuration は「渡した変換へ d tick かけて到達する」意味なので、
            // 現在姿勢を送ると常に 1 窓ぶん遅れる（AnimLLM の踏んではいけない 2 点目）。
            int ahead = t + STEP;
            display.setInterpolationDelay(0);
            display.setInterpolationDuration(STEP);
            apply(display, angle(options.rpm(), ahead), options.radius() * fade(options, ahead), normal);
            if (tracker != null && current[0] != null) {
                // **位置も同じ。** teleportDuration も「渡した位置へ d tick かけて到達する」意味なので、
                // 今居る場所を送ると陣が常に 1 窓ぶん後ろを付いてくる。
                // 速度を測って STEP tick 先を送る（AnimLLM の RigInstance#applyMotion と同じ形）
                display.teleport(current[0].center().clone().add(drift[0].clone().multiply(LEAD_TICKS)));
            }
        }, period, period);
        tickers.put(display, task[0]);

        if (shooter != null && options.shots() > 0) {
            GunSpec spec = new GunSpec(options, shooter, aim, current);
            specs.put(display, spec);
            scheduleGun(display, spec, options.shotDelay());
        }
        return display;
    }

    /** 発射役。{@code delay} tick 後から {@code interval} tick ごとに {@code shots} 回。 */
    private void scheduleGun(ItemDisplay display, GunSpec spec, int delay) {
        final int[] fired = {0};
        final BukkitTask[] gun = {null};
        gun[0] = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            if (!display.isValid() || fired[0] >= spec.options.shots()) {
                gun[0].cancel();
                guns.remove(display, gun[0]);
                return;
            }
            Placement from = spec.current[0] != null ? spec.current[0]
                    : new Placement(flat(display.getLocation()), UP);
            Entity target = spec.aim != null && spec.aim.isValid() ? spec.aim : null;
            spec.shooter.accept(new Shot(from.center().clone(), from.normal().clone(), target, fired[0]));
            flash(from, spec.options.color());
            fired[0]++;
        }, Math.max(1, delay), Math.max(1, spec.options.shotInterval()));
        guns.put(display, gun[0]);
    }

    /**
     * <b>陣は出したまま、1 発も撃たせない。</b>{@link #arm} を呼ぶまで発射役は存在しない。
     *
     * <p>詠唱中の陣のためのもの。<b>出した直後（同じ tick）に呼ぶこと</b>——
     * 発射役は最短でも 1 tick 後にしか走らないので、間に合う。
     *
     * @param hold {@code Options#held} で足した tick 数。{@link #arm} したときに
     *             <b>yml に書いたとおりの遅れ</b>（輪なら stagger 込み）で撃ち始めるために引く
     */
    public void withhold(ItemDisplay display, int hold) {
        BukkitTask gun = guns.remove(display);
        if (gun != null) {
            gun.cancel();
        }
        GunSpec spec = specs.get(display);
        if (spec != null) {
            spec.rearmDelay = Math.max(1, spec.options.shotDelay() - Math.max(0, hold));
        }
    }

    /** {@link #withhold} で止めた陣に発射役を付ける。撃つものが無ければ何もしない。 */
    public void arm(ItemDisplay display) {
        GunSpec spec = specs.get(display);
        if (spec != null && !guns.containsKey(display) && display.isValid()) {
            scheduleGun(display, spec, spec.rearmDelay);
        }
    }

    /**
     * 1 tick あたりの移動量を測って均す。<b>先読みの元。</b>
     *
     * <p>生の差分をそのまま使うと、位置のばらつき（移動パケットの間隔は一定ではない）が
     * {@link #STEP} 倍されて陣が震える。ワールドをまたいだときと、
     * {@link #DRIFT_MAX} を超える跳び（テレポート）では先読みを捨てる。
     */
    static Vector blendDrift(Vector drift, Placement from, Placement to, int period) {
        if (from == null || to == null || from.center().getWorld() != to.center().getWorld()) {
            return new Vector();
        }
        Vector step = to.center().toVector().subtract(from.center().toVector()).multiply(1.0 / period);
        if (step.length() > DRIFT_MAX) {
            return new Vector();
        }
        return drift.multiply(1.0 - DRIFT_BLEND).add(step.multiply(DRIFT_BLEND));
    }

    /** 発射の合図。陣の中心に色の粒と音。 */
    private static void flash(Placement at, Color color) {
        Location c = at.center();
        c.getWorld().spawnParticle(Particle.DUST, c, 16, 0.25, 0.25, 0.25, 0.0,
                new Particle.DustOptions(color, 1.4f));
        c.getWorld().spawnParticle(Particle.END_ROD, c, 4, 0.1, 0.1, 0.1, 0.05);
        c.getWorld().playSound(c, Sound.ENTITY_BLAZE_SHOOT, 0.7f, 1.5f);
    }

    /** 進行役と発射役を止める。<b>撃つのは即座に止まる</b>（陣の消え方とは無関係）。 */
    private void stop(ItemDisplay display) {
        BukkitTask task = tickers.remove(display);
        if (task != null) {
            task.cancel();
        }
        BukkitTask gun = guns.remove(display);
        if (gun != null) {
            gun.cancel();
        }
        specs.remove(display);
    }

    /** 陣を消す。二重に呼んでも安全。 */
    public void remove(ItemDisplay display) {
        live.remove(display);
        stop(display);
        if (display.isValid()) {
            display.remove();
        }
    }

    /**
     * 進行役を止めて、{@code ticks} tick かけて {@code endRadius} まで大きさを変えてから消す。
     *
     * <p><b>透明度は動かせない</b>（テクスチャの α は {@code dyed_color} 側で、
     * Display の補間対象ではない）ので、<b>開閉は大きさでやる</b>。
     * {@link Options#fadeOutTicks()} は「あらかじめ決まった長さの陣」用で、
     * 詠唱のように<b>いつ終わるか分からない</b>ものには使えない。こちらは
     * 好きなときに呼べる。
     *
     * <p>1 パケットだけ送ってクライアントの補間に任せる（進行役は止めるので
     * 途中で上書きされない）。回転は今の姿勢のまま据え置く。数 tick なので回転が
     * 止まって見えることはない。
     *
     * @param endRadius 終わりの半径 [ブロック]。0 に近づければ閉じる、
     *                  今より大きくすれば「弾けて消える」
     */
    public void dissolve(ItemDisplay display, int ticks, double endRadius) {
        if (display == null) {
            return;
        }
        stop(display);
        if (!display.isValid()) {
            live.remove(display);
            return;
        }
        int d = Math.max(1, ticks);
        Transformation now = display.getTransformation();
        float s = (float) (Math.max(0.001, endRadius) * SCALE_PER_RADIUS);
        display.setInterpolationDelay(0);
        display.setInterpolationDuration(d);
        display.setTransformation(new Transformation(
                now.getTranslation(), now.getLeftRotation(), new Vector3f(s, s, s), now.getRightRotation()));
        Bukkit.getScheduler().runTaskLater(plugin, () -> remove(display), d + 1L);
    }

    /**
     * <b>置き去りの陣を掃除する。</b>進行役（タイマー）はプラグインの中にしか無いので、
     * それだけが死ぬと実体がワールドに残る。印が付いていて {@link #live} に居ないものは、
     * <b>前の世代の置き土産</b>なので消してよい。
     *
     * @return 消した数
     */
    public int sweep() {
        int removed = 0;
        for (Entity entity : strays()) {
            entity.remove();
            removed++;
        }
        // **掃除したら作り置きを捨てる。** 残すと status が消したはずの数を出し続ける
        forgetStrayCount();
        return removed;
    }

    /**
     * <b>置き去りの陣を数えるだけ（消さない）。</b>{@code /mcrpg spells status} 用。
     *
     * <p>数を見るのに {@link #sweep()} を使うと<b>見た瞬間に消えてしまい、
     * 「本当に置き去りが出続けているのか」を観察できない</b>。
     * 消すのは {@code panic} / {@code reload} の仕事なので、覗く口は分けておく。
     */
    /** 置き去りの枚数。<b>数えるだけで消さない</b>（消すと見た瞬間に消えて観察できない）。 */
    public int strayCount() {
        // **全ワールドの ItemDisplay を歩くので、聞かれるたびには数えない。**
        // /mcrpg spells status は誰でも打てる——連打で全エンティティ走査を起こせると、
        // 「重いのを見つける道具」がそれ自体で重くなる。5 秒だけ使い回す
        long now = System.currentTimeMillis();
        if (strayCache >= 0 && now - strayCacheAt < STRAY_CACHE_MS) {
            return strayCache;
        }
        strayCache = strays().size();
        strayCacheAt = now;
        return strayCache;
    }

    /** 置き去りの数え直しを次の問い合わせで強制する（掃除の直後など）。 */
    public void forgetStrayCount() {
        strayCache = -1;
    }

    /** 印が付いているのに帳簿 ({@link #live}) に居ない実体。<b>前の世代の置き土産。</b> */
    private List<Entity> strays() {
        List<Entity> found = new ArrayList<>();
        for (World world : Bukkit.getWorlds()) {
            for (Entity entity : world.getEntitiesByClass(ItemDisplay.class)) {
                if (entity.getPersistentDataContainer().has(MARK,
                        org.bukkit.persistence.PersistentDataType.BYTE)
                        && !live.contains(entity)) {
                    found.add(entity);
                }
            }
        }
        return found;
    }

    /** プラグインが落ちるときに全部消す。**残すとワールドに居座る。** */
    public void removeAll() {
        for (ItemDisplay display : Set.copyOf(live)) {
            if (display.isValid()) {
                display.remove();
            }
        }
        live.clear();
        for (BukkitTask task : tickers.values()) {
            task.cancel();
        }
        tickers.clear();
        for (BukkitTask task : guns.values()) {
            task.cancel();
        }
        guns.clear();
        specs.clear();
    }

    public int liveCount() {
        return live.size();
    }

    // ------------------------------------------------------------

    /** rpm から t tick 時点の角度 [rad]。20 tps。 */
    static double angle(double rpm, double ticks) {
        return rpm / 60.0 * 2.0 * Math.PI * (ticks / 20.0);
    }

    /**
     * フェードの倍率 (0..1)。開くのと閉じるのを scale でやる。
     *
     * <p>純関数にしてあるのは、境目 (fadein と fadeout が重なる短い陣) を
     * エンティティ無しで確かめられるようにするため。
     */
    static double fade(Options o, int t) {
        double in = o.fadeInTicks() > 0 ? Math.min(1.0, (double) t / o.fadeInTicks()) : 1.0;
        double out = 1.0;
        if (o.fadeOutTicks() > 0) {
            int left = o.durationTicks() - t;
            out = Math.max(0.0, Math.min(1.0, (double) left / o.fadeOutTicks()));
        }
        return Math.max(0.001, Math.min(in, out));
    }

    /** yaw / pitch を落とした複製。**踏んではいけない 5 点目。** */
    public static Location flat(Location location) {
        return new Location(location.getWorld(), location.getX(), location.getY(), location.getZ());
    }

    private static final Vector UP = new Vector(0.0, 1.0, 0.0);

    /**
     * 角度・半径・法線を Display の変換へ落とす。
     * 並びは {@code R_align * Ry(angle) * R180}。R180 の打ち消しは leftRotation の**右**端
     * （モデル座標に一番近い側）。R_align は +Y を法線へ向ける最小回転で、
     * 面内の向きは決まらないが、陣は回っているので見た目には出ない。
     */
    static Quaternionf rotation(double angleRad, Vector normal) {
        return new Quaternionf()
                .rotationTo(0.0f, 1.0f, 0.0f, (float) normal.getX(), (float) normal.getY(), (float) normal.getZ())
                .rotateY((float) (angleRad + Math.PI));
    }

    private static void apply(ItemDisplay display, double angleRad, double radius, Vector normal) {
        float s = (float) (radius * SCALE_PER_RADIUS);
        display.setTransformation(new Transformation(
                new Vector3f(0.0f, 0.0f, 0.0f), rotation(angleRad, normal),
                new Vector3f(s, s, s), new Quaternionf()));
    }

    /** {@code "c020ff"} / {@code "#c020ff"} を色にする。読めなければ null。 */
    public static Color parseColor(String text) {
        String hex = text.startsWith("#") ? text.substring(1) : text;
        if (hex.length() != 6) {
            return null;
        }
        try {
            return Color.fromRGB(Integer.parseInt(hex, 16));
        } catch (IllegalArgumentException e) {   // 数値でない / 範囲外 (fromRGB)
            return null;
        }
    }
}
