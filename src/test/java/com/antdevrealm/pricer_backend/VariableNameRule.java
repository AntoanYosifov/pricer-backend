package com.antdevrealm.pricer_backend;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ParserConfiguration.LanguageLevel;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.ImportDeclaration;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.FieldDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.RecordDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.LambdaExpr;
import com.github.javaparser.ast.expr.TypePatternExpr;
import com.github.javaparser.ast.expr.VariableDeclarationExpr;
import com.github.javaparser.ast.stmt.CatchClause;
import com.github.javaparser.ast.type.ArrayType;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import com.github.javaparser.ast.type.Type;
import com.github.javaparser.ast.type.UnknownType;
import com.github.javaparser.ast.type.VarType;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/** Reads source, not bytecode: compiled classes keep no local variable names. */
final class VariableNameRule {

    private static final String ROOT_PACKAGE = "com.antdevrealm.pricer_backend";
    private static final Set<String> COLLECTIONS = Set.of("List", "Set", "Collection", "Iterable", "Queue", "Deque",
            "Stream", "SortedSet", "NavigableSet", "ArrayList", "LinkedList", "HashSet", "LinkedHashSet", "TreeSet",
            "ArrayDeque");
    private static final Set<String> MAPS = Set.of("Map", "HashMap", "LinkedHashMap", "TreeMap", "SortedMap",
            "NavigableMap", "EnumMap", "ConcurrentMap", "ConcurrentHashMap");

    private enum Form { SINGULAR, PLURAL, MAP }

    private record Expectation(String baseName, Form form) {
    }

    private final List<CompilationUnit> compilationUnits;
    private final Map<String, Set<String>> baseNamesBySimpleName = new HashMap<>();
    private final Set<String> baseNames = new HashSet<>();
    private final Map<String, String> enclosingBaseNameByBaseName = new HashMap<>();
    private final List<String> violations = new ArrayList<>();

    private VariableNameRule(List<CompilationUnit> compilationUnits) {
        this.compilationUnits = compilationUnits;
        compilationUnits.forEach(compilationUnit -> compilationUnit.findAll(TypeDeclaration.class).forEach(type -> {
            String baseName = baseNameOf(type);
            baseNames.add(baseName);
            type.getParentNode()
                    .filter(TypeDeclaration.class::isInstance)
                    .map(parent -> baseNameOf((TypeDeclaration<?>) parent))
                    .ifPresent(enclosing -> enclosingBaseNameByBaseName.put(baseName, enclosing));
            baseNamesBySimpleName.computeIfAbsent(type.getNameAsString(), simpleName -> new HashSet<>()).add(baseName);
        }));
    }

    static List<String> violationsIn(Path sourceRoot) throws IOException {
        List<CompilationUnit> compilationUnits = new ArrayList<>();
        try (Stream<Path> paths = Files.walk(sourceRoot)) {
            for (Path path : paths.filter(path -> path.toString().endsWith(".java")).sorted().toList()) {
                compilationUnits.add(parse(parser().parse(path), path.toString()));
            }
        }
        return new VariableNameRule(compilationUnits).check();
    }

    static List<String> violationsIn(String... sources) {
        List<CompilationUnit> compilationUnits = new ArrayList<>();
        for (String source : sources) {
            compilationUnits.add(parse(parser().parse(source), source));
        }
        return new VariableNameRule(compilationUnits).check();
    }

    private static JavaParser parser() {
        return new JavaParser(new ParserConfiguration().setLanguageLevel(LanguageLevel.JAVA_21));
    }

    private static CompilationUnit parse(ParseResult<CompilationUnit> result, String origin) {
        return result.getResult()
                .filter(compilationUnit -> result.isSuccessful())
                .orElseThrow(() -> new IllegalStateException("cannot parse " + origin + ": " + result.getProblems()));
    }

    private List<String> check() {
        for (CompilationUnit compilationUnit : compilationUnits) {
            compilationUnit.findAll(FieldDeclaration.class).stream()
                    .filter(field -> !(field.isStatic() && field.isFinal()))
                    .filter(field -> !isInEntity(field))
                    .forEach(field -> field.getVariables().forEach(variable -> checkDeclarator(variable, compilationUnit)));
            compilationUnit.findAll(VariableDeclarationExpr.class).forEach(declaration ->
                    declaration.getVariables().forEach(variable -> checkDeclarator(variable, compilationUnit)));
            compilationUnit.findAll(Parameter.class).forEach(parameter -> checkParameter(parameter, compilationUnit));
            compilationUnit.findAll(TypePatternExpr.class).forEach(pattern ->
                    check(pattern, pattern.getType(), pattern.getNameAsString(), compilationUnit));
        }
        return violations;
    }

