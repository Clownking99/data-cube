package com.datacube.spi.model;

/** Exact visible object plus a private database identity witness, never a model capability. */
public record AgentObjectRow(String schema,String name,TableInfo.Kind kind,long databaseId) {
    @Override public String toString(){return "AgentObjectRow[host-only]";}
}
