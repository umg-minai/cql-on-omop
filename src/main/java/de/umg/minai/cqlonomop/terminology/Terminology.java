package de.umg.minai.cqlonomop.terminology;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import de.umg.minai.cqlonomop.commandline.CqlOptions;
import de.umg.minai.cqlonomop.commandline.DatabaseOptions;
import de.umg.minai.cqlonomop.commandline.DefaultValueProvider;
import de.umg.minai.cqlonomop.engine.CQLonOMOPEngine;
import de.umg.minai.cqlonomop.engine.Configuration;
import de.umg.minai.cqlonomop.engine.OMOPDataProvider;
import de.umg.minai.cqlonomop.terminal.DefaultTheme;
import de.umg.minai.cqlonomop.terminal.ErrorPresenter;
import de.umg.minai.cqlonomop.terminal.SourcePresenter;
import de.umg.minai.cqlonomop.terminal.Theme;
import de.umg.minai.cqlonomop.terminology.model.Definition;
import de.umg.minai.cqlonomop.terminology.model.SourceLocation;
import org.hl7.elm.r1.Library;
import org.hl7.elm.r1.VersionedIdentifier;
import org.jline.terminal.Terminal;
import org.jline.terminal.TerminalBuilder;
import org.opencds.cqf.cql.engine.data.DataProvider;
import picocli.CommandLine;
import picocli.CommandLine.ArgGroup;
import picocli.CommandLine.Command;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.stream.Collectors;

@Command(
        name = "terminology",
        description = """
                      Extract terminology information from the specified CQL libraries and output a JSON representation.
                      If connection parameters for an OMOP database are specified, additional information about the \
                      OMOP concepts used in the CQL libraries will be retrieved from the database.
                      """,
        defaultValueProvider = DefaultValueProvider.class,
        usageHelpAutoWidth = true
)
public class Terminology implements Callable<Integer> {

    @ArgGroup(validate = false, heading = "Database Options%n")
    private DatabaseOptions databaseOptions = new DatabaseOptions();

    @ArgGroup(validate = false, heading = "CQL Options%n")
    private CqlOptions cqlOptions;

    @CommandLine.Option(names = { "--resolve-concepts" },
                        description = """
                                      Controls whether to resolve OMOP concepts: if true, codes that refer to OMOP \
                                      concepts in "hierarchical" mode, are resolved to the set of descendant concepts.
                                      """)
    private boolean resolveConcepts  = false;

    @CommandLine.Parameters(
            arity = "1..*",
            description = """
                          The id or ids (without version) of CQL libraries from which terminology should be extracted.
                          For a library named NAME, a file named NAME.cql has to present in one of the directories \
                          specified via the -I option. If multiple libraries are specified, the extracted terminology \
                          information is merged.
                          """
    )
    private List<String> libraries;

    private record CodeSystemNormalizationResult(String url, Boolean hierarchical) {}

    private record CodeSystemKey(String libraryName, String name) {}

    // TODO(moringenj): store name and source location?
    private record Code(String code, String system, boolean hierarchical, Set<SourceLocation> sourceLocations, Set<String> usingLibraries) {}

    @JsonAutoDetect
    private record ConceptInfo(
            String id,
            String name,
            String domain,
            boolean withDescendants,
            Set<SourceLocation> sourceLocations,
            Set<String> usingLibraries
    ) {}

    @Override
    public Integer call() {
        // Prepare a configuration and instantiate the engine.
        var configuration = new Configuration();
        if (databaseOptions != null) {
            configuration = databaseOptions.applyToConfiguration(configuration);
        }
        if (cqlOptions != null) {
            configuration = cqlOptions.applyToConfiguration(configuration);
        }
        // Instantiate CQL engine.
        final var engine = new CQLonOMOPEngine(configuration);

        // Initialize the terminal and result, error,
        // etc. presentation components.
        final Terminal terminal;
        final Theme theme;
        try {
            terminal = TerminalBuilder.builder().build();
            theme = new DefaultTheme();
        } catch (final IOException e) {
            throw new RuntimeException(String.format("Internal error initializing terminal: %s%n", e));
        }
        final var sourcePresenter = new SourcePresenter(terminal, theme, engine.getLibraryManager());
        final var valuePresenter = new de.umg.minai.cqlonomop.terminal.ValuePresenter(terminal, theme);
        final var errorPresenter = new ErrorPresenter(terminal, theme, sourcePresenter, valuePresenter);

        // Load libraries, collect terminology and output results.
        var isSuccess = true;
        try {
            // Load the libraries specified on the commandline with dependencies and collect the dependency-closure
            // for processing.
            final var rootLibraries = new ArrayList<Library>();
            final var allLibraries = new HashMap<String, Library>();
            for (final var library : libraries) {
                final var newLibraries = engine.prepareLibrary(new VersionedIdentifier().withId(library));
                newLibraries.forEach(l -> {
                    final var name = l.getIdentifier().getId();
                    if (name.equals(library)) {
                        rootLibraries.add(l);
                    }
                    if (!allLibraries.containsKey(name)) {
                        allLibraries.put(name, l);
                    }
                });
            }
            // Collect the terminology, possibly using the database to resolve "hierarchical" concept references and
            // adding more information to concepts.
            Collection<ConceptInfo> conceptInfos =
                    engine.getSessionFactory() != null
                            ? engine.withEngineSession(session -> collectTerminology(session,
                            rootLibraries,
                            allLibraries,
                            resolveConcepts))
                            : collectTerminology(null,
                            rootLibraries,
                            allLibraries,
                            resolveConcepts);
            // Output collected concept info as JSON.
            final var objectMapper = new ObjectMapper()
                .enable(SerializationFeature.INDENT_OUTPUT);
            final var sorted = conceptInfos.stream()
                    .sorted(Comparator.comparing(ConceptInfo::id))
                    .toList();
            objectMapper.writeValue(System.out, sorted);
        } catch (final Exception exception) {
            errorPresenter.presentError(exception);
            isSuccess = false;
        }
        terminal.flush();
        return isSuccess ? CommandLine.ExitCode.OK : CommandLine.ExitCode.SOFTWARE;
    }

