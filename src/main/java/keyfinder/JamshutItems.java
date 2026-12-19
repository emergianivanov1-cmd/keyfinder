package keyfinder;

import net.minecraft.client.MinecraftClient;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.Registries;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.util.Identifier;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class JamshutItems {
    static final Map<String, String> RU = new HashMap<>();
    static final Map<String, String> BLOCK_ID = new HashMap<>();
    static final Map<Item, Item> CRAFT_FALLBACK = new HashMap<>();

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
        a("Дубовая дверь", "oak_door");

        b("coal", "coal_ore");
        b("iron_ingot", "iron_ore");
        b("raw_iron", "iron_ore");
        b("gold_ingot", "gold_ore");
        b("raw_gold", "gold_ore");
        b("diamond", "diamond_ore");
        b("emerald", "emerald_ore");
        b("redstone", "redstone_ore");
        b("lapis_lazuli", "lapis_ore");

        CRAFT_FALLBACK.put(Items.OAK_DOOR, Items.OAK_PLANKS);
        CRAFT_FALLBACK.put(Items.SPRUCE_DOOR, Items.SPRUCE_PLANKS);
        CRAFT_FALLBACK.put(Items.BIRCH_DOOR, Items.BIRCH_PLANKS);
        CRAFT_FALLBACK.put(Items.JUNGLE_DOOR, Items.JUNGLE_PLANKS);
        CRAFT_FALLBACK.put(Items.ACACIA_DOOR, Items.ACACIA_PLANKS);
        CRAFT_FALLBACK.put(Items.DARK_OAK_DOOR, Items.DARK_OAK_PLANKS);
        CRAFT_FALLBACK.put(Items.MANGROVE_DOOR, Items.MANGROVE_PLANKS);
        CRAFT_FALLBACK.put(Items.CHERRY_DOOR, Items.CHERRY_PLANKS);
        CRAFT_FALLBACK.put(Items.OAK_PLANKS, Items.OAK_LOG);
        CRAFT_FALLBACK.put(Items.SPRUCE_PLANKS, Items.SPRUCE_LOG);
        CRAFT_FALLBACK.put(Items.BIRCH_PLANKS, Items.BIRCH_LOG);
        CRAFT_FALLBACK.put(Items.JUNGLE_PLANKS, Items.JUNGLE_LOG);
        CRAFT_FALLBACK.put(Items.ACACIA_PLANKS, Items.ACACIA_LOG);
        CRAFT_FALLBACK.put(Items.DARK_OAK_PLANKS, Items.DARK_OAK_LOG);
        CRAFT_FALLBACK.put(Items.MANGROVE_PLANKS, Items.MANGROVE_LOG);
        CRAFT_FALLBACK.put(Items.CHERRY_PLANKS, Items.CHERRY_LOG);
        CRAFT_FALLBACK.put(Items.STICK, Items.OAK_PLANKS);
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

    static List<Item> ingredientsFor(MinecraftClient m, Item result) {
        List<Item> out = new ArrayList<>();
        if (result == null) return out;

        Item fb = CRAFT_FALLBACK.get(result);
        if (fb != null) {
            out.add(fb);
            return out;
        }

        ItemStack st = new ItemStack(result);
        if (st.isIn(ItemTags.PLANKS)) {
            out.add(Items.OAK_LOG);
            return out;
        }
        if (st.isIn(ItemTags.DOORS) || st.isIn(ItemTags.TRAPDOORS) || st.isIn(ItemTags.FENCES)) {
            out.add(Items.OAK_PLANKS);
            return out;
        }
        return out;
    }
}
