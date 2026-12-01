package id.adiputera.demo.cms.generator;

import freemarker.template.Configuration;
import freemarker.template.Template;
import org.yaml.snakeyaml.Yaml;

import java.io.File;
import java.io.InputStream;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Compile-time YAML-driven code generator for Headless CMS entities, enums, and DTOs.
 * Merges *-items.yaml and *-dtos.yaml definitions across classpath dependencies and local
 * resources, automatically resolving Java, JPA, Validation, Lombok, Jackson, and CMS imports
 * without manual import declarations in YAML.
 */
public class Generator {

    private static final String DEFAULT_ENTITY_PACKAGE = "id.adiputera.demo.cms.entity";
    private static final String DEFAULT_DTO_PACKAGE = "id.adiputera.demo.cms.dto";
    private static final String ANNOTATION_PACKAGE = "id.adiputera.demo.cms.annotation";
    private static final String CONVERTER_PACKAGE = "id.adiputera.demo.cms.converter";

    private static final Set<String> VALID_FIELD_TYPES = Set.of(
            "STRING", "TEXT", "NUMBER", "BOOLEAN", "DATE", "DATETIME",
            "ARRAY_STRING", "REFERENCE", "IMAGE", "FILE", "ENUM"
    );
    private static final Set<String> VALID_CARDINALITIES = Set.of("SINGLE", "MULTIPLE");
    private static final Set<String> VALID_RELATION_TYPES = Set.of("OneToMany", "ManyToOne", "ManyToMany", "OneToOne");
    private static final Set<String> VALID_FETCH_TYPES = Set.of("LAZY", "EAGER");
    private static final Set<String> KNOWN_BASE_ENTITIES = Set.of("ItemModel", "CatalogAwareModel");

    private static final Map<String, String> BUILTIN_TYPE_IMPORTS = Map.ofEntries(
            Map.entry("BigDecimal", "java.math.BigDecimal"),
            Map.entry("BigInteger", "java.math.BigInteger"),
            Map.entry("LocalDateTime", "java.time.LocalDateTime"),
            Map.entry("LocalDate", "java.time.LocalDate"),
            Map.entry("LocalTime", "java.time.LocalTime"),
            Map.entry("OffsetDateTime", "java.time.OffsetDateTime"),
            Map.entry("ZonedDateTime", "java.time.ZonedDateTime"),
            Map.entry("Instant", "java.time.Instant"),
            Map.entry("UUID", "java.util.UUID"),
            Map.entry("List", "java.util.List"),
            Map.entry("Set", "java.util.Set"),
            Map.entry("Map", "java.util.Map"),
            Map.entry("ArrayList", "java.util.ArrayList"),
            Map.entry("HashSet", "java.util.HashSet"),
            Map.entry("HashMap", "java.util.HashMap"),
            Map.entry("ItemModel", DEFAULT_ENTITY_PACKAGE + ".ItemModel"),
            Map.entry("CatalogAwareModel", DEFAULT_ENTITY_PACKAGE + ".CatalogAwareModel"),
            Map.entry("ItemSearchResultDTO", DEFAULT_DTO_PACKAGE + ".ItemSearchResultDTO")
    );

    private static final Pattern GENERIC_TOKEN_PATTERN = Pattern.compile("\\b([A-Z][A-Za-z0-9_]*)\\b");
    private static final Pattern FQDN_PATTERN = Pattern.compile("^[a-z_][a-z0-9_]*(?:\\.[a-z_][a-z0-9_]*)*\\.[A-Z][A-Za-z0-9_]*$");

    public static void main(String[] args) throws Exception {
        String outputDir = null;
        String resourcesDir = null;
        String classpath = null;
        List<String> explicitYamls = new ArrayList<>();

        for (String arg : args) {
            if (arg.startsWith("--output=")) {
                outputDir = arg.substring("--output=".length());
            } else if (arg.startsWith("--resources=")) {
                resourcesDir = arg.substring("--resources=".length());
            } else if (arg.startsWith("--classpath=")) {
                classpath = arg.substring("--classpath=".length());
            } else {
                explicitYamls.add(arg);
            }
        }

        if (outputDir == null) {
            if (explicitYamls.size() < 2) {
                System.err.println("Usage: Generator --output=<dir> [--resources=<dir>] [--classpath=<cp>] | Generator <output-dir> <yaml1> ...");
                System.exit(1);
            }
            outputDir = explicitYamls.remove(0);
        }

        List<Path> cpPaths = new ArrayList<>();
        if (classpath != null && !classpath.isBlank()) {
            for (String entry : classpath.split(Pattern.quote(File.pathSeparator))) {
                if (!entry.isBlank()) {
                    cpPaths.add(Paths.get(entry));
                }
            }
        }

        Path resPath = (resourcesDir != null && !resourcesDir.isBlank()) ? Paths.get(resourcesDir) : null;
        if (!explicitYamls.isEmpty()) {
            List<YamlSource> sources = new ArrayList<>();
            collectClasspathYamls(cpPaths, sources);
            if (resPath != null) {
                collectDirectoryYamls(resPath, sources);
            }
            for (String path : explicitYamls) {
                Path p = Paths.get(path);
                if (Files.exists(p)) {
                    sources.add(new YamlSource(p.toString(), Files.readString(p, StandardCharsets.UTF_8)));
                }
            }
            generateFromSources(Paths.get(outputDir), sources);
        } else {
            generate(Paths.get(outputDir), cpPaths, resPath);
        }
    }

    /**
     * In-process entry point used by Maven plugin and tests.
     */
    public static void generate(Path outputDir, List<Path> classpathEntries, Path resourcesDir) throws Exception {
        List<YamlSource> sources = new ArrayList<>();
        if (classpathEntries != null && !classpathEntries.isEmpty()) {
            collectClasspathYamls(classpathEntries, sources);
        }
        if (resourcesDir != null) {
            collectDirectoryYamls(resourcesDir, sources);
        }
        generateFromSources(outputDir, sources);
    }

    /**
     * Generates Java source files from a list of YAML file paths.
     */
    public static void generate(String outputDir, List<String> yamlPaths) throws Exception {
        List<YamlSource> sources = new ArrayList<>();
        for (String path : yamlPaths) {
            sources.add(new YamlSource(path, Files.readString(Paths.get(path), StandardCharsets.UTF_8)));
        }
        generateFromSources(Paths.get(outputDir), sources);
    }

