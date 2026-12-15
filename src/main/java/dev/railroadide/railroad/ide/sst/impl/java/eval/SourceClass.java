package dev.railroadide.railroad.ide.sst.impl.java.eval;

import dev.railroadide.railroad.ide.sst.semantic.api.Symbol;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import dev.railroadide.railroad.ide.sst.syntax.api.SyntaxNode;

/**
 * A class, interface, enum or record declared in source, in the form the interpreter needs.
 */
public final class SourceClass {
    private final String name;
    private final Code code;
    private final @Nullable SourceClass outer;
    private final boolean isStatic;
    private final boolean anonymous;
    private @Nullable String superclass;
    private final List<String> interfaces = new ArrayList<>();
    private final Map<String, Field> fields = new LinkedHashMap<>();
    private final List<Field> constants = new ArrayList<>();
    private final List<Field> components = new ArrayList<>();
    private final List<Method> methods = new ArrayList<>();
    private final List<Method> constructors = new ArrayList<>();
    private final List<Code> initializers = new ArrayList<>();
    private final List<Code> staticInitializers = new ArrayList<>();
    private final List<SourceClass> nested = new ArrayList<>();
    private @Nullable List<SourceClass> ancestors;

    /**
     * Reads a declaration.
     *
     * @param name qualified name with dots between nested types
     * @param code declaration, or the body of an anonymous class
     * @param outer class around it, or null for a top-level class
     * @param supertype class or interface an anonymous class is made from, otherwise null
     */
    public SourceClass(String name, Code code, @Nullable SourceClass outer, @Nullable String supertype) {
        this.name = name;
        this.code = code;
        this.outer = outer;
        anonymous = code.kind().equals("ANONYMOUS_CLASS_BODY");
        isStatic = outer == null || !anonymous && (code.has("TOKEN_STATIC_KEYWORD")
            || !code.kind().equals("CLASS_DECLARATION") || outer.code.kind().equals("INTERFACE_DECLARATION"));
        superclass = supertype;
        for (Code part : code.nodes()) {
            switch (part.kind()) {
                case "EXTENDS_CLAUSE", "IMPLEMENTS_CLAUSE" -> {
                    List<String> types = part.nodes().stream().map(Code::type).filter(Objects::nonNull).toList();
                    if (part.kind().equals("EXTENDS_CLAUSE") && code.kind().equals("CLASS_DECLARATION")) {
                        superclass = types.isEmpty() ? null : types.getFirst();
                    } else {
                        interfaces.addAll(types);
                    }
                }

                case "RECORD_HEADER" -> part.nodes().forEach(component -> components
                    .add(declare(component, typeOf(component), false, null)));
                case "CLASS_BODY", "INTERFACE_BODY", "ENUM_BODY", "RECORD_BODY" -> readMembers(part);
                default -> {
                }
            }
        }

        if (anonymous) {
            readMembers(code);
        }
    }

    private void readMembers(Code body) {
        for (Code member : body.nodes()) {
            switch (member.kind()) {
                case "FIELD_DECLARATION" -> {
                    boolean shared = member.has("TOKEN_STATIC_KEYWORD")
                        || code.kind().equals("INTERFACE_DECLARATION");
                    Code type = member.first("TYPE_REFERENCE");
                    for (Code part : member.nodes()) {
                        if (part.kind().equals("VARIABLE_DECLARATOR")) {
                            declare(part, dimensions(declaredType(type), part), shared,
                                initializer(part));
                            (shared ? staticInitializers : initializers).add(part);
                        }
                    }
                }

                case "ENUM_CONSTANT" -> {
                    constants.add(declare(member, name, true, member));
                    staticInitializers.add(member);
                }

                case "METHOD_DECLARATION" -> methods.add(new Method(this, member));
                case "CONSTRUCTOR_DECLARATION", "RECORD_COMPACT_CONSTRUCTOR" ->
                    constructors.add(new Method(this, member));
                case "INSTANCE_INITIALIZER" -> initializers.add(member);
                case "STATIC_INITIALIZER" -> staticInitializers.add(member);
                case "CLASS_DECLARATION", "INTERFACE_DECLARATION", "ENUM_DECLARATION", "RECORD_DECLARATION" ->
                    nested.add(new SourceClass(name + "." + member.name(), member, this, null));
                default -> {
                }
            }
        }
    }

    private Field declare(Code declaration, @Nullable String type, boolean shared, @Nullable Code initializer) {
        var field = new Field(this, declaration, type, shared, initializer);
        fields.put(field.name(), field);
        return field;
    }

