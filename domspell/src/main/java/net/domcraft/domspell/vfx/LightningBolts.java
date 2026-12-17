package net.domcraft.domspell.vfx;

import io.papermc.paper.datacomponent.DataComponentTypes;
import net.kyori.adventure.key.Key;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.entity.Display;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.LivingEntity;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;

/**
 * 「リアルな雷」の VFX。パーティクルではなく、リソースパックのテクスチャを貼った
 * {@link ItemDisplay} を<b>区間 1 つにつき 1 体</b>並べて 1 本の稲妻にする。
 *
 * <p>アセットは {@code /opt/mcrpg/pack/assets/srpg/...}（生成は
 * {@code /opt/mcrpg/tools/gen_lightning.py}）。AnimLLM のリソースパックへ相乗りして配られる。
 *
 * <h2>モデルの約束</h2>
 * 1 区間ぶんの「棒」。16x16 の板 4 枚を Y 軸まわり 0/45/90/135 度で交差させたもので、
 * モデル中心 (8,8,8) が ItemDisplay の位置、<b>局所 +Y が棒の長さ方向</b>。
 * よって {@code scale = (幅, 長さ, 幅)}、{@code leftRotation = rotationTo(+Y, 区間の向き)}。
 * 原点まわりで対称なので、{@link MagicCircles} が入れている
 * <b>ItemDisplay 内蔵の Y180 の打ち消しは要らない</b>。
 *
 * <h2>形の作り方</h2>
 * 雲（着弾点の真上 {@code height}、水平に {@code spread} だけ散らす）から着弾点までを
 * <b>中点変位</b>（midpoint displacement）で {@code levels} 回割る。各区間の中点を、
 * その区間に垂直なランダム方向へ {@code |区間| * sway * U(-1,1)} 動かす。
 * 端点は動かさないので<b>着弾点は必ず狙った点に落ちる</b>。
 * 枝は主経路の上から 15〜75% の頂点から生やし、進行方向を 25〜50 度だけ折って空中で終わる。
 *
 * <h2>時間変化（帰還雷撃）</h2>
 * 実際の落雷は 1 本の経路を何度も電流が往復して「ちらつく」。ここでも
 * {@code strokes} 回、幅を段階的に細くしては {@code gap} tick 暗転する。
 * <b>枝が出るのは最初の一撃だけ</b>（後続の帰還雷撃は同じ主経路だけを通る）。
 * 補間はしない（{@code interpolationDuration = 0}）。雷は滑らかに動くものではない。
 *
 * <h2>空全体の閃光</h2>
 * バニラの雷エンティティはクライアント側で {@code ClientLevel.setSkyFlashTime(2)} を起こし、
 * <b>空全体が白く光る</b>。これは他の手段では出せない。一方でバニラの雷は自分の位置から
 * 上へ 128 ブロックの白い角柱を描くので見せたくない。そこで
 * <b>ワールド最下層の 60 下</b>に効果専用の雷を落とす（{@code minHeight - 64} より下だと
 * エンティティが即破棄されて閃光も出ないので -60）。角柱は岩盤の下に隠れる。
 *
 * <p><b>既定は無効。</b> バニラの雷エンティティは自前で {@code ENTITY_LIGHTNING_BOLT_THUNDER}
 * を volume 10000（= 事実上サーバー全体）で鳴らすので、<b>閃光を出すと長く響く雷鳴が
 * 必ず付いてくる</b>。分離する手段は無い（音だけ止める API が無い）。
 * 雷鳴が要らないという指示（2026-09-07）に合わせて既定を切ってある。
 *
 * <h2>予告の魔法陣（既定 0.7 秒）</h2>
 * {@code warnTicks > 0}（既定 14 = 0.7 秒）なら、まず着弾点の足元に {@link MagicCircles} の
 * 陣を出し、{@code warnTicks} tick 後に上の落雷を走らせる。
 * <b>陣は着弾点に固定する</b>（{@code follow = null}）。相手を追うと避けようが無くなるので、
 * 「動けば避けられる」を成り立たせるためにここは追従させない。
 * <b>陣の大きさ（{@code warnRadius}、既定 1.0）は当たり判定の大きさを表さない。</b>
 * あれは「ここに落ちる」という狙点の目印で、巻き込む範囲は {@code srpglightning} の
 * {@code radius} が別に持つ。大きく描くと画面が陣で埋まって狙点が読めなくなる。
 * ダメージを入れるのは {@code strike(impact, o, onImpact)} の {@code onImpact} で、
 * <b>陣が出た瞬間ではなく 1 撃目のフレーム</b>で 1 回だけ呼ぶ。
 * 遅延は全て {@link #tasks} に入れてあるので、{@link #removeAll()} で
 * <b>プラグインが落ちた後に落雷だけが走ることはない</b>。
 */
