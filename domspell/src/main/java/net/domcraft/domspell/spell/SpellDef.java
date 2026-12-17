package net.domcraft.domspell.spell;

import org.bukkit.entity.Player;

import java.util.function.BiConsumer;

/**
 * 呪文 1 つぶんの定義。
 *
 * いまは雷霆しか無いが、**MOD へ送る SYNC が「キー → 呪文 ID」の対応表**である以上、
 * 呪文を 1 つに決め打ちすると増やしたときに作り直しになる。最初から複数持てる形にした。
 *
 * id は MOD 側の表示名やアイコンの鍵になるので、**本家と同じ SPELL_ 接頭辞**にしてある。
 */
public record SpellDef(String id, String name, double cooldown, BiConsumer<Player, Boolean> cast) {

    /** 杖から撃つ。詠唱あり、持ち続けることが条件。 */
    public void castFromWand(Player player) {
        cast.accept(player, true);
    }

    /** MOD のキーから撃つ。**詠唱なしで即発動。手ぶらでよい。** */
    public void castFromMod(Player player) {
        cast.accept(player, false);
    }
}
