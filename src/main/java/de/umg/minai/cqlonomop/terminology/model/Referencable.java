package de.umg.minai.cqlonomop.terminology.model;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

public class Referencable {

    private final List<Reference> referencedBy = new ArrayList<>();

    public Collection<Reference> referencedBy() {
        return this.referencedBy;
    }

    public void addReferencedBy(final Reference reference) {
        this.referencedBy.add(reference);
    }

}
