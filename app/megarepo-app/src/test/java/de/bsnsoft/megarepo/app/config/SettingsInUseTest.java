package de.bsnsoft.megarepo.app.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.asm.ClassReader;
import org.springframework.asm.ClassVisitor;
import org.springframework.asm.Handle;
import org.springframework.asm.MethodVisitor;
import org.springframework.asm.Opcodes;
import org.springframework.asm.Type;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.io.InputStream;
import java.lang.annotation.Annotation;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Executable;
import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A setting that can be set has an effect.
 *
 * <p>{@code megarepo.blob-stores.default-path} was in every Compose file and in the
 * documentation for years, was bound to a record on every start, and nothing ever read
 * it. Such a setting is worse than none, because an operator relies on it. This test
 * finds out from the compiled classes which settings are read, and compares them with the
 * ones offered in {@code application.yml}, in the deployment files and in the docs.
 */
class SettingsInUseTest {

    /** Gone, but the upgrade guide has to be able to say so. */
    private static final Set<String> REMOVED =
            Set.of("megarepo.blob-stores.default-path", "megarepo.security.jwt.refresh-token-expiry");
    private static final String UPGRADE_GUIDE = "docs/upgrade-guide.md";

    /** {@code ./gradlew test} runs in the directory of the module. */
    private static final Path ROOT = Path.of("../..").toAbsolutePath().normalize();

    /** Files an operator copies settings from. */
    private static final List<String> OFFERED_IN = List.of(
            "README.md", "DOCKER_README.md", ".env.example", "docker-compose.prod.yml", "app/docker-compose.yml",
            "app/helm/megarepo/values.yaml", "app/helm/megarepo/templates/deployment.yaml",
            "docs/admin-guide.md", "docs/backup-restore.md", "docs/deployment.md", "docs/migration-from-nexus.md",
            "docs/monitoring.md", "docs/nginx-docker-proxy.md", "docs/tls-setup.md", UPGRADE_GUIDE);

    /** {@code megarepo.*} in a sentence that is a host or a file. */
    private static final Pattern PROPERTY =
            Pattern.compile("(?<![\\w./@:-])megarepo\\.(?!example\\b|bsnsoft\\b|jar\\b|license(?!\\.path))"
                    + "[a-z][a-z0-9-]*(?:\\.[a-z][a-z0-9-]*)*");
    private static final Pattern VARIABLE = Pattern.compile("\\bMEGAREPO_[A-Z0-9_]+\\b");
    private static final Pattern YAML_BLOCK = Pattern.compile("(?ms)^```yaml\\n(.*?)^```");

    private static final Map<Class<?>, String> PROPERTY_RECORDS = new HashMap<>();
    /** Names of all settings that code reads, as they are written in YAML. */
    private static final Set<String> READ = new TreeSet<>();
    private static final Set<String> BOUND_BUT_NOT_READ = new TreeSet<>();
    /** Methods that nothing calls, in classes that settings are injected into. */
    private static final Set<String> NEVER_CALLED = new TreeSet<>();

    @BeforeAll
    static void findOutWhatIsRead() throws Exception {
        Map<String, byte[]> classes = mainClasses();
        Set<Class<?>> withSettings = new HashSet<>();
        for (String name : classes.keySet()) {
            Class<?> type = Class.forName(name, false, SettingsInUseTest.class.getClassLoader());
            Set<String> placeholders = placeholdersOf(type);
            READ.addAll(placeholders);
            if (!placeholders.isEmpty()) {
                withSettings.add(type);
            }
            ConfigurationProperties properties = type.getAnnotation(ConfigurationProperties.class);
            if (properties != null) {
                assertThat(type.isRecord()).as("%s is a record, the only kind this test understands", name).isTrue();
                PROPERTY_RECORDS.put(type, properties.prefix().isEmpty() ? properties.value() : properties.prefix());
            }
        }
        Usage usage = new Usage(classes);
        PROPERTY_RECORDS.forEach((type, prefix) -> collectComponents(type, prefix, usage));
        withSettings.forEach(type -> NEVER_CALLED.addAll(usage.uncalledMethodsOf(type)));
        assertThat(READ).contains("megarepo.data-directory", "megarepo.outbound-proxy.host");
    }

    @Test
    @DisplayName("every setting that is bound is read")
    void boundSettingsAreRead() {
        assertThat(BOUND_BUT_NOT_READ)
                .as("Bound to a record component that no code reads. Use it, or remove it and its documentation")
                .isEmpty();
    }

