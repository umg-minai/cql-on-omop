package de.umg.minai.cqlonomop.terminology;

import de.umg.minai.cqlonomop.engine.CodeSystems;
import de.umg.minai.cqlonomop.terminology.model.*;
import de.umg.minai.cqlonomop.terminology.model.Code;
import org.cqframework.cql.elm.visiting.BaseElmVisitor;
import org.hl7.elm.r1.*;
import org.hl7.elm.r1.Date;

import java.util.*;
import java.util.List;

public class DependencyGraph {

    private static class Context {

        public String library;

        public Library.Includes includes;

        public Definition definition = null;

        public Context(final Library library) {
            this.library = library.getIdentifier().getId();
            this.includes = library.getIncludes();
        }

    }

    private static class BasicVisitor extends BaseElmVisitor<Object, Context> {

        public Object visitCodeSystemDef(final CodeSystemDef element, final Context context) {
            return null;
        }

        public Object visitCodeDef(final CodeDef element, final Context context) {
            return null;
        }

        public Object visitConceptDef(final ConceptDef element, final Context context) {
            return null;
        }

        @Override
        public Object visitExpression(final org.hl7.elm.r1.Expression element, final Context context) {
            // Expression types that are missing in the superclass.
            if (element instanceof Retrieve retrieve) {
                return visitRetrieve(retrieve, context);
            } else if (element instanceof CalculateAgeAt calculateAgeAt) {
                return visitCalculateAgeAt(calculateAgeAt, context);
            } else if (element instanceof ConceptRef conceptRef) {
                return visitConceptRef(conceptRef, context);
            } else if (element instanceof CodeRef codeRef) {
                return visitCodeRef(codeRef, context);
            } else if (element instanceof Quantity quantity) {
                return visitQuantity(quantity, context);
            } else {
                return super.visitExpression(element, context);
            }
        }

        protected Object visitRetrieve(final Retrieve element, final Context context) {
            final var id = element.getId();
            if (id != null) {
                visitExpression(id, context);
            }
            final var codes = element.getCodes();
            if (codes != null) {
                visitExpression(codes, context);
            }
            return null;
        }

        protected Object visitCalculateAgeAt(final CalculateAgeAt element, final Context context) {
            return null;
        }

        protected Object visitConceptRef(final ConceptRef element, final Context context) { return null; }

        protected Object visitCodeRef(final CodeRef element, final Context context) { return null; }

        protected Object visitQuantity(final Quantity quantity, final Context context) {
            return null;
        }

        @Override
        public Object visitDateTime(final DateTime elm, final Context context) {
            return null;
        }

        @Override
        public Object visitDate(final Date elm, final Context context) {
            return null;
        }

    }

    private static class DefinitionsVisitor extends BasicVisitor {

        private final Map<QualifiedName, Definition> definitions;

        public Map<QualifiedName, Definition> definitions() {
            return this.definitions;
        }

        public DefinitionsVisitor(final Map<QualifiedName, Definition> definitions) {
            this.definitions = definitions;
        }

        private Definition addDefinition(final Definition definition) {
            this.definitions.put(definition.name(), definition);
            return definition;
        }

        @Override
        public Object visitCodeSystemDef(final CodeSystemDef element, final Context context) {
            final var sourceLocation = getSourceLocation(context.library, element);
            return addDefinition(new CodeSystemDefinition(sourceLocation, context.library, element.getName(), element.getId()));
        }

        @Override
        public Object visitCodeDef(final CodeDef element, final Context context) {
            final var sourceLocation = getSourceLocation(context.library, element);
            return addDefinition(new CodeDefinition(sourceLocation, context.library, element.getName()));
        }

        @Override
        public Object visitConceptDef(final ConceptDef element, final Context context) {
            final var sourceLocation = getSourceLocation(context.library, element);
            return addDefinition(new ConceptDefinition(sourceLocation, context.library, element.getName()));
        }

        @Override
        public Object visitExpressionDef(final ExpressionDef element, final Context context) {
            if (!(element instanceof FunctionDef)) {
                final var sourceLocation = getSourceLocation(context.library, element);
                final var definition = new de.umg.minai.cqlonomop.terminology.model.Expression(sourceLocation, context.library, element.getName());
                addDefinition(definition);
            }
            return super.visitExpressionDef(element, context);
        }