    @SuppressWarnings("unchecked")
    private static void generateFromSources(Path outputDir, List<YamlSource> sources) throws Exception {
        System.out.println("Generating models into: " + outputDir + " from " + sources.size() + " YAML source(s)");

        Yaml yaml = new Yaml();
        Set<String> globalModelImports = new LinkedHashSet<>();
        Set<String> globalDtoImports = new LinkedHashSet<>();
        String defaultEntityExtends = "ItemModel";
        Map<String, Map<String, Object>> mergedEnums = new LinkedHashMap<>();
        Map<String, Map<String, Object>> mergedModels = new LinkedHashMap<>();
        Map<String, Map<String, Object>> mergedDtos = new LinkedHashMap<>();

        for (YamlSource source : sources) {
            System.out.println("Parsing YAML: " + source.label());
            Map<String, Object> data = yaml.load(source.content());
            if (data == null) {
                continue;
            }
            Map<String, Object> defaults = asMap(data.get("defaults"));
            if (defaults != null && defaults.containsKey("entityExtends")) {
                Object extVal = defaults.get("entityExtends");
                defaultEntityExtends = (extVal == null || Boolean.FALSE.equals(extVal)) ? null : String.valueOf(extVal);
            }
            if (data.get("imports") instanceof List<?> rawImports) {
                boolean isDtoSource = source.label().endsWith("-dtos.yaml") || (data.containsKey("dtos") && !data.containsKey("models"));
                Set<String> targetImports = isDtoSource ? globalDtoImports : globalModelImports;
                for (Object imp : rawImports) {
                    if (imp != null && !String.valueOf(imp).isBlank()) {
                        targetImports.add(String.valueOf(imp).trim());
                    }
                }
            }
            mergeEnums(mergedEnums, (Map<String, Object>) data.get("enums"));
            mergeDefinitions(mergedModels, (Map<String, Map<String, Object>>) data.get("models"), true);
            mergeDefinitions(mergedDtos, (Map<String, Map<String, Object>>) data.get("dtos"), false);
        }

        // Apply component defaults and auto-extend base entity model
        for (Map.Entry<String, Map<String, Object>> entry : mergedModels.entrySet()) {
            String modelName = entry.getKey();
            Map<String, Object> modelDef = entry.getValue();
            Map<String, Object> comp = asMap(modelDef.get("component"));
            if (comp != null) {
                modelDef.putIfAbsent("extends", "Component");
                String typeName = asString(comp.get("type"));
                if (typeName != null) {
                    ensureEnumValue(mergedEnums, "ComponentType", DEFAULT_ENTITY_PACKAGE, typeName);
                }
            }

            boolean isMappedSuperclass = Boolean.TRUE.equals(modelDef.get("mappedSuperclass"))
                    || hasAnnotation(modelDef, "@MappedSuperclass");

            if (!modelDef.containsKey("extends")) {
                if (!isMappedSuperclass
                        && !KNOWN_BASE_ENTITIES.contains(modelName)
                        && defaultEntityExtends != null
                        && !defaultEntityExtends.isBlank()
                        && !"none".equalsIgnoreCase(defaultEntityExtends)) {
                    modelDef.put("extends", defaultEntityExtends);
                }
            } else {
                Object extVal = modelDef.get("extends");
                if (extVal == null || Boolean.FALSE.equals(extVal)
                        || String.valueOf(extVal).isBlank()
                        || "none".equalsIgnoreCase(String.valueOf(extVal))) {
                    modelDef.remove("extends");
                }
            }
        }

        // Auto-register DTO subtypes with componentType into ComponentDTO polymorphic subTypes
        for (Map.Entry<String, Map<String, Object>> entry : mergedDtos.entrySet()) {
            String dtoName = entry.getKey();
            Map<String, Object> dtoDef = entry.getValue();
            String componentType = asString(dtoDef.get("componentType"));
            String ext = asString(dtoDef.get("extends"));
            if (componentType != null && ext != null && mergedDtos.containsKey(ext)) {
                Map<String, Object> parentDto = mergedDtos.get(ext);
                Map<String, Object> poly = asMap(parentDto.get("polymorphic"));
                if (poly != null) {
                    List<Map<String, Object>> subTypes = asListOfMaps(poly.computeIfAbsent("subTypes", k -> new ArrayList<>()));
                    boolean exists = subTypes.stream().anyMatch(st -> componentType.equals(st.get("name")));
                    if (!exists) {
                        Map<String, Object> subType = new LinkedHashMap<>();
                        subType.put("type", dtoName);
                        subType.put("name", componentType);
                        subTypes.add(subType);
                    }
                }
            }
        }

        validateMergedSchema(mergedModels, mergedDtos);

        Configuration cfg = new Configuration(Configuration.VERSION_2_3_32);
        cfg.setClassForTemplateLoading(Generator.class, "/templates");
        cfg.setDefaultEncoding("UTF-8");

        Set<Path> writtenFiles = new LinkedHashSet<>();
        generateEnums(outputDir, cfg.getTemplate("Enum.java.ftl"), mergedEnums, writtenFiles);
        generateEntities(outputDir, cfg.getTemplate("Entity.java.ftl"), mergedModels, mergedEnums, globalModelImports, writtenFiles);
        generateDtos(outputDir, cfg.getTemplate("Dto.java.ftl"), mergedDtos, mergedModels, mergedEnums, globalDtoImports, writtenFiles);

        cleanStaleFiles(outputDir, writtenFiles);
    }

    private static void validateMergedSchema(
            Map<String, Map<String, Object>> mergedModels,
            Map<String, Map<String, Object>> mergedDtos) {

        for (Map.Entry<String, Map<String, Object>> entry : mergedModels.entrySet()) {
            String modelName = entry.getKey();
            Map<String, Object> attrs = asMap(entry.getValue().get("attributes"));
            if (attrs == null) {
                continue;
            }
            for (Map.Entry<String, Object> attrEntry : attrs.entrySet()) {
                String attrName = attrEntry.getKey();
                Map<String, Object> attrDef = asMap(attrEntry.getValue());
                if (attrDef == null || asString(attrDef.get("type")) == null || asString(attrDef.get("type")).isBlank()) {
                    throw new IllegalArgumentException("Model '" + modelName + "' attribute '" + attrName + "' is missing required 'type'.");
                }
                Map<String, Object> meta = asMap(attrDef.get("metadataField"));
                if (meta != null) {
                    String fieldType = asString(meta.getOrDefault("type", "STRING"));
                    if (!VALID_FIELD_TYPES.contains(fieldType)) {
                        throw new IllegalArgumentException("Model '" + modelName + "' attribute '" + attrName
                                + "' has invalid metadataField.type '" + fieldType + "'. Allowed: " + VALID_FIELD_TYPES);
                    }
                    String cardinality = asString(meta.get("cardinality"));
                    if (cardinality != null && !VALID_CARDINALITIES.contains(cardinality)) {
                        throw new IllegalArgumentException("Model '" + modelName + "' attribute '" + attrName
                                + "' has invalid metadataField.cardinality '" + cardinality + "'. Allowed: " + VALID_CARDINALITIES);
                    }
                    String target = asString(meta.get("targetEntity"));
                    if (target != null && !target.contains(".")
                            && !mergedModels.containsKey(target) && !KNOWN_BASE_ENTITIES.contains(target)) {
                        throw new IllegalArgumentException("Model '" + modelName + "' attribute '" + attrName
                                + "' references unknown metadataField.targetEntity '" + target + "'.");
                    }
                }
                Map<String, Object> rel = asMap(attrDef.get("relation"));
                if (rel != null) {
                    String relType = asString(rel.get("type"));
                    if (relType == null || !VALID_RELATION_TYPES.contains(relType)) {
                        throw new IllegalArgumentException("Model '" + modelName + "' attribute '" + attrName
                                + "' has invalid relation.type '" + relType + "'. Allowed: " + VALID_RELATION_TYPES);
                    }
                    String fetch = asString(rel.get("fetch"));
                    if (fetch != null && !VALID_FETCH_TYPES.contains(fetch)) {
                        throw new IllegalArgumentException("Model '" + modelName + "' attribute '" + attrName
                                + "' has invalid relation.fetch '" + fetch + "'. Allowed: " + VALID_FETCH_TYPES);
                    }
                }
            }
        }

        for (Map.Entry<String, Map<String, Object>> entry : mergedDtos.entrySet()) {
            String dtoName = entry.getKey();
            Map<String, Object> attrs = asMap(entry.getValue().get("attributes"));
            if (attrs == null) {
                continue;
            }
            for (Map.Entry<String, Object> attrEntry : attrs.entrySet()) {
                String attrName = attrEntry.getKey();
                Map<String, Object> attrDef = asMap(attrEntry.getValue());
                if (attrDef == null || asString(attrDef.get("type")) == null || asString(attrDef.get("type")).isBlank()) {
                    throw new IllegalArgumentException("DTO '" + dtoName + "' attribute '" + attrName + "' is missing required 'type'.");
                }
            }
        }
    }