    /**
     * {@code megarepo.security.jwt.refresh-token-expiry} was injected and used, in a method
     * for refresh tokens that nothing ever called.
     */
    @Test
    @DisplayName("no setting is injected into a class for a method that nothing calls")
    void injectedSettingsReachCodeThatRuns() {
        assertThat(NEVER_CALLED)
                .as("Remove the method together with the setting, or call it")
                // Has nothing to do with megarepo.license.path, which other methods use.
                .containsExactly("LicenseService.requiresLicense");
    }

    @Test
    @DisplayName("every setting in application.yml exists")
    void packagedSettingsExist() throws IOException {
        try (InputStream file = SettingsInUseTest.class.getResourceAsStream("/application.yml")) {
            assertThat(unknown(keys(new Yaml().load(file)))).isEmpty();
        }
    }

    @Test
    @DisplayName("every setting in the deployment files and the documentation exists")
    void documentedSettingsExist() throws IOException {
        Set<String> interpolated = composeVariables();
        Set<String> variablesRead = new HashSet<>();
        READ.forEach(name -> variablesRead.add(squash(name)));

        Map<String, Set<String>> unknown = new TreeMap<>();
        for (String file : OFFERED_IN) {
            String text = Files.readString(ROOT.resolve(file));
            Set<String> found = new TreeSet<>();
            VARIABLE.matcher(text).results().map(match -> match.group())
                    .filter(variable -> !interpolated.contains(variable))
                    .filter(variable -> !variablesRead.contains(squash(variable)))
                    .forEach(found::add);
            if (!file.contains("/templates/")) { // {{ include "megarepo.fullname" }} is no setting
                Set<String> properties = new TreeSet<>();
                PROPERTY.matcher(text).results().forEach(match -> properties.add(match.group()));
                found.addAll(unknown(properties));
            }
            if (file.endsWith(".md")) {
                Matcher block = YAML_BLOCK.matcher(text);
                while (block.find()) {
                    found.addAll(unknown(keysOfSpringConfiguration(block.group(1))));
                }
            }
            if (file.equals(UPGRADE_GUIDE)) {
                found.removeIf(name -> REMOVED.stream().anyMatch(removed -> squash(removed).equals(squash(name))));
            }
            if (!found.isEmpty()) {
                unknown.put(file, found);
            }
        }
        assertThat(unknown).as("Offered, but nothing reads them").isEmpty();
    }

    @Test
    @DisplayName("every variable in .env.example is used by the Compose file")
    void environmentFileIsUsed() throws IOException {
        String compose = Files.readString(ROOT.resolve("docker-compose.prod.yml"));
        Set<String> offered = new TreeSet<>();
        Pattern.compile("(?m)^(?:# )?([A-Z][A-Z0-9_]+)=").matcher(Files.readString(ROOT.resolve(".env.example")))
                .results().forEach(match -> offered.add(match.group(1)));

        assertThat(offered).contains("POSTGRES_PASSWORD")
                .allSatisfy(variable -> assertThat(compose).contains("${" + variable + ":"));
    }

    @Test
    @DisplayName("every value of the Helm chart is used by a template")
    void helmValuesAreUsed() throws IOException {
        StringBuilder templates = new StringBuilder();
        try (Stream<Path> files = Files.list(ROOT.resolve("app/helm/megarepo/templates"))) {
            for (Path file : files.toList()) {
                templates.append(Files.readString(file).replaceAll("[()]", "")); // (.Values.auth).tokenExpiry
            }
        }
        Set<String> values;
        try (InputStream file = Files.newInputStream(ROOT.resolve("app/helm/megarepo/values.yaml"))) {
            values = keys(new Yaml().load(file));
        }
        values.removeIf(value -> value.startsWith("postgresql.")); // read by the subchart
        assertThat(values).contains("image.tag").allSatisfy(value -> {
            boolean used = false; // as itself, or within a block that is copied as a whole
            for (String part = value; !part.isEmpty() && !used;
                    part = part.contains(".") ? part.substring(0, part.lastIndexOf('.')) : "") {
                used = Pattern.compile("\\.Values\\." + Pattern.quote(part) + "(?![\\w.])").matcher(templates).find();
            }
            assertThat(used).as("%s in values.yaml", value).isTrue();
        });
    }

    // ── What the code reads ─────────────────────────────────────────────