public final class LightningBolts {

    /** アイテムモデル定義のキー（既定の「自然な雷」）。 */
    public static final String ITEM_MODEL = "srpg:lightning";

    /** 効果専用の雷を落とす深さ。{@code minHeight} からの相対。 */
    public static final int FLASH_DEPTH = -60;

    /** 継ぎ目を隠すための長さの伸ばし率。 */
    private static final double OVERLAP = 1.04;

    /** 枝の太さ / 孫枝の太さ（主経路に対する比）。 */
    private static final double BRANCH_WIDTH = 0.55;
    private static final double TWIG_WIDTH = 0.6;

    /** 暗転中の幅。0 にすると Display が消えてしまう環境があるので極小値にする。 */
    private static final double DARK = 0.0005;

    private final Plugin plugin;

    /** 予告の陣を出す先。落雷は陣の出し方を知らない（{@link MagicCircles} に任せる）。 */
    private final MagicCircles circles;

    /**
     * 生きている棒。プラグインが落ちるときに消すために持つ。
     * {@link MagicCircles} の live と同じ理由で<b>弱参照にしない</b>。
     */
    private final Set<ItemDisplay> live = new LinkedHashSet<>();
    private final Set<BukkitTask> tasks = new LinkedHashSet<>();

    private final Random random = new Random();

    public LightningBolts(Plugin plugin, MagicCircles circles) {
        this.plugin = plugin;
        this.circles = circles;
    }

    /** {@code srpglightning} の引数一式。 */
    public record Options(double height, double spread, int levels, double sway, int branches,
                          double width, int strokes, int gap, boolean skyFlash, boolean sound,
                          boolean particles, String model, float viewRange,
                          int warnTicks, double warnRadius, Color warnColor) {

        public static Options defaults() {
            // skyFlash の既定は false。**空の閃光を出すとバニラの雷鳴が必ず付いてくる**ため
            // (下の skyFlash() の説明)。閃光が欲しいときだけ skyflash=true / flash で足す
            return new Options(30.0, 6.0, 5, 0.3, 4, 0.45, 3, 2, false, true, true,
                    ITEM_MODEL, 3.0f, 14, 1.0, null);
        }

        /** 強さだけ差し替える（コマンドの試し撃ち用）。 */
        public Options with(int strokes, double height, String model) {
            return new Options(height, spread, levels, sway, branches, width,
                    strokes, gap, skyFlash, sound, particles, model, viewRange,
                    warnTicks, warnRadius, warnColor);
        }

        /** 空の閃光だけ差し替える。superflat では角柱が露出するので切って見比べる。 */
        public Options withSkyFlash(boolean value) {
            return new Options(height, spread, levels, sway, branches, width,
                    strokes, gap, value, sound, particles, model, viewRange,
                    warnTicks, warnRadius, warnColor);
        }

        /** 予告の長さだけ差し替える（{@code 0} で予告なし）。 */
        public Options withWarn(int ticks) {
            return new Options(height, spread, levels, sway, branches, width,
                    strokes, gap, skyFlash, sound, particles, model, viewRange,
                    ticks, warnRadius, warnColor);
        }
    }