    private static void collectDirectoryYamls(Path dir, List<YamlSource> sources) throws Exception {
        if (!Files.isDirectory(dir)) {
            return;
        }
        List<Path> matched;
        try (Stream<Path> stream = Files.walk(dir)) {
            matched = stream
                    .filter(Files::isRegularFile)
                    .filter(p -> isModelYaml(p.getFileName().toString()))
                    .sorted()
                    .toList();
        }
        for (Path p : matched) {
            sources.add(new YamlSource(p.toString(), Files.readString(p, StandardCharsets.UTF_8)));
        }
    }

    private static void collectClasspathYamls(List<Path> classpathEntries, List<YamlSource> sources) throws Exception {
        for (Path p : classpathEntries) {
            if (p == null || !Files.exists(p)) {
                continue;
            }
            if (Files.isDirectory(p)) {
                collectDirectoryYamls(p, sources);
            } else if (p.toString().endsWith(".jar")) {
                try (JarFile jar = new JarFile(p.toFile())) {
                    List<JarEntry> yamlEntries = jar.stream()
                            .filter(je -> !je.isDirectory() && isModelYaml(je.getName()))
                            .sorted(Comparator.comparing(JarEntry::getName))
                            .toList();
                    for (JarEntry je : yamlEntries) {
                        try (InputStream is = jar.getInputStream(je)) {
                            String content = new String(is.readAllBytes(), StandardCharsets.UTF_8);
                            sources.add(new YamlSource(p + "!" + je.getName(), content));
                        }
                    }
                }
            }
        }
    }

    private static boolean isModelYaml(String name) {
        return name.endsWith("-items.yaml") || name.endsWith("-dtos.yaml");
    }

