package keyfinder;

import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;

import java.util.HashMap;
import java.util.Map;

public class JamshutItems {
    static final Map<String, String> RU = new HashMap<>();
    static final Map<String, String> BLOCK_ID = new HashMap<>();

    static String norm(String s) { return s.trim().toLowerCase().replace('ё', 'е'); }

    static void a(String ru, String id) { RU.put(norm(ru), id); }
    static void b(String itemId, String blockId) { BLOCK_ID.put(itemId, blockId); }

    static {
        a("Дубовое бревно", "oak_log");
        a("Берёзовое бревно", "birch_log");
        a("Еловое бревно", "spruce_log");
        a("Тропическое бревно", "jungle_log");
        a("Акациевое бревно", "acacia_log");
        a("Бревно тёмного дуба", "dark_oak_log");
        a("Мангровое бревно", "mangrove_log");
        a("Вишнёвое бревно", "cherry_log");
        a("Дубовые доски", "oak_planks");
        a("Берёзовые доски", "birch_planks");
        a("Еловые доски", "spruce_planks");
        a("Булыжник", "cobblestone");
        a("Камень", "stone");
        a("Земля", "dirt");
        a("Песок", "sand");
        a("Гравий", "gravel");
        a("Уголь", "coal");
        a("Угольная руда", "coal_ore");
        a("Железо", "iron_ingot");
        a("Железная руда", "iron_ore");
        a("Золото", "gold_ingot");
        a("Золотая руда", "gold_ore");
        a("Алмаз", "diamond");
        a("Алмазная руда", "diamond_ore");
        a("Изумруд", "emerald");
        a("Изумрудная руда", "emerald_ore");
        a("Красная пыль", "redstone");
        a("Редстоун", "redstone");
        a("Лазурит", "lapis_lazuli");

        b("coal", "coal_ore");
        b("iron_ingot", "iron_ore");
        b("raw_iron", "iron_ore");
        b("gold_ingot", "gold_ore");
        b("raw_gold", "gold_ore");
        b("diamond", "diamond_ore");
        b("emerald", "emerald_ore");
        b("redstone", "redstone_ore");
        b("lapis_lazuli", "lapis_ore");
    }

    static Item find(String name) {
        String id = RU.get(norm(name));
        if (id != null) {
            Identifier i = Identifier.of("minecraft", id);
            if (Registries.ITEM.containsId(i)) return Registries.ITEM.get(i);
        }
        for (Item it : Registries.ITEM)
            if (new ItemStack(it).getName().getString().equalsIgnoreCase(name.trim())) return it;
        return null;
    }

    static String blockIdFor(Item item) {
        if (item == null) return "stone";
        String id = Registries.ITEM.getId(item).getPath();
        return BLOCK_ID.getOrDefault(id, id);
    }
}
