package net.domcraft.domspell.bind;

import net.domcraft.domspell.DomSpellPlugin;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

import java.io.File;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;

/**
 * 誰がどのキーに何を割り当てたか。
 *
 * プレイヤーごとに持ち、binds.yml に残す。**再入場しても消えない**。
 * 保存はコマンドで変わったときだけ。押すたびに書くと I/O が無駄に増える。
 */
public final class BindManager {

    private final DomSpellPlugin plugin;
    private final File file;
    /** UUID → (キー名 → 呪文 ID)。キー名は大文字で揃える。 */
    private final Map<UUID, Map<String, String>> binds = new LinkedHashMap<>();

    public BindManager(DomSpellPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "binds.yml");
        load();
    }

    /** そのプレイヤーの割り当て。無ければ**既定を 1 つ入れて返す**（何も割り当たっていないと MOD 側が空になる）。 */
    public Map<String, String> bindsOf(Player player) {
        Map<String, String> map = binds.get(player.getUniqueId());
        if (map != null && !map.isEmpty()) return map;

        String defaultKey = plugin.getConfig().getString("mod.default-key", "MOD_1")
                .toUpperCase(Locale.ROOT);
        String spell = plugin.spells().firstId();
        if (spell == null) return Map.of();
        Map<String, String> created = new LinkedHashMap<>();
        created.put(defaultKey, spell);
        binds.put(player.getUniqueId(), created);
        return created;
    }

    /** キーに割り当たっている呪文 ID。無ければ null。 */
    public String spellFor(Player player, String key) {
        return bindsOf(player).get(key.toUpperCase(Locale.ROOT));
    }

    /** 割り当てる。呪文 ID の実在は呼び出し側で確かめること。 */
    public void bind(Player player, String key, String spellId) {
        binds.computeIfAbsent(player.getUniqueId(), id -> new LinkedHashMap<>())
                .put(key.toUpperCase(Locale.ROOT), spellId.toUpperCase(Locale.ROOT));
        save();
    }

    /** 外す。外したものがあれば true。 */
    public boolean unbind(Player player, String key) {
        Map<String, String> map = binds.get(player.getUniqueId());
        if (map == null) return false;
        boolean removed = map.remove(key.toUpperCase(Locale.ROOT)) != null;
        if (removed) save();
        return removed;
    }

    // ---------------------------------------------------------------- 保存

    private void load() {
        if (!file.exists()) return;
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
        for (String uuidText : yaml.getKeys(false)) {
            try {
                UUID uuid = UUID.fromString(uuidText);
                Map<String, String> map = new LinkedHashMap<>();
                var section = yaml.getConfigurationSection(uuidText);
                if (section == null) continue;
                for (String key : section.getKeys(false)) {
                    map.put(key.toUpperCase(Locale.ROOT), section.getString(key));
                }
                binds.put(uuid, map);
            } catch (IllegalArgumentException e) {
                // UUID として読めない行は捨てる。手で編集して壊れていても起動は止めない
                plugin.getLogger().warning("binds.yml に読めない項目: " + uuidText);
            }
        }
    }

    private void save() {
        YamlConfiguration yaml = new YamlConfiguration();
        binds.forEach((uuid, map) -> map.forEach((key, spell) ->
                yaml.set(uuid + "." + key, spell)));
        try {
            if (!plugin.getDataFolder().exists() && !plugin.getDataFolder().mkdirs()) {
                plugin.getLogger().warning("データフォルダを作れませんでした");
                return;
            }
            yaml.save(file);
        } catch (IOException e) {
            plugin.getLogger().log(Level.WARNING, "binds.yml を保存できませんでした", e);
        }
    }
}
