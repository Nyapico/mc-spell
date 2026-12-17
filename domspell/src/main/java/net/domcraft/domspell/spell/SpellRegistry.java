package net.domcraft.domspell.spell;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** 使える呪文の一覧。登録順に出す。 */
public final class SpellRegistry {

    private final Map<String, SpellDef> spells = new LinkedHashMap<>();

    public void register(SpellDef spell) {
        spells.put(spell.id().toUpperCase(Locale.ROOT), spell);
    }

    public SpellDef get(String id) {
        return id == null ? null : spells.get(id.toUpperCase(Locale.ROOT));
    }

    public boolean has(String id) {
        return get(id) != null;
    }

    public Collection<SpellDef> all() {
        return spells.values();
    }

    /** 既定のバインド先。呪文が 1 つのときはそれを返す。 */
    public String firstId() {
        return spells.isEmpty() ? null : spells.keySet().iterator().next();
    }
}
