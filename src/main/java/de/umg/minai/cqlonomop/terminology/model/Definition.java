package de.umg.minai.cqlonomop.terminology.model;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;

public class Definition extends Referencable {

    private final SourceLocation sourceLocation;

    private final QualifiedName name;

    private final List<Reference> references = new ArrayList<>();

    public Definition(final SourceLocation sourceLocation, final String library, final String name) {
        this.sourceLocation = sourceLocation;
        this.name = new QualifiedName(library, name);
    }

    public SourceLocation sourceLocation() {
        return this.sourceLocation;
    }


    public QualifiedName name() {
        return this.name;
    }

    public Collection<Reference> references() {
        return this.references;
    }

    public void addReference(final Reference reference) {
        this.references.add(reference);
    }

    @Override
    public int hashCode() {
        return Objects.hash(this.name);
    }

    @Override
    public boolean equals(Object obj) {
        return (obj instanceof Definition other)
                && Objects.equals(this.name, other.name);
    }

    @Override
    public String toString() {
        return "Definition[" + "name=" + name + ']';
    }

}