    private static Map<String, byte[]> mainClasses() throws IOException {
        Map<String, byte[]> classes = new HashMap<>();
        for (Resource resource : new PathMatchingResourcePatternResolver()
                .getResources("classpath*:de/bsnsoft/megarepo/**/*.class")) {
            if (resource.getURL().getPath().contains("/classes/java/test/")) {
                continue;
            }
            byte[] bytes = resource.getContentAsByteArray();
            classes.put(new ClassReader(bytes).getClassName().replace('/', '.'), bytes);
        }
        return classes;
    }

    private static Set<String> placeholdersOf(Class<?> type) {
        Set<String> names = new HashSet<>();
        Consumer<Annotation> read = annotation -> {
            if (annotation instanceof Value value) {
                Matcher placeholder = Pattern.compile("\\$\\{([a-z][a-z0-9.-]*)").matcher(value.value());
                while (placeholder.find()) {
                    names.add(placeholder.group(1));
                }
            } else if (annotation instanceof ConditionalOnProperty condition) {
                String prefix = condition.prefix().isEmpty() ? "" : condition.prefix() + ".";
                Stream.concat(Arrays.stream(condition.name()), Arrays.stream(condition.value()))
                        .forEach(name -> names.add(prefix + name));
            }
        };
        Stream.of(Stream.of(type), Arrays.stream(type.getDeclaredFields()), Arrays.stream(type.getDeclaredMethods()))
                .flatMap(elements -> elements)
                .map(AnnotatedElement.class::cast)
                .flatMap(element -> Arrays.stream(element.getAnnotations()))
                .forEach(read);
        Stream.<Executable>concat(
                        Arrays.stream(type.getDeclaredConstructors()), Arrays.stream(type.getDeclaredMethods()))
                .flatMap(executable -> Arrays.stream(executable.getParameterAnnotations()))
                .flatMap(Arrays::stream)
                .forEach(read);
        return names;
    }

    private static void collectComponents(Class<?> type, String prefix, Usage usage) {
        Set<String> readFields = usage.fieldsReadThroughMethodsOf(type);
        for (RecordComponent component : type.getRecordComponents()) {
            String name = prefix + "." + component.getName().replaceAll("([A-Z])", "-$1").toLowerCase(Locale.ROOT);
            if (component.getType().isRecord() && component.getType().getName().startsWith("de.bsnsoft.")) {
                collectComponents(component.getType(), name, usage);
            } else if (readFields.contains(component.getName())) {
                READ.add(name);
            } else {
                BOUND_BUT_NOT_READ.add(name);
            }
        }
    }

    /** Which methods call which, and which fields they read, from the bytecode. */
    private static final class Usage {

        private final Map<String, Set<String>> callsFrom = new HashMap<>();
        private final Map<String, Set<String>> readsFrom = new HashMap<>();
        private final Map<String, Set<String>> calledFromOutside = new HashMap<>();

