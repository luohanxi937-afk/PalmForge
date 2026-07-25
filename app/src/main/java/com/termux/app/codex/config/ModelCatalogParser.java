package app.pforge.app.codex.config;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class ModelCatalogParser {
    private static final int MAX_MODELS = 256;
    private static final int MAX_MODEL_ID_LENGTH = 256;

    private ModelCatalogParser() {
    }

    public static final class ModelDescriptor {
        private final String id;
        private final List<String> reasoningEfforts;
        private final String defaultReasoningEffort;
        private final boolean defaultModel;

        private ModelDescriptor(
            String id,
            List<String> reasoningEfforts,
            String defaultReasoningEffort,
            boolean defaultModel
        ) {
            this.id = id;
            this.reasoningEfforts = Collections.unmodifiableList(new ArrayList<>(reasoningEfforts));
            this.defaultReasoningEffort = defaultReasoningEffort;
            this.defaultModel = defaultModel;
        }

        public String getId() {
            return id;
        }

        public List<String> getReasoningEfforts() {
            return reasoningEfforts;
        }

        public String getDefaultReasoningEffort() {
            return defaultReasoningEffort;
        }

        public boolean isDefaultModel() {
            return defaultModel;
        }

        private JSONObject toJson() throws JSONException {
            JSONObject value = new JSONObject();
            value.put("id", id);
            if (!reasoningEfforts.isEmpty()) {
                JSONArray efforts = new JSONArray();
                for (String effort : reasoningEfforts) {
                    JSONObject option = new JSONObject();
                    option.put("reasoningEffort", effort);
                    efforts.put(option);
                }
                value.put("supportedReasoningEfforts", efforts);
            }
            if (defaultReasoningEffort != null && !defaultReasoningEffort.isEmpty()) {
                value.put("defaultReasoningEffort", defaultReasoningEffort);
            }
            if (defaultModel) value.put("isDefault", true);
            return value;
        }
    }

    public static final class ModelCatalog {
        private final List<ModelDescriptor> models;
        private final String defaultModel;

        private ModelCatalog(List<ModelDescriptor> models, String defaultModel) {
            this.models = Collections.unmodifiableList(new ArrayList<>(models));
            this.defaultModel = defaultModel == null ? "" : defaultModel;
        }

        public List<ModelDescriptor> getModels() {
            return models;
        }

        public String getDefaultModel() {
            return defaultModel;
        }

        public String toJson() throws JSONException {
            JSONObject root = new JSONObject();
            JSONArray data = new JSONArray();
            for (ModelDescriptor model : models) data.put(model.toJson());
            root.put("data", data);
            if (!defaultModel.isEmpty()) root.put("defaultModel", defaultModel);
            return root.toString();
        }
    }

    private static final class Builder {
        private final String id;
        private final List<String> reasoningEfforts = new ArrayList<>();
        private String defaultReasoningEffort = "";
        private boolean defaultModel;

        Builder(String id) {
            this.id = id;
        }

        void merge(List<String> efforts, String defaultEffort, boolean isDefault) {
            for (String effort : efforts) if (!reasoningEfforts.contains(effort)) reasoningEfforts.add(effort);
            if (defaultReasoningEffort.isEmpty()) defaultReasoningEffort = defaultEffort;
            defaultModel |= isDefault;
        }

        ModelDescriptor build() {
            return new ModelDescriptor(id, reasoningEfforts, defaultReasoningEffort, defaultModel);
        }
    }

    public static ModelCatalog parse(String payload) throws JSONException {
        if (payload == null || payload.trim().isEmpty()) throw new JSONException("Model list is empty");
        String trimmed = payload.trim();
        Object value;
        if (trimmed.startsWith("{")) value = new JSONObject(trimmed);
        else if (trimmed.startsWith("[")) value = new JSONArray(trimmed);
        else value = trimmed;
        String defaultModel = "";
        Map<String, Builder> builders = new LinkedHashMap<>();
        if (value instanceof JSONObject) {
            JSONObject root = (JSONObject) value;
            defaultModel = firstString(root, "defaultModel", "default_model", "default");
            collectFromObject(root, builders, defaultModel);
        } else if (value instanceof JSONArray) {
            collectFromArray((JSONArray) value, builders, "");
        } else {
            addModel(builders, value instanceof String ? (String) value : "", null, false, "");
        }
        List<ModelDescriptor> models = new ArrayList<>();
        for (Builder builder : builders.values()) models.add(builder.build());
        if (defaultModel.isEmpty()) {
            for (ModelDescriptor model : models) {
                if (model.isDefaultModel()) {
                    defaultModel = model.getId();
                    break;
                }
            }
        }
        return new ModelCatalog(models, defaultModel);
    }

    private static void collectFromObject(
        JSONObject object,
        Map<String, Builder> builders,
        String defaultModel
    ) throws JSONException {
        if (object.optBoolean("hidden", false)) return;
        JSONArray models = firstArray(object, "data", "models", "items", "modelList", "model_list");
        if (models != null) {
            collectFromArray(models, builders, defaultModel);
            return;
        }
        for (String key : new String[]{"data", "models", "items", "modelList", "model_list"}) {
            Object nested = object.opt(key);
            if (nested instanceof JSONObject) collectFromObject((JSONObject) nested, builders, defaultModel);
        }
        String id = firstString(object, "id", "model", "modelId", "model_id", "name", "slug");
        if (!id.isEmpty()) {
            List<String> efforts = reasoningEfforts(object);
            String defaultEffort = firstString(
                object, "defaultReasoningEffort", "default_reasoning_effort");
            boolean isDefault = object.optBoolean("isDefault", false)
                || object.optBoolean("default", false)
                || id.equals(defaultModel);
            addModel(builders, id, efforts, isDefault, defaultEffort);
        }
    }

    private static void collectFromArray(
        JSONArray array,
        Map<String, Builder> builders,
        String defaultModel
    ) throws JSONException {
        for (int index = 0; index < array.length() && builders.size() < MAX_MODELS; index++) {
            Object item = array.opt(index);
            if (item instanceof JSONObject) {
                JSONObject object = (JSONObject) item;
                if (object.optBoolean("hidden", false)) continue;
                String id = firstString(object, "id", "model", "modelId", "model_id", "name", "slug");
                if (!id.isEmpty()) {
                    List<String> efforts = reasoningEfforts(object);
                    String defaultEffort = firstString(
                        object, "defaultReasoningEffort", "default_reasoning_effort");
                    boolean isDefault = object.optBoolean("isDefault", false)
                        || object.optBoolean("default", false)
                        || id.equals(defaultModel);
                    addModel(builders, id, efforts, isDefault, defaultEffort);
                } else {
                    collectFromObject(object, builders, defaultModel);
                }
            } else if (item instanceof String) {
                addModel(builders, (String) item, null, false, "");
            }
        }
    }

    private static List<String> reasoningEfforts(JSONObject object) {
        List<String> values = new ArrayList<>();
        for (String key : new String[]{
            "supportedReasoningEfforts", "supported_reasoning_efforts", "reasoningEfforts",
            "reasoning_efforts"
        }) {
            Object raw = object.opt(key);
            if (!(raw instanceof JSONArray)) continue;
            JSONArray array = (JSONArray) raw;
            for (int index = 0; index < array.length(); index++) {
                Object item = array.opt(index);
                String value;
                if (item instanceof JSONObject) {
                    value = firstString((JSONObject) item, "reasoningEffort", "reasoning_effort", "effort", "id", "name");
                } else {
                    value = item instanceof String ? (String) item : "";
                }
                value = value.trim();
                if (!value.isEmpty() && !values.contains(value)) values.add(value);
            }
        }
        return values;
    }

    private static JSONArray firstArray(JSONObject object, String... keys) {
        for (String key : keys) {
            Object value = object.opt(key);
            if (value instanceof JSONArray) return (JSONArray) value;
        }
        return null;
    }

    private static String firstString(JSONObject object, String... keys) {
        for (String key : keys) {
            String value = object.optString(key, "");
            if (value != null && !value.trim().isEmpty()) return value.trim();
        }
        return "";
    }

    private static void addModel(
        Map<String, Builder> builders,
        String rawId,
        List<String> efforts,
        boolean defaultModel,
        String defaultEffort
    ) {
        String id = rawId == null ? "" : rawId.trim();
        if (id.isEmpty() || id.length() > MAX_MODEL_ID_LENGTH) return;
        Builder builder = builders.get(id);
        if (builder == null) {
            if (builders.size() >= MAX_MODELS) return;
            builder = new Builder(id);
            builders.put(id, builder);
        }
        builder.merge(
            efforts == null ? Collections.<String>emptyList() : efforts,
            defaultEffort == null ? "" : defaultEffort.trim(),
            defaultModel);
    }
}