    /** 稲妻 1 区間。{@code a} から {@code b} へ太さ {@code width}。{@code branch} なら枝。 */
    public record Segment(Vector a, Vector b, double width, boolean branch) {
    }

    /** 出した 1 区間の実体。幅を毎 tick 掛け直すために元の寸法を持つ。 */
    private record Live(ItemDisplay display, double width, float length, Quaternionf rotation, boolean branch) {
    }

    /** 1 tick ぶんの見え方。 */
    private record Frame(double width, boolean branches, boolean strokeStart, boolean first) {
    }

    // ------------------------------------------------------------
    // 形状生成（純関数。エンティティに触らない）
    // ------------------------------------------------------------

    /**
     * 主経路と枝をまとめて作る。<b>終点は {@code impact} ちょうど</b>（動かさない）。
     *
     * @param impact 着弾点
     * @param o      引数
     * @param rnd    乱数
     */
    public static List<Segment> build(Vector impact, Options o, Random rnd) {
        List<Vector> main = mainPath(impact, o, rnd);
        List<Segment> out = new ArrayList<>(link(main, o.width(), false));
        out.addAll(branches(main, impact, o, rnd));
        return out;
    }

    /** 雲から着弾点までの主経路の頂点列。 */
    public static List<Vector> mainPath(Vector impact, Options o, Random rnd) {
        // 雲側の始点。半径 spread の円板に一様（sqrt を取らないと中心に偏る）
        double theta = rnd.nextDouble() * Math.PI * 2.0;
        double r = o.spread() * Math.sqrt(rnd.nextDouble());
        Vector start = impact.clone().add(new Vector(Math.cos(theta) * r, o.height(), Math.sin(theta) * r));
        List<Vector> points = new ArrayList<>(List.of(start, impact.clone()));
        for (int i = 0; i < o.levels(); i++) {
            points = subdivide(points, o.sway(), rnd);
        }
        return points;
    }

    /** 中点変位を 1 段。端点は動かさない。 */
    static List<Vector> subdivide(List<Vector> points, double sway, Random rnd) {
        List<Vector> out = new ArrayList<>(points.size() * 2);
        for (int i = 0; i < points.size() - 1; i++) {
            Vector a = points.get(i);
            Vector b = points.get(i + 1);
            Vector mid = a.clone().add(b).multiply(0.5);
            Vector along = b.clone().subtract(a);
            double len = along.length();
            if (len > 1.0e-6) {
                Vector perp = perpendicular(along, rnd);
                mid.add(perp.multiply(len * sway * (rnd.nextDouble() * 2.0 - 1.0)));
            }
            out.add(a);
            out.add(mid);
        }
        out.add(points.get(points.size() - 1));
        return out;
    }

    /** {@code dir} に垂直なランダム単位ベクトル。 */
    static Vector perpendicular(Vector dir, Random rnd) {
        Vector d = dir.clone().normalize();
        for (int i = 0; i < 8; i++) {
            Vector guess = new Vector(rnd.nextDouble() * 2.0 - 1.0,
                    rnd.nextDouble() * 2.0 - 1.0, rnd.nextDouble() * 2.0 - 1.0);
            Vector perp = guess.crossProduct(d);
            if (perp.lengthSquared() > 1.0e-6) {
                return perp.normalize();
            }
        }
        // ほぼ起きないが、真横に倒しておく
        Vector fallback = Math.abs(d.getY()) > 0.9 ? new Vector(1, 0, 0) : new Vector(0, 1, 0);
        return fallback.crossProduct(d).normalize();
    }

    /** 頂点列を区間の列にする。 */
    static List<Segment> link(List<Vector> points, double width, boolean branch) {
        List<Segment> out = new ArrayList<>();
        for (int i = 0; i < points.size() - 1; i++) {
            Vector a = points.get(i);
            Vector b = points.get(i + 1);
            if (b.clone().subtract(a).lengthSquared() > 1.0e-8) {
                out.add(new Segment(a.clone(), b.clone(), width, branch));
            }
        }
        return out;
    }

