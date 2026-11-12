package de.umg.minai.cqlonomop.terminology.model;

public class CodeSystemDefinition extends Definition {

    private final String url;

    public CodeSystemDefinition(final SourceLocation sourceLocation,
                                final String library,
                                final String name,
                                final String url) {
        super(sourceLocation, library, name);
        this.url = url;
    }

    public String url() {
        return this.url;
    }

}