        @Override
        public Object visitFunctionDef(final FunctionDef element, final Context context) {
            final var sourceLocation = getSourceLocation(context.library, element);
            final var definition = new Function(sourceLocation, context.library, element.getName());
            addDefinition(definition);
            return super.visitFunctionDef(element, context);
        }

    }

    private static class ReferencesVisitor extends BasicVisitor {

        private final Map<QualifiedName, Definition> definitions;

        private final List<Reference> references;

        private final Map<Code, UsedCode> usedCodes;

        public ReferencesVisitor(final Map<QualifiedName, Definition> definitions,
                                 final List<Reference> references,
                                 final Map<Code, UsedCode> usedCodes) {
            this.definitions = definitions;
            this.references = references;
            this.usedCodes = usedCodes;
        }

        public Collection<Reference> references() {
            return this.references;
        }

        private Definition findDefinition(final String library, final String name) {
            return definitions.get(new QualifiedName(library, name));
        }

        private Reference registerReference(final Definition from, final Referencable to) {
            final var reference = new Reference(from, to);
            to.addReferencedBy(reference);
            from.addReference(reference);
            this.references.add(reference);
            return reference;
        }

        private Reference addReference(final Definition from,
                                       final String toLibraryDesignator,
                                       final String toName,
                                       final Context context) {
            final var toLibrary = toLibraryDesignator != null
                    ? context.includes.getDef().stream()
                    .filter(includeDef -> includeDef.getLocalIdentifier().equals(toLibraryDesignator))
                    .findFirst()
                    .map(IncludeDef::getPath)
                    .orElse(null)
                    : context.library;
            final var to = findDefinition(toLibrary, toName);
            if (to == null) {
                throw new RuntimeException(String.format("Could not resolve reference to %s.%s in library %s",
                        toLibraryDesignator, toName, context.library));
            }
            return registerReference(from, to);
        }

        @Override
        public Object visitCodeDef(final CodeDef element, final Context context) {
            // Cannot fail since the first pass registered the entry for this element.
            final var definition = (CodeDefinition) findDefinition(context.library, element.getName());
            final var toLibraryName = element.getCodeSystem().getLibraryName();
            final var toName = element.getCodeSystem().getName();
            final var reference = addReference(definition, toLibraryName, toName, context);
            final CodeSystemDefinition codeSystem;
            if (reference.to() instanceof CodeSystemDefinition codeSystemDefinition) {
                codeSystem = codeSystemDefinition;
            } else {
                throw new RuntimeException(String.format("%s.%s should refer to a CodeSystemDefinition but refers to a %s",
                        toLibraryName, toName, reference.to().getClass().getSimpleName()));
            }
            // Throws for unknown codesystem URLs which should be the behavior we want at the moment.
            final var codeSystemResult = CodeSystems.resolveCodeSystem(codeSystem.url());
            // Ignore non-OMOPSV codesystems.
            if (codeSystemResult.id() == null) {
                final var code = new Code(element.getId(),
                                          CodeSystems.OMOP_CODESYSTEM_URI,
                                          codeSystemResult.hierarchical());
                final var usedCode = this.usedCodes.computeIfAbsent(code, UsedCode::new);
                registerReference(definition, usedCode);
            }
            return null;
        }

        @Override
        public Object visitConceptDef(final ConceptDef element, final Context context) {
            final var definition = (ConceptDefinition) findDefinition(context.library, element.getName());
            final var codes = element.getCode();
            if (codes != null) {
                for (var codeRef : codes) {
                    addReference(definition, codeRef.getLibraryName(), codeRef.getName(), context);
                }
            }
            return null;
        }

        @Override
        public Object visitExpressionDef(final ExpressionDef element, final Context context) {
            context.definition = findDefinition(context.library, element.getName());
            try {
                return super.visitExpressionDef(element, context);
            } finally {
                context.definition = null;
            }
        }

        @Override
        public Object visitExpressionRef(final ExpressionRef element, final Context context) {
            if (!(element instanceof FunctionRef)) {
                addReference(context.definition, element.getLibraryName(), element.getName(), context);
            }
            return super.visitExpressionRef(element, context);
        }