    /**
     * 枝。主経路の上から 15〜75% の頂点から生やす。長さは「そこから着弾点までの残り」の
     * 20〜45%。<b>地面には着かない</b>（空中で終わる）。確率 0.5 で孫枝を 1 本。
     */
    static List<Segment> branches(List<Vector> main, Vector impact, Options o, Random rnd) {
        List<Segment> out = new ArrayList<>();
        int n = main.size();
        if (n < 4 || o.branches() <= 0) {
            return out;
        }
        int lo = (int) Math.floor(n * 0.15);
        int hi = (int) Math.floor(n * 0.75);
        if (hi <= lo) {
            return out;
        }
        for (int i = 0; i < o.branches(); i++) {
            int idx = lo + rnd.nextInt(hi - lo);
            Vector from = main.get(idx);
            Vector along = main.get(idx + 1).clone().subtract(from);
            if (along.lengthSquared() < 1.0e-8) {
                continue;
            }
            Vector dir = bend(along.normalize(), rnd);
            double remaining = impact.distance(from);
            double length = remaining * (0.2 + rnd.nextDouble() * 0.25);
            if (length < 0.5) {
                continue;
            }
            List<Vector> path = new ArrayList<>(List.of(from.clone(),
                    from.clone().add(dir.clone().multiply(length))));
            for (int k = 0; k < 3; k++) {
                path = subdivide(path, o.sway(), rnd);
            }
            double width = o.width() * BRANCH_WIDTH;
            out.addAll(link(path, width, true));

            if (rnd.nextDouble() < 0.5 && path.size() >= 4) {
                int j = 1 + rnd.nextInt(path.size() - 2);
                Vector twigFrom = path.get(j);
                Vector twigAlong = path.get(j + 1).clone().subtract(twigFrom);
                if (twigAlong.lengthSquared() < 1.0e-8) {
                    continue;
                }
                Vector twigDir = bend(twigAlong.normalize(), rnd);
                List<Vector> twig = new ArrayList<>(List.of(twigFrom.clone(),
                        twigFrom.clone().add(twigDir.multiply(length * 0.5))));
                for (int k = 0; k < 2; k++) {
                    twig = subdivide(twig, o.sway(), rnd);
                }
                out.addAll(link(twig, width * TWIG_WIDTH, true));
            }
        }
        return out;
    }

    /** 進行方向をランダムな垂直軸まわりに 25〜50 度折る。上向きになったら下向きへ返す。 */
    static Vector bend(Vector dir, Random rnd) {
        Vector axis = perpendicular(dir, rnd);
        double angle = Math.toRadians(25.0 + rnd.nextDouble() * 25.0);
        Vector bent = dir.clone().rotateAroundAxis(axis, angle);
        if (bent.getY() > 0.0) {
            bent.setY(-bent.getY());
        }
        if (bent.lengthSquared() < 1.0e-8) {
            return new Vector(0, -1, 0);
        }
        return bent.normalize();
    }

    // ------------------------------------------------------------
    // 表示
    // ------------------------------------------------------------

    /**
     * 落とす。呼び出しは<b>主スレッド</b>であること（エンティティを生成するため）。
     *
     * @param impact 着弾点。yaw / pitch はここで落とす
     */
    public void strike(Location impact, Options options) {
        strike(impact, options, null);
    }

