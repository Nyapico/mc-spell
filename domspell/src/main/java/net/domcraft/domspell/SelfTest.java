package net.domcraft.domspell;

import net.domcraft.domspell.vfx.LightningBolts;
import org.bukkit.util.Vector;

import java.util.List;
import java.util.Random;

/**
 * サーバーを立てずに確かめられる範囲の自己検証。
 *
 *   java -cp dist/domspell-1.0.0.jar:<paper-api> net.domcraft.domspell.SelfTest
 *
 * 見ているのは稲妻の形を作るところだけ。描画・ダメージ・MOD 連携は
 * Bukkit が動いていないと確かめられないので、実機確認は省けない。
 */
public final class SelfTest {

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) {
        // 本家の既定値をそのまま使う
        LightningBolts.Options opts = LightningBolts.Options.defaults();
        Random random = new Random(12345);

        List<Vector> path = LightningBolts.mainPath(new Vector(0, 64, 0), opts, random);
        // levels=5 の subdivide は 2 点 → 2^5+1 = 33 点になる
        check("骨格の点数が levels どおり", path.size(), 33);
        check("終点が着弾点", path.get(path.size() - 1).equals(new Vector(0, 64, 0)), true);
        check("始点が上空", path.get(0).getY() > 64 + 20, true);

        double spread = Math.hypot(path.get(0).getX(), path.get(0).getZ());
        check("始点の水平ずれが spread 以内", spread <= 6.0 + 1.0E-9, true);

        List<LightningBolts.Segment> segs = LightningBolts.build(new Vector(0, 64, 0), opts, random);
        check("線分が幹より多い（枝がある）", segs.size() > 32, true);
        check("長さゼロの線分が無い",
                segs.stream().noneMatch(s -> s.a().distanceSquared(s.b()) < 1.0E-8), true);

        Vector dir = new Vector(0, 1, 0);

        // MOD のキー判定。本家は MOD_1 … MOD_12 だけを通す
        check("MOD_1 は通す", net.domcraft.domspell.bind.ModChannel.isModKey("MOD_1"), true);
        check("MOD_12 は通す", net.domcraft.domspell.bind.ModChannel.isModKey("MOD_12"), true);
        check("小文字でも通す", net.domcraft.domspell.bind.ModChannel.isModKey("mod_3"), true);
        check("MOD_13 は通さない", net.domcraft.domspell.bind.ModChannel.isModKey("MOD_13"), false);
        check("MOD_0 は通さない", net.domcraft.domspell.bind.ModChannel.isModKey("MOD_0"), false);
        check("F は通さない（通常操作と重なる）", net.domcraft.domspell.bind.ModChannel.isModKey("F"), false);
        check("SLOT_1 は通さない", net.domcraft.domspell.bind.ModChannel.isModKey("SLOT_1"), false);
        check("数字でない後半は通さない", net.domcraft.domspell.bind.ModChannel.isModKey("MOD_X"), false);

        System.out.println();
        System.out.println("成功 " + passed + " / 失敗 " + failed);
        if (failed > 0) System.exit(1);
    }

    private static void check(String name, Object actual, Object expected) {
        if (expected.equals(actual)) {
            passed++;
            System.out.println("  OK   " + name);
        } else {
            failed++;
            System.out.println("  NG   " + name + "  期待=" + expected + " 実際=" + actual);
        }
    }
}