    /**
     * Returns the expression a variable starts with.
     *
     * @param declarator variable declaration
     * @return expression, or null when there is none
     */
    public static @Nullable Code initializer(Code declarator) {
        Code last = declarator.nodes().isEmpty() ? null : declarator.nodes().getLast();
        return last == null || last.kind().equals("ARRAY_DIMENSION") ? null : last;
    }

    /**
     * Adds the array brackets written after a variable's name to its type.
     *
     * @param type type written before the name
     * @param declarator variable declaration
     * @return full type, or null when the type isn't known
     */
    public static @Nullable String dimensions(@Nullable String type, Code declarator) {
        long count = declarator.nodes().stream().filter(part -> part.kind().equals("ARRAY_DIMENSION")).count();
        return type == null ? null : type + "[]".repeat((int) count);
    }

    /**
     * The first bound supplies a type variable's erasure when checking overloads and packing varargs.
     * An unbounded variable stays open so the caller can supply its target type.
     */
    public static @Nullable String declaredType(@Nullable Code reference) {
        if (reference == null || reference.type() != null)
            return reference == null ? null : reference.type();

        String name = reference.text();
        for (SyntaxNode node = reference.node().parent().orElse(null); node != null; node = node.parent()
            .orElse(null)) {
            var owner = new Code(reference.unit(), node);
            if (!SourceClasses.isDeclaration(owner) && !owner.kind().equals("METHOD_DECLARATION")
                && !owner.kind().equals("CONSTRUCTOR_DECLARATION"))
                continue;

            Code parameters = owner.first("TYPE_PARAMETERS");
            if (parameters == null)
                continue;

            for (Code parameter : parameters.nodes()) {
                if (parameter.name().equals(name)) {
                    Code bound = parameter.first("TYPE_BOUND");
                    if (bound == null || bound.nodes().isEmpty())
                        return null;

                    return bound.nodes().getFirst().type();
                }
            }
        }

        return null;
    }

    /**
     * Returns the declared type of a parameter or record component.
     *
     * @param parameter declaration
     * @return type name, or null when it isn't written or is a type variable
     */
    public static @Nullable String typeOf(Code parameter) {
        Code reference = parameter.first("TYPE_REFERENCE");
        String type = declaredType(reference);
        if (parameter.has("TOKEN_ELLIPSIS"))
            return (type == null ? "java.lang.Object" : type) + "[]";

        return dimensions(type, parameter);
    }

    /**
     * Returns the qualified name.
     *
     * @return name with dots between nested types
     */
    public String name() {
        return name;
    }

    /**
     * Returns the declaration.
     *
     * @return declaration, or the body of an anonymous class
     */
    public Code code() {
        return code;
    }

    /**
     * Returns the class this one is written in.
     *
     * @return surrounding class, or null for a top-level class
     */
    public @Nullable SourceClass outer() {
        return outer;
    }

    /**
     * Returns whether objects of this class exist without an object of the surrounding class.
     *
     * @return whether the class is static
     */
    public boolean isStatic() {
        return isStatic;
    }

    /**
     * Returns whether this class is written as part of an expression.
     *
     * @return whether it is anonymous
     */
    public boolean isAnonymous() {
        return anonymous;
    }

    /**
     * Returns whether this is an enum.
     *
     * @return whether it is an enum
     */
    public boolean isEnum() {
        return code.kind().equals("ENUM_DECLARATION");
    }

    /**
     * Returns whether this is a record.
     *
     * @return whether it is a record
     */
    public boolean isRecord() {
        return code.kind().equals("RECORD_DECLARATION");
    }

    /**
     * Returns the class this one extends. For an anonymous class, that may also be an interface.
     *
     * @return qualified name, or null when none is written
     */
    public @Nullable String superclass() {
        return superclass;
    }

    /**
     * Returns the interfaces this type implements or extends.
     *
     * @return qualified names
     */
    public List<String> interfaces() {
        return interfaces;
    }

    /**
     * Returns whether this is an interface.
     *
     * @return whether it is an interface
     */
    public boolean isInterface() {
        return code.kind().equals("INTERFACE_DECLARATION");
    }

    /**
     * Returns the fields declared here, enum constants and record components included.
     *
     * @return fields by name
     */
    public Map<String, Field> fields() {
        return fields;
    }

    /**
     * Returns the enum constants.
     *
     * @return constants in order
     */
    public List<Field> constants() {
        return constants;
    }

    /**
     * Returns the record components.
     *
     * @return components in order
     */
    public List<Field> components() {
        return components;
    }