    /**
     * 落とす。{@code warnTicks > 0} なら<b>先に予告の陣</b>を出し、その ticks 後に落とす。
     * 呼び出しは<b>主スレッド</b>であること（エンティティを生成するため）。
     *
     * @param impact   着弾点。yaw / pitch はここで落とす
     * @param onImpact <b>雷が実際に落ちる瞬間</b>（1 撃目のフレーム）に 1 回だけ呼ぶ。null 可。
     *                 ダメージはここで入れる。<b>陣が出た瞬間ではない</b>
     */
    public void strike(Location impact, Options options, Runnable onImpact) {
        if (impact == null || impact.getWorld() == null) {
            return;
        }
        World world = impact.getWorld();
        Location at = MagicCircles.flat(impact);
        Options o = clamp(options, world, at);
        if (o.warnTicks() <= 0) {
            fall(world, at, o, onImpact);
            return;
        }
        warn(world, at, o);
        // **必ず tasks に入れる。** removeAll() で取り消せないと、プラグインが落ちた後に
        // 落雷（とダメージ）だけが走る
        final BukkitTask[] later = {null};
        later[0] = Bukkit.getScheduler().runTaskLater(plugin, () -> {
            tasks.remove(later[0]);
            fall(world, at, o, onImpact);
        }, o.warnTicks());
        tasks.add(later[0]);
    }

    /** 予告なしで今すぐ落とす本体。{@code o} は {@link #clamp} 済みであること。 */
    private void fall(World world, Location at, Options o, Runnable onImpact) {
        List<Segment> segments = build(at.toVector(), o, random);
        List<Live> mainSegs = new ArrayList<>();
        List<Live> branchSegs = new ArrayList<>();
        for (Segment segment : segments) {
            Live entry = spawn(world, segment, o);
            if (entry != null) {
                (segment.branch() ? branchSegs : mainSegs).add(entry);
            }
        }
        if (mainSegs.isEmpty()) {
            // 形が作れなかったとき（起きないはずだが）ダメージまで落とさない
            call(onImpact);
            return;
        }
        // 雲側の始点（照り返しの粒に使う）
        Vector cloud = segments.get(0).a();
        run(world, at, cloud, o, mainSegs, branchSegs, onImpact);
    }

