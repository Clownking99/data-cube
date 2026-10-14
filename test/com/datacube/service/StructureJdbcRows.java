package com.datacube.service;

import java.util.*;

/** Independently authored JDBC result columns, never a production encoder or a real catalog. */
public final class StructureJdbcRows {
    private StructureJdbcRows(){}
    public static long id(String object){return Integer.toUnsignedLong(object.hashCode())+1;}
    public static Map<String,Object> header(String object){var row=base("OBJECT",object);row.put("name",object);return row;}
    private static Map<String,Object> base(String kind,String object) {
        var row=new HashMap<String,Object>();row.put("row_kind",kind);row.put("object_token",Long.toString(id(object)));row.put("object_kind","TABLE");return row;
    }
    public static Map<String,Object> column(String object,String name,int ordinal) {
        var row=base("COLUMN",object);row.put("name",name);row.put("ordinal",ordinal);row.put("type_name","numeric");row.put("type_schema","pg_catalog");
        row.put("type_visibility","VISIBLE");row.put("type_category","BUILTIN");row.put("type_precision",18);row.put("type_scale",2);row.put("precision_radix",10);
        row.put("length_unit","UNKNOWN");row.put("nullable","FALSE");return row;
    }
    public static Map<String,Object> key(String object,String token,String name,String kind,int arity,int position,String source,String target,String targetColumn) {
        var row=base("KEY_MEMBER",object);row.put("constraint_token",token);row.put("constraint_name",name);row.put("key_kind",kind);row.put("arity",arity);row.put("ordinal",position);row.put("name",source);
        row.put("validation","VALIDATED");row.put("enforcement","UNKNOWN");row.put("deferrable","FALSE");row.put("deferred","FALSE");row.put("target_visibility",target==null?"NONE":"VISIBLE");
        if(target!=null){row.put("target_schema","s");row.put("target_name",target);row.put("target_token",Long.toString(id(target)));row.put("target_column",targetColumn);}return row;
    }
    public static List<Map<String,Object>> simple(String object) {
        return new ArrayList<>(List.of(header(object),column(object,"zId",1),column(object,"aId",3),
                key(object,"key-token-1","key","PK",2,1,"zId",null,null),key(object,"key-token-1","key","PK",2,2,"aId",null,null)));
    }
}
