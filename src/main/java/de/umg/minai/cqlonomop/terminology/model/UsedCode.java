package de.umg.minai.cqlonomop.terminology.model;

public class UsedCode extends Referencable {

    private final Code code;

    public UsedCode(final Code code) {
        this.code = code;
    }

    public Code code() {
        return this.code;
    }

}
