package app.pforge.app.codex.config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.util.Arrays;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
public class ModelCatalogParserTest {
    @Test
    public void parsesOpenAiModelsAndReasoningMetadata() throws Exception {
        ModelCatalogParser.ModelCatalog catalog = ModelCatalogParser.parse(
            "{\"data\":["
                + "{\"id\":\"gpt-5.6-sol\",\"isDefault\":true,"
                + "\"supportedReasoningEfforts\":[{\"reasoningEffort\":\"high\"},"
                + "{\"reasoningEffort\":\"ultra\"}],\"defaultReasoningEffort\":\"high\"},"
                + "{\"model\":\"fast\"}]}" );

        assertEquals(2, catalog.getModels().size());
        assertEquals("gpt-5.6-sol", catalog.getModels().get(0).getId());
        assertEquals("high", catalog.getModels().get(0).getDefaultReasoningEffort());
        assertEquals(Arrays.asList("high", "ultra"), catalog.getModels().get(0).getReasoningEfforts());
        assertEquals("gpt-5.6-sol", catalog.getDefaultModel());
    }

    @Test
    public void parsesStringArraysAndAlternativeContainerNames() throws Exception {
        ModelCatalogParser.ModelCatalog arrayCatalog = ModelCatalogParser.parse(
            "[\"alpha\",\"beta\",\"alpha\"]");
        assertEquals(2, arrayCatalog.getModels().size());

        ModelCatalogParser.ModelCatalog objectCatalog = ModelCatalogParser.parse(
            "{\"models\":[{\"name\":\"custom-model\"}]}" );
        assertEquals("custom-model", objectCatalog.getModels().get(0).getId());
        assertTrue(objectCatalog.getDefaultModel().isEmpty());
    }

    @Test
    public void serializesAStableCacheShape() throws Exception {
        ModelCatalogParser.ModelCatalog catalog = ModelCatalogParser.parse(
            "{\"default_model\":\"alpha\",\"items\":[\"alpha\"]}");
        String serialized = catalog.toJson();
        ModelCatalogParser.ModelCatalog restored = ModelCatalogParser.parse(serialized);

        assertEquals("alpha", restored.getDefaultModel());
        assertEquals("alpha", restored.getModels().get(0).getId());
    }
}