    /**
     * Returns whether the last record component takes any number of values.
     *
     * @return whether the record has variable arity
     */
    public boolean hasVarargsComponent() {
        Code header = code.first("RECORD_HEADER");
        return header != null && !header.nodes().isEmpty() && header.nodes().getLast().has("TOKEN_ELLIPSIS");
    }

    /**
     * Returns the methods declared here.
     *
     * @return methods
     */
    public List<Method> methods() {
        return methods;
    }

    /**
     * Returns the constructors declared here.
     *
     * @return constructors
     */
    public List<Method> constructors() {
        return constructors;
    }

    /**
     * Returns the fields and blocks that run for each new object.
     *
     * @return field declarations and initializer blocks in order
     */
    public List<Code> initializers() {
        return initializers;
    }

    /**
     * Returns enum constants, static field declarations and static blocks in source order.
     */
    public List<Code> staticInitializers() {
        return staticInitializers;
    }

    public List<Code> staticBlocks() {
        return staticInitializers.stream().filter(code -> code.kind().equals("STATIC_INITIALIZER")).toList();
    }

    /**
     * Returns the types declared inside this one.
     *
     * @return nested types
     */
    public List<SourceClass> nested() {
        return nested;
    }

    /**
     * Returns this class and everything it inherits from, as far as the source is available.
     *
     * @return superclasses from the nearest to the furthest, then interfaces, or null when not set yet
     */
    public @Nullable List<SourceClass> ancestors() {
        return ancestors;
    }

    /**
     * Sets this class and everything it inherits from.
     *
     * @param ancestors superclasses from the nearest to the furthest, then interfaces
     * @return the same list
     */
    public List<SourceClass> setAncestors(List<SourceClass> ancestors) {
        this.ancestors = ancestors;
        return ancestors;
    }

    @Override
    public String toString() {
        return name;
    }

    /**
     * A field, enum constant or record component. Static ones hold their value here.
     */
    public static final class Field {
        private final SourceClass owner;
        private final Code declaration;
        private final String name;
        private final @Nullable String type;
        private final boolean isStatic;
        private final @Nullable Code initializer;
        private @Nullable Object value;
        private boolean ready;

        private Field(
            SourceClass owner,
            Code declaration,
            @Nullable String type,
            boolean isStatic,
            @Nullable Code initializer
        ) {
            this.owner = owner;
            this.declaration = declaration;
            this.name = declaration.name();
            this.type = type;
            this.isStatic = isStatic;
            this.initializer = initializer;
        }

        public Code declaration() {
            return declaration;
        }

        public boolean isFinal() {
            return owner.isInterface() || owner.constants.contains(this) || owner.components.contains(this)
                || declaration.node().parent()
                    .map(node -> new Code(declaration.unit(), node).has("TOKEN_FINAL_KEYWORD")).orElse(false);
        }

        /**
         * Returns the class that declares the field.
         *
         * @return declaring class
         */
        public SourceClass owner() {
            return owner;
        }

        /**
         * Returns the field's name.
         *
         * @return name
         */
        public String name() {
            return name;
        }

        /**
         * Returns the declared type.
         *
         * @return type name, or null for a type variable
         */
        public @Nullable String type() {
            return type;
        }

        /**
         * Returns whether the class holds the value, not each object.
         *
         * @return whether the field is static
         */
        public boolean isStatic() {
            return isStatic;
        }

        /**
         * Returns the expression the field starts with, or the declaration of an enum constant.
         *
         * @return code, or null when there is none
         */
        public @Nullable Code initializer() {
            return initializer;
        }

        /**
         * Returns the value of a static field.
         *
         * @return value, only meaningful when {@link #isReady()}
         */
        public @Nullable Object value() {
            return value;
        }

        /**
         * Returns whether a static field has been given its value.
         *
         * @return whether the value is set
         */
        public boolean isReady() {
            return ready;
        }

        /**
         * Sets the value of a static field.
         *
         * @param value new value
         */
        public void set(@Nullable Object value) {
            this.value = value;
            ready = true;
        }

        /**
         * Forgets the value, so it is worked out again when needed.
         */
        public void reset() {
            value = null;
            ready = false;
        }
    }

    /**
     * A parameter of a method or constructor.
     *
     * @param name parameter name
     * @param type type name, or null for a type variable
     */
    public record Parameter(String name, @Nullable String type) {
    }

    /**
     * A method or constructor.
     */
    public static final class Method {
        private final SourceClass owner;
        private final Code code;
        private final List<Parameter> parameters;
        private final boolean varargs;
        private final boolean isStatic;

