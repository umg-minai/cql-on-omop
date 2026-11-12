package de.umg.minai.cqlonomop.terminology.model;

public record SourceLocation(String library, int startLine, int startColumn, int endLine, int endColumn) {}

