package com.ae2cpi.crafting;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PseudoCraftingCardResourcesTest {
    private static final Path RESOURCES = Path.of("src/main/resources");

    private static JsonObject readJson(String relativePath) throws IOException {
        return JsonParser.parseString(Files.readString(RESOURCES.resolve(relativePath))).getAsJsonObject();
    }

    @Test
    void registersAllRequiredPatternProviderMixins() throws IOException {
        var mixins = readJson("ae2cpi.mixins.json").getAsJsonArray("mixins");
        var names = new ObjectArrayList<String>(mixins.size());
        for (var element : mixins) names.add(element.getAsString());

        assertTrue(names.contains("patternprovider.PatternProviderBlockEntityMixin"));
        assertTrue(names.contains("patternprovider.PatternProviderPartMixin"));
        assertTrue(names.contains("patternprovider.PatternProviderMenuMixin"));
        assertTrue(names.contains("patternprovider.PatternProviderLogicMixin"));
    }

    @Test
    void recipeAndModelReferenceRegisteredCardAndTexture() throws IOException {
        var recipe = readJson("data/ae2cpi/recipe/pseudo_crafting_card.json");
        assertEquals("ae2cpi:pseudo_crafting_card",
            recipe.getAsJsonObject("result").get("id").getAsString());

        var model = readJson("assets/ae2cpi/models/item/pseudo_crafting_card.json");
        assertEquals("ae2cpi:item/pseudo_crafting_card",
            model.getAsJsonObject("textures").get("layer0").getAsString());
        assertTrue(Files.size(RESOURCES.resolve("assets/ae2cpi/textures/item/pseudo_crafting_card.png")) > 0);
    }

    @Test
    void patternProviderScreenPlacesTheSynchronizedUpgradeSlot() throws IOException {
        var screen = readJson("assets/ae2/screens/pattern_provider.json");
        var upgrade = screen.getAsJsonObject("slots").getAsJsonObject("UPGRADE");

        assertTrue(upgrade.get("left").getAsInt() >= 0);
        assertTrue(upgrade.get("top").getAsInt() >= 0);
    }
}