    /**
     * 予告。着弾点の足元に陣を出し（<b>固定。相手を追わない</b>）、音と粒を撒く。
     * 陣は {@code warnTicks + 2} tick 生きるので、落雷の 1 撃目と 2 tick だけ重なる。
     */
    private void warn(World world, Location at, Options o) {
        MagicCircles.Options circle = new MagicCircles.Options(
                o.warnRadius(), o.warnTicks() + 2, 60.0, warnColor(o),
                0.05, Math.min(4, o.warnTicks() / 2), 4, true, false, o.viewRange(),
                MagicCircles.Facing.FLAT, 0.0, 0.0, true, 0, 4, 5, false);
        circles.spawn(MagicCircles.flat(at), circle, null);       // follow = null で固定
        if (o.sound()) {
            world.playSound(at, Sound.BLOCK_BEACON_POWER_SELECT, 1.2f, 1.7f);
        }
        if (!o.particles()) {
            return;
        }
        double spread = o.warnRadius() * 0.5;
        final int[] left = {o.warnTicks()};
        final BukkitTask[] task = {null};
        task[0] = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            world.spawnParticle(Particle.ELECTRIC_SPARK, at, 6, spread, 0.1, spread, 0.02);
            left[0] -= 2;
            if (left[0] <= 0) {
                task[0].cancel();
                tasks.remove(task[0]);
            }
        }, 0L, 2L);
        tasks.add(task[0]);
    }

    /** 予告の陣の色。{@code warnColor} が無ければモデルから決める。 */
    static Color warnColor(Options o) {
        if (o.warnColor() != null) {
            return o.warnColor();
        }
        return switch (o.model() == null ? ITEM_MODEL : o.model()) {
            case "srpg:lightning_violet" -> Color.fromRGB(0xC86EFF);
            case "srpg:lightning_red" -> Color.fromRGB(0xFF6E46);
            default -> Color.fromRGB(0x8FB4FF);
        };
    }

    /** {@code onImpact} を安全に呼ぶ。例外で演出（と後片付け）を止めない。 */
    private void call(Runnable onImpact) {
        if (onImpact == null) {
            return;
        }
        try {
            onImpact.run();
        } catch (RuntimeException e) {
            plugin.getLogger().warning("srpglightning: 着弾時の処理で例外: " + e);
        }
    }

    /** ワールドの上限と最低の高さで {@code height} を丸める。 */
    static Options clamp(Options o, World world, Location at) {
        double max = world.getMaxHeight() - 1 - at.getY();
        double height = Math.max(8.0, Math.min(o.height(), Math.max(8.0, max)));
        return new Options(height, Math.max(0.0, o.spread()), Math.max(1, Math.min(8, o.levels())),
                o.sway(), Math.max(0, o.branches()), Math.max(0.01, o.width()),
                Math.max(1, Math.min(10, o.strokes())), Math.max(0, Math.min(20, o.gap())),
                o.skyFlash(), o.sound(), o.particles(), o.model(), o.viewRange(),
                Math.max(0, Math.min(200, o.warnTicks())), Math.max(0.05, o.warnRadius()),
                o.warnColor());
    }

    /** 1 区間ぶんの ItemDisplay。 */
    private Live spawn(World world, Segment segment, Options o) {
        Vector along = segment.b().clone().subtract(segment.a());
        float length = (float) along.length();
        if (length < 1.0e-4) {
            return null;
        }
        Vector dir = along.clone().multiply(1.0 / length);
        Location center = new Location(world,
                (segment.a().getX() + segment.b().getX()) * 0.5,
                (segment.a().getY() + segment.b().getY()) * 0.5,
                (segment.a().getZ() + segment.b().getZ()) * 0.5);   // yaw / pitch は 0

        ItemStack item = new ItemStack(Material.PAPER);
        item.setData(DataComponentTypes.ITEM_MODEL, Key.key(o.model()));

        Quaternionf rotation = rotation(dir);
        ItemDisplay display = world.spawn(center, ItemDisplay.class, d -> {
            d.setItemStack(item);
            d.setBillboard(Display.Billboard.FIXED);
            d.setBrightness(new Display.Brightness(15, 15));
            d.setViewRange(o.viewRange());
            d.setPersistent(false);
            // **雷は滑らかにしない。** 補間を入れると太さの切り替えが鈍り、
            // 「ちらつき」が「脈動」に見えてしまう
            d.setInterpolationDelay(0);
            d.setInterpolationDuration(0);
            d.setTeleportDuration(0);
            apply(d, rotation, segment.width(), length);
        });
        live.add(display);
        return new Live(display, segment.width(), length, rotation, segment.branch());
    }

    /** 局所 +Y を区間の向きへ。モデルは原点対称なので R180 の打ち消しは要らない。 */
    static Quaternionf rotation(Vector dir) {
        return new Quaternionf().rotationTo(0.0f, 1.0f, 0.0f,
                (float) dir.getX(), (float) dir.getY(), (float) dir.getZ());
    }

    private static void apply(ItemDisplay display, Quaternionf rotation, double width, float length) {
        float w = (float) width;
        display.setTransformation(new Transformation(
                new Vector3f(0.0f, 0.0f, 0.0f), new Quaternionf(rotation),
                new Vector3f(w, (float) (length * OVERLAP), w), new Quaternionf()));
    }

    /**
     * 帰還雷撃の時間表。1 tick ずつ進む。
     *
     * <pre>
     * 1 撃目  1.00 → 0.65 → 0.30 → (暗転 gap)     枝は 2 tick 目まで
     * 2 撃目  0.85 → 0.45 → 0.20 → (暗転 gap)     主経路だけ
     * 最後    0.60 → 0.30 → 除去
     * </pre>
     */
    static List<Frame> schedule(Options o) {
        List<Frame> frames = new ArrayList<>();
        for (int s = 0; s < o.strokes(); s++) {
            boolean last = s == o.strokes() - 1;
            double[] widths = s == 0 ? new double[]{1.0, 0.65, 0.3}
                    : last ? new double[]{0.6, 0.3}
                    : new double[]{0.85, 0.45, 0.2};
            for (int k = 0; k < widths.length; k++) {
                frames.add(new Frame(widths[k], s == 0 && k < 2, k == 0, s == 0));
            }
            if (!last) {
                for (int g = 0; g < o.gap(); g++) {
                    frames.add(new Frame(DARK, false, false, false));
                }
            }
        }
        return frames;
    }

    private void run(World world, Location impact, Vector cloud, Options o,
                     List<Live> mainSegs, List<Live> branchSegs, Runnable onImpact) {
        List<Frame> frames = schedule(o);
        final int[] t = {0};
        final boolean[] branchesGone = {branchSegs.isEmpty()};
        final BukkitTask[] task = {null};
        task[0] = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            if (t[0] >= frames.size()) {
                for (Live entry : mainSegs) {
                    remove(entry.display());
                }
                for (Live entry : branchSegs) {
                    remove(entry.display());
                }
                task[0].cancel();
                tasks.remove(task[0]);
                return;
            }
            Frame frame = frames.get(t[0]);
            if (t[0] == 0) {
                // **ダメージはここ。** 予告の陣が出た瞬間ではなく、雷が落ちるフレーム
                call(onImpact);
            }
            if (frame.strokeStart()) {
                effects(world, impact, cloud, o, mainSegs, frame.first());
            }
            for (Live entry : mainSegs) {
                if (entry.display().isValid()) {
                    apply(entry.display(), entry.rotation(), entry.width() * frame.width(), entry.length());
                }
            }
            if (!frame.branches() && !branchesGone[0]) {
                for (Live entry : branchSegs) {
                    remove(entry.display());
                }
                branchesGone[0] = true;
            } else if (frame.branches()) {
                for (Live entry : branchSegs) {
                    if (entry.display().isValid()) {
                        apply(entry.display(), entry.rotation(), entry.width() * frame.width(), entry.length());
                    }
                }
            }
            t[0]++;
        }, 1L, 1L);
        tasks.add(task[0]);
    }

    /** 音・粒・空の閃光。{@code first} は 1 撃目（音と粒を全部出す）。 */
    private void effects(World world, Location impact, Vector cloud, Options o,
                         List<Live> mainSegs, boolean first) {
        if (o.skyFlash()) {
            skyFlash(world, impact);
        }
        if (o.sound() && first) {
            // 着弾の破裂音だけ。**長く響く雷鳴 (ENTITY_LIGHTNING_BOLT_THUNDER) は鳴らさない**
            //。あれはバニラの落雷と同じ「遠くまで届く鳴り」で、
            // 術として撃つものに毎回付くとくどい。
            //
            // **ただし skyFlash を有効にすると、こちらが鳴らさなくても雷鳴は鳴る。**
            // 空の閃光はバニラの雷エンティティでしか起こせず、その雷が自前で
            // THUNDER を volume 10000 (= 事実上サーバー全体) で鳴らすため。
            // 分離する手段は無いので、雷鳴を消したいなら skyFlash を切るしかない
            // (既定を false にしてある)。
            float pitch = 0.9f + random.nextFloat() * 0.2f;
            world.playSound(impact, Sound.ENTITY_LIGHTNING_BOLT_IMPACT, 3.0f, pitch);
        }
        if (!o.particles()) {
            return;
        }
        if (first) {
            world.spawnParticle(Particle.ELECTRIC_SPARK, impact, 60, 0.6, 0.6, 0.6, 0.35);
            world.spawnParticle(Particle.FLASH, impact, 1, 0.0, 0.0, 0.0, 0.0);
            world.spawnParticle(Particle.CLOUD, impact, 6, 0.3, 0.2, 0.3, 0.02);
            Location top = new Location(world, cloud.getX(), cloud.getY(), cloud.getZ());
            world.spawnParticle(Particle.FLASH, top, 2, 0.5, 0.5, 0.5, 0.0);
            for (int i = 0; i < mainSegs.size(); i += 3) {
                Location mid = mainSegs.get(i).display().getLocation();
                world.spawnParticle(Particle.END_ROD, mid, 1, 0.05, 0.05, 0.05, 0.02);
            }
        } else {
            world.spawnParticle(Particle.ELECTRIC_SPARK, impact, 20, 0.5, 0.5, 0.5, 0.3);
        }
    }

    /**
     * 空全体を白く光らせる。<b>ワールド最下層の 60 下</b>に効果専用のバニラ雷を落とす。
     * 角柱（自分の位置から上へ 128 ブロック）は岩盤の下に隠れる。
     * {@code minHeight - 64} より下だとエンティティが即破棄されて閃光も出ないので -60。
     *
     * <p><b>隠れるのは地表が {@code minHeight + 68} より上にあるときだけ。</b>
     * superflat（{@code /opt/animllm-mc} は地表 y=-60）だと角柱の上 64 ブロックが露出する。
     * これ以上深くは出せない（破棄される）ので、そこは {@code skyflash=false} /
     * {@code /mcrpg lightning noflash} で切って見比べる。
     */
    private void skyFlash(World world, Location impact) {
        try {
            world.strikeLightningEffect(new Location(world,
                    impact.getX(), world.getMinHeight() + FLASH_DEPTH, impact.getZ()));
        } catch (RuntimeException e) {                 // ワールドの設定次第で拒まれても演出は続ける
            plugin.getLogger().warning("srpglightning: 空の閃光を出せなかった: " + e);
        }
    }

    // ------------------------------------------------------------

    /**
     * 視線の先の着弾点。ブロックに当たればその点、当たらなければ視線の終点から
     * 真下へ 64 ブロック探して地面。それも無ければ視線の終点。
     */
    public static Location lookImpact(LivingEntity caster, double range) {
        Location eye = caster.getEyeLocation();
        World world = eye.getWorld();
        Vector dir = eye.getDirection();
        RayTraceResult hit = world.rayTraceBlocks(eye, dir, range, FluidCollisionMode.NEVER, true);
        if (hit != null && hit.getHitPosition() != null) {
            return hit.getHitPosition().toLocation(world);
        }
        Location end = eye.clone().add(dir.clone().multiply(range));
        RayTraceResult down = world.rayTraceBlocks(MagicCircles.flat(end), new Vector(0, -1, 0),
                64.0, FluidCollisionMode.NEVER, true);
        if (down != null && down.getHitPosition() != null) {
            return down.getHitPosition().toLocation(world);
        }
        return MagicCircles.flat(end);
    }

    /** {@code natural} / {@code violet} / {@code red} を {@code srpg:lightning*} に直す。 */
    public static String modelKey(String text) {
        if (text == null || text.isBlank()) {
            return ITEM_MODEL;
        }
        String t = text.trim().toLowerCase(Locale.ROOT);
        return switch (t) {
            case "natural", "white", "default", "lightning" -> ITEM_MODEL;
            case "violet", "purple", "lightning_violet" -> "srpg:lightning_violet";
            case "red", "fire", "lightning_red" -> "srpg:lightning_red";
            default -> t.contains(":") ? t : "srpg:" + t;
        };
    }

    public void remove(ItemDisplay display) {
        live.remove(display);
        if (display.isValid()) {
            display.remove();
        }
    }

    /** プラグインが落ちるときに全部消す。**残すとワールドに居座る。** */
    public void removeAll() {
        for (ItemDisplay display : Set.copyOf(live)) {
            if (display.isValid()) {
                display.remove();
            }
        }
        live.clear();
        for (BukkitTask task : Set.copyOf(tasks)) {
            task.cancel();
        }
        tasks.clear();
    }

    public int liveCount() {
        return live.size();
    }
}