    @SuppressWarnings("unchecked")
    private static void mergeEnums(Map<String, Map<String, Object>> target, Map<String, Object> incoming) {
        if (incoming == null) {
            return;
        }
        for (Map.Entry<String, Object> entry : incoming.entrySet()) {
            String enumName = entry.getKey();
            Object raw = entry.getValue();
            String pkg = DEFAULT_ENTITY_PACKAGE;
            List<String> values = new ArrayList<>();

            if (raw instanceof List<?> list) {
                for (Object item : list) {
                    values.add(String.valueOf(item));
                }
            } else if (raw instanceof Map<?, ?> map) {
                if (map.get("package") != null) {
                    pkg = String.valueOf(map.get("package"));
                }
                if (map.get("values") instanceof List<?> list) {
                    for (Object item : list) {
                        values.add(String.valueOf(item));
                    }
                }
            }

            Map<String, Object> existing = target.computeIfAbsent(enumName, k -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("package", DEFAULT_ENTITY_PACKAGE);
                m.put("values", new ArrayList<String>());
                return m;
            });
            if (raw instanceof Map<?, ?> map && map.get("package") != null) {
                existing.put("package", pkg);
            }
            List<String> existingValues = (List<String>) existing.get("values");
            for (String v : values) {
                if (!existingValues.contains(v)) {
                    existingValues.add(v);
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static void ensureEnumValue(Map<String, Map<String, Object>> enums, String enumName, String pkg, String value) {
        Map<String, Object> enumDef = enums.computeIfAbsent(enumName, k -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("package", pkg);
            m.put("values", new ArrayList<String>());
            return m;
        });
        List<String> values = (List<String>) enumDef.get("values");
        if (!values.contains(value)) {
            values.add(value);
        }
    }

    @SuppressWarnings("unchecked")
    private static void mergeDefinitions(
            Map<String, Map<String, Object>> target,
            Map<String, Map<String, Object>> incoming,
            boolean isEntity) {
        if (incoming == null) {
            return;
        }
        for (Map.Entry<String, Map<String, Object>> entry : incoming.entrySet()) {
            String name = entry.getKey();
            Map<String, Object> def = deepCopyMap(entry.getValue());
            if (!target.containsKey(name)) {
                target.put(name, def);
                continue;
            }
            Map<String, Object> existing = target.get(name);
            for (Map.Entry<String, Object> prop : def.entrySet()) {
                String key = prop.getKey();
                Object val = prop.getValue();
                if ("attributes".equals(key) && val instanceof Map<?, ?> newAttrs) {
                    Map<String, Object> existingAttrs = asMap(existing.computeIfAbsent("attributes", k -> new LinkedHashMap<String, Object>()));
                    for (Map.Entry<?, ?> attrEntry : newAttrs.entrySet()) {
                        String attrName = String.valueOf(attrEntry.getKey());
                        Map<String, Object> newAttrDef = deepCopyMap((Map<String, Object>) attrEntry.getValue());
                        if (existingAttrs.get(attrName) instanceof Map<?, ?> oldAttr) {
                            Map<String, Object> mergedAttr = deepCopyMap((Map<String, Object>) oldAttr);
                            deepMergeMap(mergedAttr, newAttrDef);
                            existingAttrs.put(attrName, mergedAttr);
                        } else {
                            existingAttrs.put(attrName, newAttrDef);
                        }
                    }
                } else if (("annotations".equals(key) || "imports".equals(key)) && val instanceof List<?> newList) {
                    List<Object> existingList = (List<Object>) existing.computeIfAbsent(key, k -> new ArrayList<>());
                    for (Object item : newList) {
                        if (!existingList.contains(item)) {
                            existingList.add(item);
                        }
                    }
                } else if (("indexes".equals(key) || "uniqueConstraints".equals(key) || "abstractMethods".equals(key))
                        && val instanceof List<?> newList) {
                    List<Map<String, Object>> existingList = asListOfMaps(existing.computeIfAbsent(key, k -> new ArrayList<>()));
                    for (Object o : newList) {
                        Map<String, Object> item = deepCopyMap((Map<String, Object>) o);
                        String dedupKey = listItemDedupKey(item);
                        existingList.removeIf(e -> dedupKey.equals(listItemDedupKey(e)));
                        existingList.add(item);
                    }
                } else if ("polymorphic".equals(key) && !isEntity && val instanceof Map<?, ?> newPoly) {
                    Map<String, Object> existingPoly = asMap(existing.computeIfAbsent("polymorphic", k -> new LinkedHashMap<String, Object>()));
                    if (newPoly.get("property") != null) existingPoly.put("property", newPoly.get("property"));
                    if (newPoly.get("visible") != null) existingPoly.put("visible", newPoly.get("visible"));
                    if (newPoly.get("subTypes") instanceof List<?> newSubs) {
                        List<Map<String, Object>> existingSubs = asListOfMaps(existingPoly.computeIfAbsent("subTypes", k -> new ArrayList<>()));
                        for (Object o : newSubs) {
                            Map<String, Object> st = deepCopyMap((Map<String, Object>) o);
                            String subName = asString(st.get("name"));
                            existingSubs.removeIf(e -> Objects.equals(subName, e.get("name")));
                            existingSubs.add(st);
                        }
                    }
                } else {
                    existing.put(key, val);
                }
            }
        }
    }

    private static String listItemDedupKey(Map<String, Object> item) {
        if (item.get("name") != null) {
            return "name:" + item.get("name");
        }
        if (item.get("columns") != null) {
            return "cols:" + item.get("columns");
        }
        return item.toString();
    }

    private static void generateEnums(
            Path outputDir,
            Template enumTemplate,
            Map<String, Map<String, Object>> mergedEnums,
            Set<Path> writtenFiles) throws Exception {
        for (Map.Entry<String, Map<String, Object>> entry : mergedEnums.entrySet()) {
            String enumName = entry.getKey();
            Map<String, Object> def = entry.getValue();
            String pkg = asString(def.getOrDefault("package", DEFAULT_ENTITY_PACKAGE));

            Map<String, Object> model = new LinkedHashMap<>();
            model.put("enumName", enumName);
            model.put("packageName", pkg);
            model.put("values", def.get("values"));

            writeTemplate(outputDir, pkg, enumName + ".java", enumTemplate, model, writtenFiles);
        }
    }

    @SuppressWarnings("unchecked")
    private static void generateEntities(
            Path outputDir,
            Template entityTemplate,
            Map<String, Map<String, Object>> mergedModels,
            Map<String, Map<String, Object>> mergedEnums,
            Set<String> globalImports,
            Set<Path> writtenFiles) throws Exception {

        for (Map.Entry<String, Map<String, Object>> entry : mergedModels.entrySet()) {
            String modelName = entry.getKey();
            Map<String, Object> modelDef = deepCopyMap(entry.getValue());
            String pkg = asString(modelDef.getOrDefault("package", DEFAULT_ENTITY_PACKAGE));
            Set<String> imports = new LinkedHashSet<>();
            addCustomImports(globalImports, pkg, imports);
            if (modelDef.get("imports") instanceof List<?> localImports) {
                addCustomImports(localImports, pkg, imports);
            }

            boolean isAbstract = Boolean.TRUE.equals(modelDef.get("isAbstract"));
            boolean isMappedSuperclass = Boolean.TRUE.equals(modelDef.get("mappedSuperclass"))
                    || hasAnnotation(modelDef, "@MappedSuperclass");
            if (Boolean.TRUE.equals(modelDef.get("mappedSuperclass"))) {
                imports.add("jakarta.persistence.MappedSuperclass");
            }
            boolean isEntity = !isMappedSuperclass && !Boolean.FALSE.equals(modelDef.get("entity"));
            if (isEntity) {
                imports.add("jakarta.persistence.Entity");
            }
            if (modelDef.containsKey("table")) {
                imports.add("jakarta.persistence.Table");
            }
            if (modelDef.get("uniqueConstraints") instanceof List<?> ucs && !ucs.isEmpty()) {
                imports.add("jakarta.persistence.UniqueConstraint");
            }
            if (modelDef.get("indexes") instanceof List<?> idxs && !idxs.isEmpty()) {
                imports.add("jakarta.persistence.Index");
            }
            if (modelDef.containsKey("inheritance")) {
                imports.add("jakarta.persistence.Inheritance");
                imports.add("jakarta.persistence.InheritanceType");
            }

            List<String> lombokAnnotations = resolveEntityLombok(modelDef, isAbstract, imports);
            boolean hasBuilder = lombokAnnotations.stream().anyMatch(a -> a.equals("@Builder") || a.equals("@SuperBuilder"));

            String ext = asString(modelDef.get("extends"));
            if (ext != null) {
                resolveTypeImport(ext, pkg, mergedModels, Map.of(), mergedEnums, imports);
            }

            Map<String, Object> componentMeta = asMap(modelDef.get("component"));
            if (componentMeta != null) {
                imports.add(ANNOTATION_PACKAGE + ".CmsComponent");
                resolveTypeImport("ComponentType", pkg, mergedModels, Map.of(), mergedEnums, imports);
            }

            if (modelDef.containsKey("searchResult")) {
                imports.add(BUILTIN_TYPE_IMPORTS.get("ItemSearchResultDTO"));
            }

            Map<String, Object> prePersist = asMap(modelDef.get("prePersist"));
            if (prePersist != null) {
                imports.add("jakarta.persistence.PrePersist");
                String body = asString(prePersist.getOrDefault("body", ""));
                List<String> lines = new ArrayList<>(body.stripIndent().lines().toList());
                while (!lines.isEmpty() && lines.get(lines.size() - 1).isBlank()) {
                    lines.remove(lines.size() - 1);
                }
                modelDef.put("prePersistLines", lines);
                resolveBodyTypeImports(body, pkg, mergedModels, Map.of(), mergedEnums, imports);
            }

            if (modelDef.get("abstractMethods") instanceof List<?> ams) {
                for (Object item : ams) {
                    Map<String, Object> am = asMap(item);
                    if (am != null && am.get("returnType") != null) {
                        resolveTypeImport(asString(am.get("returnType")), pkg, mergedModels, Map.of(), mergedEnums, imports);
                    }
                }
            }

            Map<String, Object> attrs = asMap(modelDef.get("attributes"));
            if (attrs != null) {
                for (Map.Entry<String, Object> attrEntry : attrs.entrySet()) {
                    Map<String, Object> attrDef = asMap(attrEntry.getValue());
                    if (attrDef == null) {
                        continue;
                    }
                    String type = asString(attrDef.get("type"));
                    if (type != null) {
                        resolveTypeImport(type, pkg, mergedModels, Map.of(), mergedEnums, imports);
                    }
                    if (Boolean.TRUE.equals(attrDef.get("isPrimaryKey"))) {
                        imports.add("jakarta.persistence.Id");
                        imports.add("jakarta.persistence.GeneratedValue");
                        imports.add("jakarta.persistence.GenerationType");
                    }
                    if (attrDef.get("defaultValue") != null) {
                        resolveBodyTypeImports(asString(attrDef.get("defaultValue")), pkg, mergedModels, Map.of(), mergedEnums, imports);
                    }
                    if (attrDef.get("enumerated") != null) {
                        imports.add("jakarta.persistence.Enumerated");
                        imports.add("jakarta.persistence.EnumType");
                    }

                    List<String> validationAnns = buildValidationAnnotations(asMap(attrDef.get("validation")), imports);
                    attrDef.put("validationAnnotations", validationAnns);

                    List<String> relationAnns = buildRelationAnnotations(asMap(attrDef.get("relation")), imports);
                    attrDef.put("relationAnnotations", relationAnns);

                    String columnAnn = buildColumnAnnotation(attrDef, imports);
                    if (columnAnn != null) {
                        attrDef.put("columnAnnotation", columnAnn);
                    }

                    String metadataFieldAnn = buildMetadataFieldAnnotation(asMap(attrDef.get("metadataField")), pkg, mergedModels, mergedEnums, imports);
                    if (metadataFieldAnn != null) {
                        attrDef.put("metadataFieldAnnotation", metadataFieldAnn);
                    }
                }
            }

            imports.remove(pkg + "." + modelName);

            Map<String, Object> templateData = new LinkedHashMap<>();
            templateData.put("modelName", modelName);
            templateData.put("packageName", pkg);
            templateData.put("isEntity", isEntity);
            templateData.put("hasBuilder", hasBuilder);
            templateData.put("lombokAnnotations", lombokAnnotations);
            templateData.put("imports", imports);
            templateData.put("model", modelDef);

            writeTemplate(outputDir, pkg, modelName + ".java", entityTemplate, templateData, writtenFiles);
        }
    }

    private static void generateDtos(
            Path outputDir,
            Template dtoTemplate,
            Map<String, Map<String, Object>> mergedDtos,
            Map<String, Map<String, Object>> mergedModels,
            Map<String, Map<String, Object>> mergedEnums,
            Set<String> globalImports,
            Set<Path> writtenFiles) throws Exception {

        for (Map.Entry<String, Map<String, Object>> entry : mergedDtos.entrySet()) {
            String dtoName = entry.getKey();
            Map<String, Object> dtoDef = deepCopyMap(entry.getValue());
            String pkg = asString(dtoDef.getOrDefault("package", DEFAULT_DTO_PACKAGE));
            Set<String> imports = new LinkedHashSet<>();
            addCustomImports(globalImports, pkg, imports);
            if (dtoDef.get("imports") instanceof List<?> localImports) {
                addCustomImports(localImports, pkg, imports);
            }

            boolean isAbstract = Boolean.TRUE.equals(dtoDef.get("isAbstract"));
            Object extObj = dtoDef.get("extends");
            if (extObj == null || Boolean.FALSE.equals(extObj)
                    || String.valueOf(extObj).isBlank()
                    || "none".equalsIgnoreCase(String.valueOf(extObj))) {
                dtoDef.remove("extends");
            }
            String ext = asString(dtoDef.get("extends"));
            if (ext != null) {
                resolveTypeImport(ext, pkg, mergedModels, mergedDtos, mergedEnums, imports);
            }

            List<String> lombokAnnotations = resolveDtoLombok(dtoDef, isAbstract, ext, imports);
            boolean hasBuilder = lombokAnnotations.stream().anyMatch(a -> a.equals("@Builder") || a.equals("@SuperBuilder"));

            Map<String, Object> poly = asMap(dtoDef.get("polymorphic"));
            if (poly != null) {
                imports.add("com.fasterxml.jackson.annotation.JsonTypeInfo");
                List<Map<String, Object>> subTypes = asListOfMaps(poly.get("subTypes"));
                if (subTypes != null && !subTypes.isEmpty()) {
                    imports.add("com.fasterxml.jackson.annotation.JsonSubTypes");
                    for (Map<String, Object> st : subTypes) {
                        String stType = asString(st.get("type"));
                        if (stType != null) {
                            resolveTypeImport(stType, pkg, mergedModels, mergedDtos, mergedEnums, imports);
                        }
                    }
                }
            }

            Map<String, Object> attrs = asMap(dtoDef.get("attributes"));
            if (attrs != null) {
                for (Map.Entry<String, Object> attrEntry : attrs.entrySet()) {
                    Map<String, Object> attrDef = asMap(attrEntry.getValue());
                    if (attrDef == null) {
                        continue;
                    }
                    String type = asString(attrDef.get("type"));
                    if (type != null) {
                        resolveTypeImport(type, pkg, mergedModels, mergedDtos, mergedEnums, imports);
                    }
                    if (attrDef.get("defaultValue") != null) {
                        resolveBodyTypeImports(asString(attrDef.get("defaultValue")), pkg, mergedModels, mergedDtos, mergedEnums, imports);
                    }
                    List<String> validationAnns = buildValidationAnnotations(asMap(attrDef.get("validation")), imports);
                    attrDef.put("validationAnnotations", validationAnns);
                }
            }

            imports.remove(pkg + "." + dtoName);

            Map<String, Object> templateData = new LinkedHashMap<>();
            templateData.put("className", dtoName);
            templateData.put("packageName", pkg);
            templateData.put("hasBuilder", hasBuilder);
            templateData.put("lombokAnnotations", lombokAnnotations);
            templateData.put("imports", imports);
            templateData.put("dto", dtoDef);

            writeTemplate(outputDir, pkg, dtoName + ".java", dtoTemplate, templateData, writtenFiles);
        }
    }

    private static List<String> resolveEntityLombok(Map<String, Object> modelDef, boolean isAbstract, Set<String> imports) {
        Map<String, Object> lombok = asMap(modelDef.get("lombok"));
        boolean getter = lombok == null || !Boolean.FALSE.equals(lombok.get("getter"));
        boolean setter = lombok == null || !Boolean.FALSE.equals(lombok.get("setter"));
        boolean noArgs = lombok == null || !Boolean.FALSE.equals(lombok.get("noArgsConstructor"));
        boolean allArgs = lombok == null || !Boolean.FALSE.equals(lombok.get("allArgsConstructor"));
        boolean builder = lombok != null && lombok.containsKey("builder")
                ? Boolean.TRUE.equals(lombok.get("builder"))
                : !isAbstract;
        boolean superBuilder = lombok != null && Boolean.TRUE.equals(lombok.get("superBuilder"));

        List<String> anns = new ArrayList<>();
        if (getter) {
            anns.add("@Getter");
            imports.add("lombok.Getter");
        }
        if (setter) {
            anns.add("@Setter");
            imports.add("lombok.Setter");
        }
        if (noArgs) {
            anns.add("@NoArgsConstructor");
            imports.add("lombok.NoArgsConstructor");
        }
        if (allArgs) {
            anns.add("@AllArgsConstructor");
            imports.add("lombok.AllArgsConstructor");
        }
        if (superBuilder) {
            anns.add("@SuperBuilder");
            imports.add("lombok.experimental.SuperBuilder");
        } else if (builder) {
            anns.add("@Builder");
            imports.add("lombok.Builder");
        }
        return anns;
    }

    private static List<String> resolveDtoLombok(Map<String, Object> dtoDef, boolean isAbstract, String ext, Set<String> imports) {
        Map<String, Object> lombok = asMap(dtoDef.get("lombok"));
        String builderStyle = asString(dtoDef.get("builderStyle"));
        boolean useSuperBuilder = "super".equalsIgnoreCase(builderStyle)
                || (lombok != null && Boolean.TRUE.equals(lombok.get("superBuilder")))
                || isAbstract
                || ext != null;
        boolean useEqualsCallSuper = (lombok != null && Boolean.TRUE.equals(lombok.get("equalsCallSuper")))
                || ext != null;

        List<String> anns = new ArrayList<>();
        anns.add("@Data");
        imports.add("lombok.Data");

        if (useSuperBuilder) {
            anns.add("@SuperBuilder");
            imports.add("lombok.experimental.SuperBuilder");
        } else {
            anns.add("@Builder");
            imports.add("lombok.Builder");
        }

        anns.add("@NoArgsConstructor");
        imports.add("lombok.NoArgsConstructor");
        anns.add("@AllArgsConstructor");
        imports.add("lombok.AllArgsConstructor");

        if (useEqualsCallSuper) {
            anns.add("@EqualsAndHashCode(callSuper = true)");
            imports.add("lombok.EqualsAndHashCode");
        }
        return anns;
    }

    private static List<String> buildValidationAnnotations(Map<String, Object> validation, Set<String> imports) {
        List<String> anns = new ArrayList<>();
        if (validation == null || validation.isEmpty()) {
            return anns;
        }
        addSimpleValidation(validation, "notBlank", "NotBlank", imports, anns);
        addSimpleValidation(validation, "notNull", "NotNull", imports, anns);
        addSimpleValidation(validation, "notEmpty", "NotEmpty", imports, anns);
        addSimpleValidation(validation, "positive", "Positive", imports, anns);
        addSimpleValidation(validation, "positiveOrZero", "PositiveOrZero", imports, anns);
        addSimpleValidation(validation, "email", "Email", imports, anns);

        if (validation.get("size") instanceof Map<?, ?> sizeMap && !sizeMap.isEmpty()) {
            imports.add("jakarta.validation.constraints.Size");
            List<String> parts = new ArrayList<>();
            if (sizeMap.get("min") != null) parts.add("min = " + sizeMap.get("min"));
            if (sizeMap.get("max") != null) parts.add("max = " + sizeMap.get("max"));
            if (sizeMap.get("message") != null) parts.add("message = \"" + escapeJava(String.valueOf(sizeMap.get("message"))) + "\"");
            anns.add("@Size(" + String.join(", ", parts) + ")");
        }
        if (validation.get("min") != null) {
            imports.add("jakarta.validation.constraints.Min");
            anns.add("@Min(" + validation.get("min") + ")");
        }
        if (validation.get("max") != null) {
            imports.add("jakarta.validation.constraints.Max");
            anns.add("@Max(" + validation.get("max") + ")");
        }
        Object pattern = validation.get("pattern");
        if (pattern instanceof String regexp) {
            imports.add("jakarta.validation.constraints.Pattern");
            anns.add("@Pattern(regexp = \"" + escapeJava(regexp) + "\")");
        } else if (pattern instanceof Map<?, ?> patMap && patMap.get("regexp") != null) {
            imports.add("jakarta.validation.constraints.Pattern");
            List<String> parts = new ArrayList<>();
            parts.add("regexp = \"" + escapeJava(String.valueOf(patMap.get("regexp"))) + "\"");
            if (patMap.get("message") != null) {
                parts.add("message = \"" + escapeJava(String.valueOf(patMap.get("message"))) + "\"");
            }
            anns.add("@Pattern(" + String.join(", ", parts) + ")");
        }
        addDecimalValidation(validation, "decimalMin", "DecimalMin", imports, anns);
        addDecimalValidation(validation, "decimalMax", "DecimalMax", imports, anns);
        return anns;
    }

    private static void addSimpleValidation(
            Map<String, Object> validation,
            String key,
            String annotationName,
            Set<String> imports,
            List<String> anns) {
        Object val = validation.get(key);
        if (val == null || Boolean.FALSE.equals(val)) {
            return;
        }
        imports.add("jakarta.validation.constraints." + annotationName);
        anns.add(val instanceof String msg
                ? "@" + annotationName + "(message = \"" + escapeJava(msg) + "\")"
                : "@" + annotationName);
    }

    private static void addDecimalValidation(
            Map<String, Object> validation,
            String key,
            String annotationName,
            Set<String> imports,
            List<String> anns) {
        Object val = validation.get(key);
        if (val == null || Boolean.FALSE.equals(val)) {
            return;
        }
        imports.add("jakarta.validation.constraints." + annotationName);
        if (val instanceof Map<?, ?> map && map.get("value") != null) {
            List<String> parts = new ArrayList<>();
            parts.add("value = \"" + escapeJava(String.valueOf(map.get("value"))) + "\"");
            if (map.get("inclusive") != null) parts.add("inclusive = " + map.get("inclusive"));
            if (map.get("message") != null) parts.add("message = \"" + escapeJava(String.valueOf(map.get("message"))) + "\"");
            anns.add("@" + annotationName + "(" + String.join(", ", parts) + ")");
        } else {
            anns.add("@" + annotationName + "(\"" + escapeJava(String.valueOf(val)) + "\")");
        }
    }

    private static List<String> buildRelationAnnotations(Map<String, Object> rel, Set<String> imports) {
        List<String> anns = new ArrayList<>();
        if (rel == null || rel.isEmpty()) {
            return anns;
        }
        String relType = asString(rel.get("type"));
        if (relType != null) {
            imports.add("jakarta.persistence." + relType);
            List<String> args = new ArrayList<>();
            if (rel.get("mappedBy") != null) {
                args.add("mappedBy = \"" + escapeJava(asString(rel.get("mappedBy"))) + "\"");
            }
            if (rel.get("fetch") != null) {
                imports.add("jakarta.persistence.FetchType");
                args.add("fetch = FetchType." + rel.get("fetch"));
            }
            Object cascade = rel.get("cascade");
            if (cascade instanceof List<?> cascadeList && !cascadeList.isEmpty()) {
                imports.add("jakarta.persistence.CascadeType");
                List<String> cTypes = cascadeList.stream()
                        .map(c -> "CascadeType." + c)
                        .toList();
                args.add(cTypes.size() == 1
                        ? "cascade = " + cTypes.get(0)
                        : "cascade = {" + String.join(", ", cTypes) + "}");
            } else if (cascade != null) {
                imports.add("jakarta.persistence.CascadeType");
                args.add("cascade = CascadeType." + cascade);
            }
            if (Boolean.TRUE.equals(rel.get("orphanRemoval"))) {
                args.add("orphanRemoval = true");
            }
            anns.add(args.isEmpty() ? "@" + relType : "@" + relType + "(" + String.join(", ", args) + ")");
        }

        if (rel.get("joinTable") != null) {
            imports.add("jakarta.persistence.JoinTable");
            imports.add("jakarta.persistence.JoinColumn");
            anns.add("@JoinTable(name = \"" + escapeJava(asString(rel.get("joinTable"))) + "\", "
                    + "joinColumns = @JoinColumn(name = \"" + escapeJava(asString(rel.get("joinColumn"))) + "\"), "
                    + "inverseJoinColumns = @JoinColumn(name = \"" + escapeJava(asString(rel.get("inverseJoinColumn"))) + "\"))");
        } else if (rel.get("joinColumn") != null) {
            imports.add("jakarta.persistence.JoinColumn");
            List<String> jcArgs = new ArrayList<>();
            jcArgs.add("name = \"" + escapeJava(asString(rel.get("joinColumn"))) + "\"");
            if (rel.get("joinColumnNullable") != null) {
                jcArgs.add("nullable = " + rel.get("joinColumnNullable"));
            }
            anns.add("@JoinColumn(" + String.join(", ", jcArgs) + ")");
        }

        if (rel.get("orderColumn") != null) {
            imports.add("jakarta.persistence.OrderColumn");
            anns.add("@OrderColumn(name = \"" + escapeJava(asString(rel.get("orderColumn"))) + "\")");
        }
        return anns;
    }

    private static String buildColumnAnnotation(Map<String, Object> attrDef, Set<String> imports) {
        Map<String, Object> col = asMap(attrDef.get("column"));
        List<String> args = new ArrayList<>();

        String name = col != null ? asString(col.get("name")) : asString(attrDef.get("columnName"));
        Object nullable = col != null && col.containsKey("nullable") ? col.get("nullable") : attrDef.get("nullable");
        Object unique = col != null && col.containsKey("unique") ? col.get("unique") : attrDef.get("unique");
        Object length = col != null && col.containsKey("length") ? col.get("length") : attrDef.get("length");
        Object precision = col != null ? col.get("precision") : attrDef.get("precision");
        Object scale = col != null ? col.get("scale") : attrDef.get("scale");
        String definition = col != null ? asString(col.get("definition")) : asString(attrDef.get("columnDefinition"));

        if (name != null) args.add("name = \"" + escapeJava(name) + "\"");
        if (nullable != null) args.add("nullable = " + nullable);
        if (unique != null) args.add("unique = " + unique);
        if (length != null) args.add("length = " + length);
        if (precision != null) args.add("precision = " + precision);
        if (scale != null) args.add("scale = " + scale);
        if (definition != null) args.add("columnDefinition = \"" + escapeJava(definition) + "\"");

        if (args.isEmpty()) {
            return null;
        }
        imports.add("jakarta.persistence.Column");
        return "@Column(" + String.join(", ", args) + ")";
    }

    private static String buildMetadataFieldAnnotation(
            Map<String, Object> metadataField,
            String currentPkg,
            Map<String, Map<String, Object>> mergedModels,
            Map<String, Map<String, Object>> mergedEnums,
            Set<String> imports) {
        if (metadataField == null || metadataField.isEmpty()) {
            return null;
        }
        imports.add(ANNOTATION_PACKAGE + ".MetadataField");
        imports.add(ANNOTATION_PACKAGE + ".CmsFieldType");

        List<String> args = new ArrayList<>();
        String displayName = asString(metadataField.get("displayName"));
        if (displayName != null) {
            args.add("displayName = \"" + escapeJava(displayName) + "\"");
        }
        String fieldType = asString(metadataField.getOrDefault("type", "STRING"));
        args.add("type = CmsFieldType." + fieldType);

        if (metadataField.containsKey("required")) {
            args.add("required = " + metadataField.get("required"));
        }
        if (metadataField.containsKey("editableOnUpdate")) {
            args.add("editableOnUpdate = " + metadataField.get("editableOnUpdate"));
        }
        if (metadataField.containsKey("searchable")) {
            args.add("searchable = " + metadataField.get("searchable"));
        }
        if (metadataField.containsKey("showAsColumn")) {
            args.add("showAsColumn = " + metadataField.get("showAsColumn"));
        }
        if (metadataField.get("placeholder") != null) {
            args.add("placeholder = \"" + escapeJava(asString(metadataField.get("placeholder"))) + "\"");
        }
        if (metadataField.get("order") != null) {
            args.add("order = " + metadataField.get("order"));
        }
        if (metadataField.get("targetEntity") != null) {
            String target = asString(metadataField.get("targetEntity"));
            String simple = target.contains(".") ? target.substring(target.lastIndexOf('.') + 1) : target;
            resolveTypeImport(target, currentPkg, mergedModels, Map.of(), mergedEnums, imports);
            args.add("targetEntity = " + simple + ".class");
        }
        if (metadataField.get("cardinality") != null) {
            imports.add(ANNOTATION_PACKAGE + ".ReferenceCardinality");
            args.add("cardinality = ReferenceCardinality." + metadataField.get("cardinality"));
        }
        if (metadataField.get("converter") != null) {
            String conv = asString(metadataField.get("converter"));
            String simple = conv.contains(".") ? conv.substring(conv.lastIndexOf('.') + 1) : conv;
            imports.add(conv.contains(".") ? conv : CONVERTER_PACKAGE + "." + simple);
            args.add("converter = " + simple + ".class");
        }
        if (metadataField.get("formatter") != null) {
            String fmt = asString(metadataField.get("formatter"));
            String simple = fmt.contains(".") ? fmt.substring(fmt.lastIndexOf('.') + 1) : fmt;
            imports.add(fmt.contains(".") ? fmt : CONVERTER_PACKAGE + "." + simple);
            args.add("formatter = " + simple + ".class");
        }

        return "@MetadataField(" + String.join(", ", args) + ")";
    }

    private static void resolveTypeImport(
            String typeExpr,
            String currentPkg,
            Map<String, Map<String, Object>> mergedModels,
            Map<String, Map<String, Object>> mergedDtos,
            Map<String, Map<String, Object>> mergedEnums,
            Set<String> imports) {
        if (typeExpr == null || typeExpr.isBlank()) {
            return;
        }
        if (FQDN_PATTERN.matcher(typeExpr.trim()).matches()) {
            String trimmed = typeExpr.trim();
            String pkgPart = trimmed.substring(0, trimmed.lastIndexOf('.'));
            if (!pkgPart.equals(currentPkg) && !pkgPart.equals("java.lang")) {
                imports.add(trimmed);
            }
            return;
        }
        resolveTokensFromExpr(typeExpr, currentPkg, mergedModels, mergedDtos, mergedEnums, imports);
    }

    private static void resolveTokensFromExpr(
            String expr,
            String currentPkg,
            Map<String, Map<String, Object>> mergedModels,
            Map<String, Map<String, Object>> mergedDtos,
            Map<String, Map<String, Object>> mergedEnums,
            Set<String> imports) {
        Matcher matcher = GENERIC_TOKEN_PATTERN.matcher(expr);
        while (matcher.find()) {
            String token = matcher.group(1);
            if (BUILTIN_TYPE_IMPORTS.containsKey(token)) {
                String fqdn = BUILTIN_TYPE_IMPORTS.get(token);
                String targetPkg = fqdn.substring(0, fqdn.lastIndexOf('.'));
                if (!targetPkg.equals(currentPkg)) {
                    imports.add(fqdn);
                }
            } else if (mergedModels.containsKey(token)) {
                String targetPkg = asString(mergedModels.get(token).getOrDefault("package", DEFAULT_ENTITY_PACKAGE));
                if (!targetPkg.equals(currentPkg)) {
                    imports.add(targetPkg + "." + token);
                }
            } else if (mergedDtos.containsKey(token)) {
                String targetPkg = asString(mergedDtos.get(token).getOrDefault("package", DEFAULT_DTO_PACKAGE));
                if (!targetPkg.equals(currentPkg)) {
                    imports.add(targetPkg + "." + token);
                }
            } else if (mergedEnums.containsKey(token)) {
                String targetPkg = asString(mergedEnums.get(token).getOrDefault("package", DEFAULT_ENTITY_PACKAGE));
                if (!targetPkg.equals(currentPkg)) {
                    imports.add(targetPkg + "." + token);
                }
            }
        }
    }

    private static void resolveBodyTypeImports(
            String expr,
            String currentPkg,
            Map<String, Map<String, Object>> mergedModels,
            Map<String, Map<String, Object>> mergedDtos,
            Map<String, Map<String, Object>> mergedEnums,
            Set<String> imports) {
        if (expr == null || expr.isBlank()) {
            return;
        }
        resolveTokensFromExpr(expr, currentPkg, mergedModels, mergedDtos, mergedEnums, imports);
    }

    private static void writeTemplate(
            Path outputDir,
            String pkg,
            String fileName,
            Template template,
            Map<String, Object> data,
            Set<Path> writtenFiles) throws Exception {
        Path dir = outputDir.resolve(pkg.replace('.', '/'));
        Files.createDirectories(dir);
        Path outFile = dir.resolve(fileName).toAbsolutePath().normalize();

        StringWriter buffer = new StringWriter();
        template.process(data, buffer);
        String rendered = buffer.toString();

        // Only write when content changed so incremental javac does not recompile unchanged models
        if (!Files.exists(outFile) || !rendered.equals(Files.readString(outFile, StandardCharsets.UTF_8))) {
            Files.writeString(outFile, rendered, StandardCharsets.UTF_8);
        }
        writtenFiles.add(outFile);
    }

    private static void cleanStaleFiles(Path outputDir, Set<Path> writtenFiles) throws Exception {
        if (!Files.isDirectory(outputDir)) {
            return;
        }
        List<Path> existingJavaFiles;
        try (Stream<Path> stream = Files.walk(outputDir)) {
            existingJavaFiles = stream
                    .filter(Files::isRegularFile)
                    .filter(p -> p.toString().endsWith(".java"))
                    .map(p -> p.toAbsolutePath().normalize())
                    .toList();
        }
        for (Path file : existingJavaFiles) {
            if (!writtenFiles.contains(file)) {
                Files.deleteIfExists(file);
            }
        }
    }

    private static boolean hasAnnotation(Map<String, Object> def, String annotation) {
        if (def.get("annotations") instanceof List<?> list) {
            for (Object item : list) {
                if (annotation.equals(String.valueOf(item).trim())) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void addCustomImports(Collection<?> rawImports, String currentPkg, Set<String> target) {
        if (rawImports == null) {
            return;
        }
        for (Object item : rawImports) {
            if (item == null) {
                continue;
            }
            String imp = String.valueOf(item).trim();
            if (imp.isEmpty()) {
                continue;
            }
            int lastDot = imp.lastIndexOf('.');
            if (lastDot > 0) {
                String pkgPart = imp.substring(0, lastDot);
                if (pkgPart.equals(currentPkg) || pkgPart.equals("java.lang")) {
                    continue;
                }
            }
            target.add(imp);
        }
    }

    private static String escapeJava(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static String asString(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object o) {
        return o instanceof Map<?, ?> ? (Map<String, Object>) o : null;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> asListOfMaps(Object o) {
        return o instanceof List<?> ? (List<Map<String, Object>>) o : null;
    }

    @SuppressWarnings("unchecked")
    private static void deepMergeMap(Map<String, Object> target, Map<String, Object> incoming) {
        for (Map.Entry<String, Object> e : incoming.entrySet()) {
            String key = e.getKey();
            Object val = e.getValue();
            if (val instanceof Map<?, ?> incMap && target.get(key) instanceof Map<?, ?> tgtMap) {
                Map<String, Object> nested = deepCopyMap((Map<String, Object>) tgtMap);
                deepMergeMap(nested, deepCopyMap((Map<String, Object>) incMap));
                target.put(key, nested);
            } else {
                target.put(key, val);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> deepCopyMap(Map<String, Object> source) {
        if (source == null) {
            return new LinkedHashMap<>();
        }
        Map<String, Object> copy = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : source.entrySet()) {
            Object val = e.getValue();
            if (val instanceof Map<?, ?> m) {
                copy.put(e.getKey(), deepCopyMap((Map<String, Object>) m));
            } else if (val instanceof List<?> l) {
                copy.put(e.getKey(), deepCopyList(l));
            } else {
                copy.put(e.getKey(), val);
            }
        }
        return copy;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> deepCopyList(List<?> source) {
        List<Object> copy = new ArrayList<>(source.size());
        for (Object item : source) {
            if (item instanceof Map<?, ?> m) {
                copy.add(deepCopyMap((Map<String, Object>) m));
            } else if (item instanceof List<?> l) {
                copy.add(deepCopyList(l));
            } else {
                copy.add(item);
            }
        }
        return copy;
    }

    private record YamlSource(String label, String content) {}
}