        Usage(Map<String, byte[]> classes) {
            classes.forEach((name, bytes) -> {
                String owner = name.replace('.', '/');
                new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
                    @Override
                    public MethodVisitor visitMethod(
                            int access, String method, String descriptor, String signature, String[] exceptions) {
                        String from = owner + "." + method;
                        return new MethodVisitor(Opcodes.ASM9) {
                            @Override
                            public void visitMethodInsn(int code, String to, String called, String d, boolean i) {
                                call(from, owner, to, called);
                            }

                            @Override
                            public void visitInvokeDynamicInsn(String n, String d, Handle bootstrap, Object... args) {
                                // toString, equals and hashCode of a record read every field; that is no use.
                                if (bootstrap.getOwner().equals("java/lang/runtime/ObjectMethods")) {
                                    return;
                                }
                                for (Object argument : args) {
                                    if (argument instanceof Handle handle) {
                                        call(from, owner, handle.getOwner(), handle.getName());
                                    }
                                }
                            }

                            @Override
                            public void visitFieldInsn(int code, String to, String field, String d) {
                                if (code == Opcodes.GETFIELD && to.equals(owner)) {
                                    readsFrom.computeIfAbsent(from, key -> new HashSet<>()).add(field);
                                }
                            }
                        };
                    }
                }, ClassReader.SKIP_DEBUG);
            });
        }

        private void call(String from, String fromClass, String toClass, String method) {
            callsFrom.computeIfAbsent(from, key -> new HashSet<>()).add(toClass + "." + method);
            if (!fromClass.equals(toClass)) {
                calledFromOutside.computeIfAbsent(toClass, key -> new HashSet<>()).add(toClass + "." + method);
            }
        }

        /** Neither called by the application nor by a framework through a supertype or an annotation. */
        Set<String> uncalledMethodsOf(Class<?> type) {
            Set<String> called = new HashSet<>();
            callsFrom.values().forEach(called::addAll);
            Set<String> uncalled = new TreeSet<>();
            for (Method method : type.getDeclaredMethods()) {
                if (!method.isSynthetic() && method.getAnnotations().length == 0 && !isInherited(type, method)
                        && !called.contains(Type.getInternalName(type) + "." + method.getName())) {
                    uncalled.add(type.getSimpleName() + "." + method.getName());
                }
            }
            return uncalled;
        }

        private static boolean isInherited(Class<?> type, Method method) {
            return Stream.concat(Stream.ofNullable(type.getSuperclass()), Arrays.stream(type.getInterfaces()))
                    .anyMatch(parent -> Arrays.stream(parent.getDeclaredMethods())
                                    .anyMatch(inherited -> inherited.getName().equals(method.getName())
                                            && inherited.getParameterCount() == method.getParameterCount())
                            || isInherited(parent, method));
        }

        /** The fields behind every method that another class calls, directly or on the way. */
        Set<String> fieldsReadThroughMethodsOf(Class<?> type) {
            String owner = Type.getInternalName(type);
            Deque<String> open = new ArrayDeque<>(calledFromOutside.getOrDefault(owner, Set.of()));
            Set<String> seen = new HashSet<>(open);
            Set<String> fields = new HashSet<>();
            while (!open.isEmpty()) {
                String method = open.pop();
                fields.addAll(readsFrom.getOrDefault(method, Set.of()));
                callsFrom.getOrDefault(method, Set.of()).stream()
                        .filter(called -> called.startsWith(owner + "."))
                        .filter(seen::add)
                        .forEach(open::push);
            }
            return fields;
        }
    }

    // ── What is offered ─────────────────────────────────────────────────

    /** Those that neither MegaRepo reads nor Spring Boot declares. */
    private static Set<String> unknown(Set<String> names) throws IOException {
        Set<String> declared = declaredBySpringBoot();
        Set<String> unknown = new TreeSet<>();
        for (String name : names) {
            boolean known = name.startsWith("megarepo.")
                    // "megarepo.outbound-proxy" in a sentence stands for everything below it
                    ? READ.stream().anyMatch(read -> read.equals(name) || read.startsWith(name + "."))
                    : declared.stream().anyMatch(d -> d.equals(name) || name.startsWith(d + "."));
            if (!known) {
                unknown.add(name);
            }
        }
        return unknown;
    }

    private static Set<String> declaredBySpringBoot() throws IOException {
        Set<String> names = new HashSet<>();
        ObjectMapper json = new ObjectMapper();
        for (URL file : Collections.list(SettingsInUseTest.class.getClassLoader()
                .getResources("META-INF/spring-configuration-metadata.json"))) {
            for (JsonNode property : json.readTree(file).get("properties")) {
                if (!"error".equals(property.path("deprecation").path("level").asText())) {
                    names.add(property.get("name").asText());
                }
            }
        }
        assertThat(names).contains("server.port");
        return names;
    }

    /** The keys of a YAML block, if it is one that MegaRepo would read. */
    private static Set<String> keysOfSpringConfiguration(String yaml) {
        if (!Pattern.compile("(?m)^(megarepo|spring|server|management|springdoc):").matcher(yaml).find()) {
            return Set.of();
        }
        return keys(new Yaml().load(yaml));
    }

    private static Set<String> keys(Map<String, Object> yaml) {
        Set<String> keys = new TreeSet<>();
        yaml.forEach((key, value) -> {
            if (value instanceof Map<?, ?> nested && !nested.isEmpty()) {
                @SuppressWarnings("unchecked")
                Map<String, Object> below = (Map<String, Object>) nested;
                keys(below).forEach(name -> keys.add(key + "." + name));
            } else {
                keys.add(key);
            }
        });
        return keys;
    }

    /** Variables of the Compose files and of application.yml, such as {@code ${MEGAREPO_PORT:-8080}}. */
    private static Set<String> composeVariables() throws IOException {
        Set<String> variables = new HashSet<>();
        for (String file : List.of("docker-compose.prod.yml", "app/docker-compose.yml",
                "app/megarepo-app/src/main/resources/application.yml")) {
            Pattern.compile("\\$\\{([A-Z0-9_]+)").matcher(Files.readString(ROOT.resolve(file)))
                    .results().forEach(match -> variables.add(match.group(1)));
        }
        return variables;
    }

    /** {@code MEGAREPO_DATA_DIRECTORY} and {@code megarepo.data-directory} are the same setting. */
    private static String squash(String name) {
        return name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }
}
