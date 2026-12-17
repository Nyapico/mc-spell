package net.domcraft.domspell.command;

import net.domcraft.domspell.DomSpellPlugin;
import net.domcraft.domspell.bind.ModChannel;
import net.domcraft.domspell.spell.SpellDef;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** /domspell — 杖・詠唱・キー割り当て。すべて op 限定。 */
public final class SpellCommand implements CommandExecutor, TabCompleter {

    private static final String P = ChatColor.LIGHT_PURPLE + "[呪文] " + ChatColor.RESET;

    private final DomSpellPlugin plugin;

    public SpellCommand(DomSpellPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("domspell.use")) {
            sender.sendMessage(P + ChatColor.RED + "権限がありません");
            return true;
        }
        String sub = args.length == 0 ? "help" : args[0].toLowerCase(Locale.ROOT);

        switch (sub) {
            case "give" -> {
                if (!(sender instanceof Player player)) { needPlayer(sender); return true; }
                player.getInventory().addItem(plugin.createWand());
                player.sendMessage(P + "杖を渡しました。右クリック長押しで詠唱します");
            }
            case "cast" -> {
                if (!(sender instanceof Player player)) { needPlayer(sender); return true; }
                plugin.thunderbolt().beginCast(player, false);   // コマンドからは手ぶらでよい
            }
            case "testitem" -> {
                if (!(sender instanceof Player player)) { needPlayer(sender); return true; }
                // **切り分け用。** 陣や雷と同じ item_model を持つ現物を渡す。
                // これが手元で見えるなら mappings は効いていて、見えないなら
                // Bedrock 側にモデルが届いていない、と分けられる
                String model = args.length >= 2 ? args[1] : "srpg:magic_circle";
                org.bukkit.inventory.ItemStack item =
                        new org.bukkit.inventory.ItemStack(org.bukkit.Material.PAPER);
                item.setData(io.papermc.paper.datacomponent.DataComponentTypes.ITEM_MODEL,
                        net.kyori.adventure.key.Key.key(model));
                player.getInventory().addItem(item);
                player.sendMessage(P + model + " の現物を渡しました。手に持って見てください");
            }
            case "spells" -> spells(sender);
            case "binds" -> {
                if (!(sender instanceof Player player)) { needPlayer(sender); return true; }
                binds(player);
            }
            case "bind" -> {
                if (!(sender instanceof Player player)) { needPlayer(sender); return true; }
                bind(player, args);
            }
            case "unbind" -> {
                if (!(sender instanceof Player player)) { needPlayer(sender); return true; }
                unbind(player, args);
            }
            case "reload" -> {
                if (!sender.hasPermission("domspell.admin")) {
                    sender.sendMessage(P + ChatColor.RED + "権限がありません");
                    return true;
                }
                plugin.reloadConfig();
                sender.sendMessage(P + "設定を読み直しました");
            }
            default -> help(sender);
        }
        return true;
    }

    private void help(CommandSender sender) {
        sender.sendMessage(P + "使い方");
        sender.sendMessage(ChatColor.GRAY + "  /domspell give             杖を受け取る");
        sender.sendMessage(ChatColor.GRAY + "  /domspell cast             その場で詠唱する");
        sender.sendMessage(ChatColor.GRAY + "  /domspell spells           使える呪文の一覧");
        sender.sendMessage(ChatColor.GRAY + "  /domspell binds            いまの割り当て");
        sender.sendMessage(ChatColor.GRAY + "  /domspell bind <キー> <呪文>  MOD のキーに割り当てる");
        sender.sendMessage(ChatColor.GRAY + "  /domspell unbind <キー>    割り当てを外す");
        sender.sendMessage(ChatColor.GRAY + "  /domspell testitem [モデル]  見え方の切り分け用の現物");
        sender.sendMessage(ChatColor.DARK_GRAY + "  キーは MOD_1 〜 MOD_12。杖の右クリック長押しでも撃てます");
    }

    private void spells(CommandSender sender) {
        sender.sendMessage(P + "使える呪文");
        for (SpellDef spell : plugin.spells().all()) {
            sender.sendMessage("  " + ChatColor.WHITE + spell.id()
                    + ChatColor.GRAY + "  " + spell.name()
                    + ChatColor.DARK_GRAY + "（再使用 " + (long) spell.cooldown() + " 秒）");
        }
    }

    private void binds(Player player) {
        Map<String, String> table = plugin.binds().bindsOf(player);
        if (table.isEmpty()) {
            player.sendMessage(P + "割り当てはありません");
            return;
        }
        player.sendMessage(P + "いまの割り当て");
        table.forEach((key, spellId) -> {
            SpellDef spell = plugin.spells().get(spellId);
            player.sendMessage("  " + ChatColor.AQUA + key + ChatColor.GRAY + " → "
                    + ChatColor.WHITE + (spell == null ? spellId + "（不明）" : spell.name()));
        });
        player.sendMessage(ChatColor.DARK_GRAY + "  MOD のキー設定画面で同じ番号に割り当ててください");
    }

    private void bind(Player player, String[] args) {
        if (args.length < 3) {
            player.sendMessage(P + "使い方: /domspell bind <MOD_1〜MOD_12> <呪文ID>");
            player.sendMessage(ChatColor.GRAY + "  例: /domspell bind MOD_1 SPELL_THUNDERBOLT");
            return;
        }
        String key = args[1].toUpperCase(Locale.ROOT);
        String spellId = args[2].toUpperCase(Locale.ROOT);

        if (!ModChannel.isModKey(key)) {
            player.sendMessage(P + ChatColor.RED + key + " は使えません");
            player.sendMessage(ChatColor.GRAY + "  MOD_1 〜 MOD_12 のいずれかを指定してください。"
                    + "F や数字キーは通常操作と重なるため受け付けません");
            return;
        }
        SpellDef spell = plugin.spells().get(spellId);
        if (spell == null) {
            player.sendMessage(P + ChatColor.RED + spellId + " という呪文はありません");
            player.sendMessage(ChatColor.GRAY + "  /domspell spells で一覧が見られます");
            return;
        }
        plugin.binds().bind(player, key, spellId);
        // 割り当てを変えたら MOD にも伝える。伝えないと MOD 側の表示が古いまま
        if (plugin.modChannel() != null) plugin.modChannel().sync(player);
        player.sendMessage(P + ChatColor.AQUA + key + ChatColor.RESET + " に "
                + ChatColor.WHITE + spell.name() + ChatColor.RESET + " を割り当てました");
    }

    private void unbind(Player player, String[] args) {
        if (args.length < 2) {
            player.sendMessage(P + "使い方: /domspell unbind <MOD_1〜MOD_12>");
            return;
        }
        String key = args[1].toUpperCase(Locale.ROOT);
        if (plugin.binds().unbind(player, key)) {
            if (plugin.modChannel() != null) plugin.modChannel().sync(player);
            player.sendMessage(P + ChatColor.AQUA + key + ChatColor.RESET + " の割り当てを外しました");
        } else {
            player.sendMessage(P + key + " には何も割り当たっていません");
        }
    }

    private void needPlayer(CommandSender sender) {
        sender.sendMessage(P + "ゲーム内で実行してください");
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> out = new ArrayList<>();
        if (args.length == 1) {
            for (String s : new String[]{"give", "cast", "spells", "binds", "bind", "unbind", "testitem", "reload"}) {
                if (s.startsWith(args[0].toLowerCase(Locale.ROOT))) out.add(s);
            }
        } else if (args.length == 2
                && (args[0].equalsIgnoreCase("bind") || args[0].equalsIgnoreCase("unbind"))) {
            for (int i = 1; i <= ModChannel.MOD_KEYS; i++) {
                String key = "MOD_" + i;
                if (key.startsWith(args[1].toUpperCase(Locale.ROOT))) out.add(key);
            }
        } else if (args.length == 3 && args[0].equalsIgnoreCase("bind")) {
            for (SpellDef spell : plugin.spells().all()) {
                if (spell.id().startsWith(args[2].toUpperCase(Locale.ROOT))) out.add(spell.id());
            }
        }
        return out;
    }
}
