package com.datacube.spi.model;

/** Incremental catalog facts only. Private database tokens never belong in a model payload. */
public record AgentStructureRow(Kind kind,String objectToken,String objectKind,String name,Integer ordinal,
        String typeName,String typeSchema,String typeVisibility,Long length,Integer precision,Integer scale,
        String nullable,String comment,String constraintToken,String constraintName,String keyKind,Integer arity,
        String validation,String enforcement,String deferrable,String deferred,
        String targetSchema,String targetName,String targetColumn,String targetVisibility,
        String targetToken,String lengthUnit,Integer precisionRadix,String typeCategory) {
    public enum Kind { OBJECT, COLUMN, KEY_MEMBER }
    @Override public String toString(){return "AgentStructureRow[catalog-data]";}
}