    private void checkDeclarator(VariableDeclarator variable, CompilationUnit compilationUnit) {
        check(variable, variable.getType(), variable.getNameAsString(), compilationUnit);
    }

    private void checkParameter(Parameter parameter, CompilationUnit compilationUnit) {
        Optional<Node> parent = parameter.getParentNode();
        if (parent.filter(node -> node instanceof RecordDeclaration || node instanceof CatchClause).isPresent()) {
            return;
        }
        if (parent.filter(LambdaExpr.class::isInstance).isPresent() && parameter.getType() instanceof UnknownType) {
            return;
        }
        Type type = parameter.isVarArgs() ? new ArrayType(parameter.getType()) : parameter.getType();
        check(parameter, type, parameter.getNameAsString(), compilationUnit);
    }

    private void check(Node node, Type type, String name, CompilationUnit compilationUnit) {
        if (type instanceof VarType) {
            violations.add(location(node, compilationUnit) + " var " + name
                    + ": write the type, so the name can be checked against it");
            return;
        }
        expectationFor(type, node, compilationUnit).ifPresent(expectation -> {
            if (!matches(name, expectation)) {
                violations.add(location(node, compilationUnit) + " " + name + " (" + type + "): " + advice(expectation));
            }
        });
    }

    private Optional<Expectation> expectationFor(Type type, Node node, CompilationUnit compilationUnit) {
        if (type instanceof ArrayType arrayType) {
            return ourBaseName(arrayType.getElementType(), node, compilationUnit)
                    .map(baseName -> new Expectation(baseName, Form.PLURAL));
        }
        if (!(type instanceof ClassOrInterfaceType classType)) {
            return Optional.empty();
        }
        List<Type> typeArguments = classType.getTypeArguments().map(List::copyOf).orElse(List.of());
        String name = classType.getNameAsString();
        if (COLLECTIONS.contains(name) && typeArguments.size() == 1) {
            return ourBaseName(typeArguments.getFirst(), node, compilationUnit)
                    .map(baseName -> new Expectation(baseName, Form.PLURAL));
        }
        if (MAPS.contains(name) && typeArguments.size() == 2) {
            return ourBaseName(typeArguments.get(1), node, compilationUnit)
                    .map(baseName -> new Expectation(baseName, Form.MAP));
        }
        if (name.equals("Optional") && typeArguments.size() == 1) {
            return ourBaseName(typeArguments.getFirst(), node, compilationUnit)
                    .map(baseName -> new Expectation(baseName, Form.SINGULAR));
        }
        return ourBaseName(type, node, compilationUnit).map(baseName -> new Expectation(baseName, Form.SINGULAR));
    }

    private Optional<String> ourBaseName(Type type, Node node, CompilationUnit compilationUnit) {
        return resolve(type, compilationUnit).map(baseName -> isInsideEnclosingTypeOf(baseName, node)
                ? ((ClassOrInterfaceType) type).getNameAsString()
                : baseName);
    }

    private boolean isInsideEnclosingTypeOf(String baseName, Node node) {
        String enclosing = enclosingBaseNameByBaseName.get(baseName);
        Optional<Node> ancestor = node.getParentNode();
        while (enclosing != null && ancestor.isPresent()) {
            if (ancestor.get() instanceof TypeDeclaration<?> type && baseNameOf(type).equals(enclosing)) {
                return true;
            }
            ancestor = ancestor.get().getParentNode();
        }
        return false;
    }