        @Override
        public Object visitFunctionRef(final FunctionRef element, final Context context) {
            addReference(context.definition, element.getLibraryName(), element.getName(), context);
            return super.visitFunctionRef(element, context);
        }

        @Override
        public Object visitConceptRef(final ConceptRef element, final Context context) {
            if (context.definition != null) {
                addReference(context.definition, element.getLibraryName(), element.getName(), context);
            } else {
                System.out.printf("Cannot register concept ref outside definition: %s\n", element.getName());
            }
            return super.visitConceptRef(element, context);
        }

        @Override
        public Object visitCodeRef(final CodeRef element, final Context context) {
            if (context.definition != null) {
                addReference(context.definition, element.getLibraryName(), element.getName(), context);
            } else {
                System.out.printf("Cannot register code ref outside definition: %s\n", element.getName());
            }
            return super.visitCodeRef(element, context);
        }

    }

    private final HashMap<QualifiedName, Definition> allDefinitions = new HashMap<>();

    private final List<Reference> allReferences = new ArrayList<>();

    private final Map<Code, UsedCode> usedCodes = new HashMap<>();

    private final Set<Definition> roots = new HashSet<>();

    public Map<Code, UsedCode> usedCodes() {
        return this.usedCodes;
    }

    public Set<Definition> roots() {
        return this.roots;
    }

    private static SourceLocation getSourceLocation(final String definingLibrary, final Element element) {
        if (!element.getTrackbacks().isEmpty()) {
            final var trackback = element.getTrackbacks().get(0);
            return new SourceLocation(definingLibrary,
                    trackback.getStartLine(),
                    trackback.getStartChar(),
                    trackback.getEndLine(),
                    trackback.getEndChar());
        } else {
            return null;
        }
    }

    private void visitLibrary(final Library library,
                              final Map<String, Library> libraries,
                              final BasicVisitor visitor,
                              final Set<VersionedIdentifier> seenLibraries) {
        final var identifier = library.getIdentifier();
        if (!seenLibraries.contains(identifier)) {
            seenLibraries.add(identifier);
            final var context = new Context(library);
            // Code systems
            final var codeSystems = library.getCodeSystems();
            if (codeSystems != null) {
                for (var codeSystem : codeSystems.getDef()) {
                    visitor.visitCodeSystemDef(codeSystem, context);
                }
            }
            // Codes
            final var codes = library.getCodes();
            if (codes != null) {
                for (var code : codes.getDef()) {
                    visitor.visitCodeDef(code, context);
                }
            }
            // Concepts
            final var concepts = library.getConcepts();
            if (concepts != null) {
                for (var concept : concepts.getDef()) {
                    visitor.visitConceptDef(concept, context);
                }
            }
            // Statements
            final var statements = library.getStatements();
            if (statements != null) {
                for (var statement : statements.getDef()) {
                    visitor.visitExpressionDef(statement, context);
                }
            }
            // Includes
            final var includes = library.getIncludes();
            if (includes != null) {
                for (var include : includes.getDef()) {
                    final var included = libraries.get(include.getPath());
                    visitLibrary(included, libraries, visitor, seenLibraries);
                }
            }
        }
    }

    public void processLibraries(final Collection<Library> rootLibraries,
                                 final Map<String, Library> allLibraries) {
        final var seenLibrariesForDefinitions = new HashSet<VersionedIdentifier>();
        final var seenLibrariesForReferences = new HashSet<VersionedIdentifier>();
        for (var library : rootLibraries) {
            // Register definitions
            final var definitionsVisitor = new DefinitionsVisitor(allDefinitions);
            visitLibrary(library, allLibraries, definitionsVisitor, seenLibrariesForDefinitions);
            // Register references
            final var referencesVisitor = new ReferencesVisitor(allDefinitions, allReferences, usedCodes);
            visitLibrary(library, allLibraries, referencesVisitor, seenLibrariesForReferences);
            // Find elements that are reachable from top-level definitions.
            final var statements = library.getStatements();
            if (statements != null) {
                for (var statement : statements.getDef()) {
                    if (!(statement instanceof FunctionDef)) {
                        final var name = statement.getName();
                        final var qualifiedName = new QualifiedName(library.getIdentifier().getId(), name);
                        final var definition = allDefinitions.get(qualifiedName);
                        roots.add(definition);
                    }
                }
            }
        }
    }

}
