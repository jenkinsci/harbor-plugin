package io.jenkins.plugins.harbor.service;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Test-only validator for the subset of JSON Schema draft-04 used by the official OASIS SARIF
 * 2.1.0 schema ({@code sarif-schema-2.1.0.json}) vendored under test resources. Supports
 * {@code $ref}, {@code type}, {@code enum}, {@code anyOf}, {@code oneOf}, {@code properties},
 * {@code required}, {@code additionalProperties}, {@code items}, {@code minItems},
 * {@code uniqueItems}, {@code minimum}, {@code maximum}, and {@code pattern}.
 */
final class SarifSchemaValidator {
    private SarifSchemaValidator() {}

    static void validate(JsonNode schema, JsonNode instance) {
        List<String> errors = new ArrayList<>();
        validate(schema, schema, instance, "$", errors);
        if (!errors.isEmpty()) {
            throw new AssertionError("SARIF schema validation failed:\n - " + String.join("\n - ", errors));
        }
    }

    private static void validate(JsonNode root, JsonNode schema, JsonNode instance, String path, List<String> errors) {
        if (schema == null || !schema.isObject()) {
            return;
        }
        JsonNode ref = schema.get("$ref");
        if (ref != null && ref.isTextual()) {
            JsonNode target = resolveRef(root, ref.asText());
            if (target == null) {
                errors.add(path + ": unresolved $ref " + ref.asText());
                return;
            }
            validate(root, target, instance, path, errors);
            return;
        }

        JsonNode type = schema.get("type");
        if (type != null && !matchesType(type, instance)) {
            errors.add(path + ": expected type " + type + " but was " + nodeType(instance));
            return;
        }

        JsonNode enumNode = schema.get("enum");
        if (enumNode != null && enumNode.isArray()) {
            boolean matched = false;
            for (JsonNode candidate : enumNode) {
                if (candidate.equals(instance)) {
                    matched = true;
                    break;
                }
            }
            if (!matched) {
                errors.add(path + ": value not in enum " + enumNode);
            }
        }

        JsonNode anyOf = schema.get("anyOf");
        if (anyOf != null && anyOf.isArray()) {
            boolean matched = false;
            for (JsonNode option : anyOf) {
                List<String> optionErrors = new ArrayList<>();
                validate(root, option, instance, path, optionErrors);
                if (optionErrors.isEmpty()) {
                    matched = true;
                    break;
                }
            }
            if (!matched) {
                errors.add(path + ": value did not match anyOf");
            }
        }

        JsonNode oneOf = schema.get("oneOf");
        if (oneOf != null && oneOf.isArray()) {
            int matches = 0;
            for (JsonNode option : oneOf) {
                List<String> optionErrors = new ArrayList<>();
                validate(root, option, instance, path, optionErrors);
                if (optionErrors.isEmpty()) {
                    matches++;
                }
            }
            if (matches != 1) {
                errors.add(path + ": value matched " + matches + " oneOf branches");
            }
        }

        if (instance.isObject()) {
            JsonNode required = schema.get("required");
            if (required != null && required.isArray()) {
                for (JsonNode name : required) {
                    if (!instance.has(name.asText())) {
                        errors.add(path + ": missing required property '" + name.asText() + "'");
                    }
                }
            }
            JsonNode properties = schema.get("properties");
            if (properties != null && properties.isObject()) {
                Iterator<Map.Entry<String, JsonNode>> fields = properties.fields();
                while (fields.hasNext()) {
                    Map.Entry<String, JsonNode> field = fields.next();
                    JsonNode value = instance.get(field.getKey());
                    if (value != null) {
                        validate(root, field.getValue(), value, path + "." + field.getKey(), errors);
                    }
                }
            }
            JsonNode additional = schema.get("additionalProperties");
            if (additional != null) {
                Set<String> defined = new HashSet<>();
                if (properties != null && properties.isObject()) {
                    properties.fieldNames().forEachRemaining(defined::add);
                }
                Iterator<String> names = instance.fieldNames();
                while (names.hasNext()) {
                    String name = names.next();
                    if (defined.contains(name)) {
                        continue;
                    }
                    if (additional.isBoolean() && !additional.asBoolean()) {
                        errors.add(path + ": additional property '" + name + "' is not allowed");
                    } else if (additional.isObject()) {
                        validate(root, additional, instance.get(name), path + "." + name, errors);
                    }
                }
            }
        }

        if (instance.isArray()) {
            JsonNode minItems = schema.get("minItems");
            if (minItems != null && instance.size() < minItems.asInt()) {
                errors.add(path + ": expected at least " + minItems.asInt() + " items");
            }
            JsonNode uniqueItems = schema.get("uniqueItems");
            if (uniqueItems != null && uniqueItems.asBoolean()) {
                Set<JsonNode> seen = new HashSet<>();
                for (JsonNode item : instance) {
                    if (!seen.add(item)) {
                        errors.add(path + ": array items are not unique");
                        break;
                    }
                }
            }
            JsonNode items = schema.get("items");
            if (items != null) {
                if (items.isObject()) {
                    for (int i = 0; i < instance.size(); i++) {
                        validate(root, items, instance.get(i), path + "[" + i + "]", errors);
                    }
                } else if (items.isArray()) {
                    for (int i = 0; i < Math.min(items.size(), instance.size()); i++) {
                        validate(root, items.get(i), instance.get(i), path + "[" + i + "]", errors);
                    }
                }
            }
        }

        if (instance.isNumber()) {
            JsonNode minimum = schema.get("minimum");
            if (minimum != null && instance.asDouble() < minimum.asDouble()) {
                errors.add(path + ": below minimum " + minimum);
            }
            JsonNode maximum = schema.get("maximum");
            if (maximum != null && instance.asDouble() > maximum.asDouble()) {
                errors.add(path + ": above maximum " + maximum);
            }
        }

        if (instance.isTextual()) {
            JsonNode pattern = schema.get("pattern");
            if (pattern != null && pattern.isTextual()) {
                if (!Pattern.compile(pattern.asText())
                        .matcher(instance.asText())
                        .find()) {
                    errors.add(path + ": value does not match pattern " + pattern.asText());
                }
            }
        }
    }

    private static JsonNode resolveRef(JsonNode root, String ref) {
        if (!ref.startsWith("#/")) {
            return null;
        }
        JsonNode current = root;
        for (String part : ref.substring(2).split("/")) {
            String key = part.replace("~1", "/").replace("~0", "~");
            current = current == null ? null : current.get(key);
        }
        return current;
    }

    private static boolean matchesType(JsonNode type, JsonNode instance) {
        if (type.isTextual()) {
            return matchesTypeName(type.asText(), instance);
        }
        if (type.isArray()) {
            for (JsonNode option : type) {
                if (matchesTypeName(option.asText(), instance)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean matchesTypeName(String type, JsonNode instance) {
        switch (type) {
            case "object":
                return instance.isObject();
            case "array":
                return instance.isArray();
            case "string":
                return instance.isTextual();
            case "integer":
                return instance.isIntegralNumber();
            case "number":
                return instance.isNumber();
            case "boolean":
                return instance.isBoolean();
            case "null":
                return instance.isNull();
            default:
                return false;
        }
    }

    private static String nodeType(JsonNode instance) {
        return instance == null ? "missing" : instance.getNodeType().name().toLowerCase();
    }
}