    private Optional<String> resolve(Type type, CompilationUnit compilationUnit) {
        if (!(type instanceof ClassOrInterfaceType classType)) {
            return Optional.empty();
        }
        if (classType.getScope().isPresent()) {
            String written = writtenTypeNames(classType);
            return baseNames.contains(written) ? Optional.of(written) : Optional.empty();
        }
        String simpleName = classType.getNameAsString();
        Set<String> candidates = baseNamesBySimpleName.getOrDefault(simpleName, Set.of());
        if (candidates.isEmpty() || importsForeignType(compilationUnit, simpleName)) {
            return Optional.empty();
        }
        if (candidates.size() == 1) {
            return Optional.of(candidates.iterator().next());
        }
        List<String> declaredHere = compilationUnit.findAll(TypeDeclaration.class).stream()
                .map(VariableNameRule::baseNameOf)
                .filter(candidates::contains)
                .toList();
        if (declaredHere.size() != 1) {
            throw new IllegalStateException("type " + simpleName + " is ambiguous between " + candidates
                    + ": write it qualified");
        }
        return Optional.of(declaredHere.getFirst());
    }

    private static String writtenTypeNames(ClassOrInterfaceType classType) {
        StringBuilder names = new StringBuilder(classType.getNameAsString());
        Optional<ClassOrInterfaceType> scope = classType.getScope();
        while (scope.isPresent() && Character.isUpperCase(scope.get().getNameAsString().charAt(0))) {
            names.insert(0, scope.get().getNameAsString());
            scope = scope.get().getScope();
        }
        return names.toString();
    }

    private static boolean importsForeignType(CompilationUnit compilationUnit, String simpleName) {
        return compilationUnit.getImports().stream()
                .filter(declaration -> !declaration.isAsterisk() && !declaration.isStatic())
                .map(ImportDeclaration::getNameAsString)
                .anyMatch(imported -> imported.endsWith("." + simpleName) && !imported.startsWith(ROOT_PACKAGE));
    }

    private static String baseNameOf(TypeDeclaration<?> type) {
        StringBuilder names = new StringBuilder(type.getNameAsString());
        Optional<Node> parent = type.getParentNode();
        while (parent.isPresent()) {
            if (parent.get() instanceof TypeDeclaration<?> enclosing) {
                names.insert(0, enclosing.getNameAsString());
            }
            parent = parent.get().getParentNode();
        }
        return names.toString();
    }

    private static boolean isInEntity(FieldDeclaration field) {
        return field.getParentNode()
                .filter(TypeDeclaration.class::isInstance)
                .map(TypeDeclaration.class::cast)
                .filter(type -> type.isAnnotationPresent("Entity"))
                .isPresent();
    }

    private static boolean matches(String name, Expectation expectation) {
        String expected = expectedName(expectation);
        return switch (expectation.form()) {
            case SINGULAR, PLURAL -> name.equals(decapitalize(expected))
                    || (name.endsWith(expected) && name.length() > expected.length());
            case MAP -> name.startsWith(decapitalize(expected)) || name.contains(expected);
        };
    }

    private static String advice(Expectation expectation) {
        String expected = expectedName(expectation);
        return switch (expectation.form()) {
            case SINGULAR, PLURAL -> "name it " + decapitalize(expected) + ", or add a prefix the context needs, e.g. "
                    + "saved" + expected;
            case MAP -> "its name must contain " + decapitalize(expected) + ", e.g. " + decapitalize(expected) + "ById";
        };
    }

    private static String expectedName(Expectation expectation) {
        String baseName = expectation.baseName().endsWith("Repository")
                ? expectation.baseName().substring(0, expectation.baseName().length() - "sitory".length())
                : expectation.baseName();
        return expectation.form() == Form.SINGULAR ? baseName : plural(baseName);
    }

    private static String plural(String name) {
        if (name.length() > 1 && name.endsWith("y") && "aeiou".indexOf(name.charAt(name.length() - 2)) < 0) {
            return name.substring(0, name.length() - 1) + "ies";
        }
        if (name.endsWith("s") || name.endsWith("x") || name.endsWith("ch") || name.endsWith("sh")) {
            return name + "es";
        }
        return name + "s";
    }

    private static String decapitalize(String name) {
        return Character.toLowerCase(name.charAt(0)) + name.substring(1);
    }

    private static String location(Node node, CompilationUnit compilationUnit) {
        String file = compilationUnit.getStorage()
                .map(storage -> storage.getFileName())
                .orElseGet(() -> compilationUnit.getPrimaryTypeName().orElse("source") + ".java");
        int line = node.getBegin().map(position -> position.line).orElse(0);
        return file + ":" + line;
    }
}