        private Method(SourceClass owner, Code code) {
            this.owner = owner;
            this.code = code;
            Code list = code.first("PARAMETER_LIST");
            if (list == null) {
                parameters = owner.components.stream().map(field -> new Parameter(field.name(), field.type())).toList();
                varargs = owner.hasVarargsComponent();
            } else {
                parameters = parameters(list);
                varargs = !list.nodes().isEmpty() && list.nodes().getLast().has("TOKEN_ELLIPSIS");
            }

            isStatic = code.has("TOKEN_STATIC_KEYWORD");
        }

        /**
         * Reads a parameter list.
         *
         * @param list parameter list
         * @return parameters in order
         */
        public static List<Parameter> parameters(Code list) {
            return list.nodes().stream().filter(part -> part.kind().equals("PARAMETER"))
                .map(part -> new Parameter(part.name(), typeOf(part))).toList();
        }

        /**
         * Returns the class that declares the method.
         *
         * @return declaring class
         */
        public SourceClass owner() {
            return owner;
        }

        /**
         * Returns the method's name.
         *
         * @return name
         */
        public String name() {
            return code.name();
        }

        /**
         * Returns the declaration.
         *
         * @return declaration
         */
        public Code code() {
            return code;
        }

        /**
         * Returns the parameters.
         *
         * @return parameters in order
         */
        public List<Parameter> parameters() {
            return parameters;
        }

        /**
         * Returns whether the last parameter takes any number of arguments.
         *
         * @return whether the method has variable arity
         */
        public boolean isVarargs() {
            return varargs;
        }

        /**
         * Returns whether the method runs without an object.
         *
         * @return whether it is static
         */
        public boolean isStatic() {
            return isStatic;
        }

        /**
         * Returns whether this is a record constructor without a parameter list.
         *
         * @return whether it is compact
         */
        public boolean isCompact() {
            return code.kind().equals("RECORD_COMPACT_CONSTRUCTOR");
        }

        /**
         * Returns the code that runs.
         *
         * @return body, or null for an abstract or native method
         */
        public @Nullable Code body() {
            return code.first("BLOCK");
        }

        /**
         * Returns the declared result type.
         *
         * @return type name, or null for a type variable
         */
        public @Nullable String returnType() {
            return declaredType(code.first("TYPE_REFERENCE"));
        }

        @Override
        public String toString() {
            return owner + "#" + name();
        }
    }

    /**
     * What a call refers to, as far as the analyzer could tell.
     *
     * @param owner class that declares the method, or null when it isn't known
     * @param name method name
     * @param parameters declared parameter types, or null when they aren't known; a type variable gives a null element
     */
    public record Signature(@Nullable String owner, String name, @Nullable List<@Nullable String> parameters) {
        /**
         * Reads the signature from the symbol of a call.
         *
         * @param unit file of the call
         * @param symbol resolved method or constructor, or null when it couldn't be resolved
         * @param fallback method name to use without a symbol
         * @return signature
         */
        public static Signature of(SourceUnit unit, @Nullable Symbol symbol, String fallback) {
            String qualified = symbol == null ? null : symbol.qualifiedName().orElse(null);
            int separator = qualified == null ? -1 : qualified.indexOf('#');
            if (separator < 0)
                return new Signature(null, fallback, null);

            String owner = qualified.substring(0, separator);
            int open = qualified.indexOf('(', separator);
            if (open < 0) {
                Code declaration = symbol.declaration().map(node -> new Code(unit, node)).orElse(null);
                Code list = declaration == null ? null : declaration.first("PARAMETER_LIST");
                return new Signature(owner, fallback, list == null
                    ? null
                    : Method.parameters(list).stream()
                        .map(Parameter::type).toList());
            }

            List<String> parameters = new ArrayList<>();
            int depth = 0;
            int start = open + 1;
            int end = qualified.lastIndexOf(')');
            for (int index = start; index <= end; index++) {
                char character = qualified.charAt(index);
                if (character == '<') {
                    depth++;
                } else if (character == '>') {
                    depth--;
                } else if (depth == 0 && (character == ',' || index == end)) {
                    if (index > start) {
                        parameters.add(erase(qualified.substring(start, index)));
                    }

                    start = index + 1;
                }
            }

            return new Signature(owner, fallback, parameters);
        }

        private static String erase(String type) {
            String text = type.strip().replace("...", "[]");
            int arguments = text.indexOf('<');
            return arguments < 0 ? text : text.substring(0, arguments) + text.substring(text.lastIndexOf('>') + 1);
        }
    }
}