    private Collection<ConceptInfo> collectTerminology(final CQLonOMOPEngine.EngineSession session,
                                                       final Collection<Library> rootLibraries,
                                                       final Map<String, Library> allLibraries,
                                                       boolean resolveConcepts) {
        if (resolveConcepts && session == null) {
            throw new RuntimeException("Was asked to resolve OMOP concepts but a database connection is not available.");
        }

        final var dependencyGraph = new DependencyGraph();
        dependencyGraph.processLibraries(rootLibraries, allLibraries);
        final var roots = dependencyGraph.roots();
        final var usedCodes = dependencyGraph.usedCodes();
        final var codes = new ArrayList<Code>();
        // For each code, go through all uses of that code and trace the references to that use back to a "root"
        // definition in a "root" library.
        // Each use of the code contributes a source location (that is, the code is defined with CQL terminology
        // operators at that location).
        // Each "root" definition in a "root" library contributes an element to the list of libraries which use the
        // code.
        for (var usedCode : usedCodes.entrySet()) {
            final var code = usedCode.getValue().code();
            final var sourceLocations = new HashSet<SourceLocation>();
            final var usingLibraries = new HashSet<String>();
            for (var codeReference : usedCode.getValue().referencedBy()) {
                final var codeDefinition = codeReference.from();
                if (codeDefinition.sourceLocation() != null) {
                    sourceLocations.add(codeDefinition.sourceLocation());
                }
                final var worklist = new ArrayDeque<>(List.of(codeReference));
                final var seen = new HashSet<Definition>();
                while (!worklist.isEmpty()) {
                    final var reference = worklist.pop();
                    final var definition = reference.from();
                    if (!seen.contains(definition)) {
                        seen.add(definition);
                        if (roots.contains(definition)) {
                            usingLibraries.add(definition.name().library());
                        } else {
                            worklist.addAll(definition.referencedBy());
                        }
                    }
                }
            }
            codes.add(new Code(code.code(), code.system(), code.hierarchical(), sourceLocations, usingLibraries));
        }

        // If we have a database connection, get the OMOP data provider so that we can perform retrieve operations.
        final var dataProvider = session != null
            ? session.cqlEngine().getEnvironment().getDataProviders().values().stream()
            .filter(provider -> provider instanceof OMOPDataProvider)
            .findFirst().orElseThrow()
            : null;

        // If a database connection is available, augment the collected OMOP concept ids with the concept name,
        // domain name and possibly other information. Otherwise, those fields will be empty.
        final var conceptInfos = new HashMap<String, ConceptInfo>();
        for (final var code : codes) {
            final var id = code.code();
            final var iterator = ((dataProvider != null) && (code.system() != null))
                ? fetchConcepts(dataProvider, List.of(code), resolveConcepts).iterator()
                : null;
            // For custom concepts, the lookup will produce no results. Use the concept as-is in that case.
            if (iterator != null && iterator.hasNext()) {
                while (iterator.hasNext()) {
                    final var concept = iterator.next();
                    final var idInteger = (Integer) dataProvider.resolvePath(concept, "conceptId");
                    final var idString = String.valueOf(idInteger);
                    if (!conceptInfos.containsKey(idString)) {
                        final var domain = dataProvider.resolvePath(concept, "domain");
                        final var name = (String) dataProvider.resolvePath(concept, "conceptName");
                        final var domainName = (String) dataProvider.resolvePath(domain, "domainName");
                        conceptInfos.put(idString, new ConceptInfo(idString,
                                name,
                                domainName,
                                resolveConcepts ? false : code.hierarchical(),
                                code.sourceLocations(),
                                code.usingLibraries()));
                    }
                }
                assert(conceptInfos.containsKey(id));
            } else {
                conceptInfos.put(id, new ConceptInfo(id,
                        null,
                        null,
                        code.hierarchical(),
                        code.sourceLocations(),
                        code.usingLibraries()));
            }
        }
        return conceptInfos.values();
    }

    private Iterable<Object> fetchConcepts(final DataProvider dataProvider, final Collection<Code> codes, boolean resolve) {
        final var queryCodes = codes.stream()
            .map(code -> new org.opencds.cqf.cql.engine.runtime.Code()
                 .withCode(code.code())
                 .withSystem(code.system() + (resolve && code.hierarchical() ? "?hierarchical" : "")))
            .collect(Collectors.toList());
        return dataProvider.retrieve(null,
                null,
                null,
                "Concept",
                null,
                "concept",
                queryCodes,
                null,
                null,
                null,
                null,
                null);
    }

}
