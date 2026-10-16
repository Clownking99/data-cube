package com.datacube.provider.postgres;

/** Permission-gated projection without deparsers, expression text or session changes. */
final class PgAgentStructureSql {
    private PgAgentStructureSql(){}
    static final String NAMES="SELECT t.table_name, t.table_type, c.oid FROM information_schema.tables t "
            +"JOIN pg_catalog.pg_namespace n ON n.nspname OPERATOR(pg_catalog.=) t.table_schema JOIN pg_catalog.pg_class c ON c.relnamespace OPERATOR(pg_catalog.=) n.oid AND c.relname OPERATOR(pg_catalog.=) t.table_name "
            +"WHERE t.table_schema OPERATOR(pg_catalog.=) ? AND (t.table_type OPERATOR(pg_catalog.=) 'BASE TABLE' OR t.table_type OPERATOR(pg_catalog.=) 'VIEW') ORDER BY t.table_name, t.table_type, c.oid";
    static final String SQL="""
        WITH obj AS (
          SELECT t.table_schema AS schema_name,t.table_name AS object_name,c.oid AS object_oid,
                 c.oid::pg_catalog.text AS object_token,CASE WHEN t.table_type OPERATOR(pg_catalog.=) 'VIEW' THEN 'VIEW' ELSE 'TABLE' END AS object_kind
          FROM information_schema.tables t JOIN pg_catalog.pg_namespace n ON n.nspname OPERATOR(pg_catalog.=) t.table_schema
          JOIN pg_catalog.pg_class c ON c.relnamespace OPERATOR(pg_catalog.=) n.oid AND c.relname OPERATOR(pg_catalog.=) t.table_name
          WHERE t.table_schema OPERATOR(pg_catalog.=) ? AND t.table_name OPERATOR(pg_catalog.=) ? AND (t.table_type OPERATOR(pg_catalog.=) 'BASE TABLE' OR t.table_type OPERATOR(pg_catalog.=) 'VIEW')
        ), cols AS (
          SELECT c.table_schema,c.table_name,c.column_name,c.ordinal_position,c.data_type,c.udt_schema,c.udt_name,c.domain_schema,c.domain_name,
                 c.character_maximum_length,c.numeric_precision,c.numeric_precision_radix,c.numeric_scale,c.datetime_precision,c.is_nullable,o.object_oid,o.object_token,o.object_kind
          FROM information_schema.columns c JOIN obj o ON c.table_schema OPERATOR(pg_catalog.=) o.schema_name AND c.table_name OPERATOR(pg_catalog.=) o.object_name
        ), facts AS (
          SELECT 0 AS section,'OBJECT'::pg_catalog.text AS row_kind,o.object_token,o.object_kind,o.object_name::pg_catalog.text AS name,
            NULL::pg_catalog.int4 AS ordinal,NULL::pg_catalog.text AS type_name,NULL::pg_catalog.text AS type_schema,NULL::pg_catalog.text AS type_visibility,
            NULL::pg_catalog.int8 AS type_length,NULL::pg_catalog.int4 AS type_precision,NULL::pg_catalog.int4 AS type_scale,NULL::pg_catalog.text AS nullable,NULL::pg_catalog.text AS comment_text,
            NULL::pg_catalog.text AS constraint_token,NULL::pg_catalog.text AS constraint_name,NULL::pg_catalog.text AS key_kind,NULL::pg_catalog.int4 AS arity,
            NULL::pg_catalog.text AS validation,NULL::pg_catalog.text AS enforcement,NULL::pg_catalog.text AS deferrable,NULL::pg_catalog.text AS deferred,
            NULL::pg_catalog.text AS target_schema,NULL::pg_catalog.text AS target_name,NULL::pg_catalog.text AS target_column,NULL::pg_catalog.text AS target_visibility,
            NULL::pg_catalog.text AS target_token,NULL::pg_catalog.text AS length_unit,NULL::pg_catalog.int4 AS precision_radix,NULL::pg_catalog.text AS type_category,NULL::pg_catalog.int4 AS datetime_precision FROM obj o
          UNION ALL
          SELECT 1,'COLUMN',c.object_token,c.object_kind,c.column_name,c.ordinal_position,
            CASE WHEN c.domain_schema IS NOT NULL THEN CASE WHEN c.domain_schema OPERATOR(pg_catalog.=) c.table_schema THEN c.domain_name::pg_catalog.text END
                 WHEN c.udt_schema OPERATOR(pg_catalog.=) 'pg_catalog' OR c.udt_schema OPERATOR(pg_catalog.=) c.table_schema THEN CASE WHEN c.data_type OPERATOR(pg_catalog.=) 'ARRAY' OR c.udt_schema OPERATOR(pg_catalog.=) c.table_schema THEN c.udt_name::pg_catalog.text ELSE c.data_type::pg_catalog.text END END,
            CASE WHEN c.domain_schema OPERATOR(pg_catalog.=) c.table_schema THEN c.domain_schema::pg_catalog.text WHEN c.domain_schema IS NULL AND (c.udt_schema OPERATOR(pg_catalog.=) 'pg_catalog' OR c.udt_schema OPERATOR(pg_catalog.=) c.table_schema) THEN c.udt_schema::pg_catalog.text END,
            CASE WHEN c.domain_schema OPERATOR(pg_catalog.=) c.table_schema OR (c.domain_schema IS NULL AND (c.udt_schema OPERATOR(pg_catalog.=) 'pg_catalog' OR c.udt_schema OPERATOR(pg_catalog.=) c.table_schema)) THEN 'VISIBLE' ELSE 'REDACTED' END,
            c.character_maximum_length,c.numeric_precision,c.numeric_scale,
            CASE WHEN c.is_nullable OPERATOR(pg_catalog.=) 'YES' THEN 'TRUE' WHEN c.is_nullable OPERATOR(pg_catalog.=) 'NO' THEN 'FALSE' ELSE 'UNKNOWN' END,
            pg_catalog.substr(d.description,1,4097),NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL,
            NULL,CASE WHEN c.character_maximum_length IS NULL THEN 'UNKNOWN' WHEN c.data_type OPERATOR(pg_catalog.=) 'bit' OR c.data_type OPERATOR(pg_catalog.=) 'bit varying' THEN 'BITS' ELSE 'CHARACTERS' END,c.numeric_precision_radix,
            CASE WHEN c.domain_name IS NOT NULL THEN 'DOMAIN' WHEN c.data_type OPERATOR(pg_catalog.=) 'ARRAY' THEN 'ARRAY' WHEN c.udt_schema OPERATOR(pg_catalog.=) 'pg_catalog' THEN 'BUILTIN' ELSE 'USER_DEFINED' END,c.datetime_precision
          FROM cols c LEFT JOIN pg_catalog.pg_description d ON d.objoid OPERATOR(pg_catalog.=) c.object_oid AND d.objsubid OPERATOR(pg_catalog.=) c.ordinal_position AND d.classoid OPERATOR(pg_catalog.=) 'pg_catalog.pg_class'::pg_catalog.regclass
          UNION ALL
          SELECT 2,'KEY_MEMBER',o.object_token,o.object_kind,visible.column_name,positions.position,
            NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL,k.oid::pg_catalog.text,k.conname::pg_catalog.text,
            CASE WHEN k.contype OPERATOR(pg_catalog.=) 'p' THEN 'PK' WHEN k.contype OPERATOR(pg_catalog.=) 'u' THEN 'UK' WHEN k.contype OPERATOR(pg_catalog.=) 'f' THEN 'FK' END,
            pg_catalog.array_length(k.conkey,1),CASE WHEN k.convalidated THEN 'VALIDATED' ELSE 'NOT_VALIDATED' END,'UNKNOWN',
            CASE WHEN k.condeferrable THEN 'TRUE' ELSE 'FALSE' END,CASE WHEN k.condeferred THEN 'TRUE' ELSE 'FALSE' END,
            CASE WHEN targetcol.column_name IS NOT NULL THEN targetcol.table_schema::pg_catalog.text END,
            CASE WHEN targetcol.column_name IS NOT NULL THEN targetcol.table_name::pg_catalog.text END,targetcol.column_name::pg_catalog.text,
            CASE WHEN k.contype OPERATOR(pg_catalog.<>) 'f' THEN 'NONE' WHEN targetcol.column_name IS NOT NULL THEN 'VISIBLE' ELSE 'REDACTED' END,
            CASE WHEN targetcol.column_name IS NOT NULL THEN k.confrelid::pg_catalog.text END,NULL,NULL,NULL,NULL
          FROM obj o JOIN pg_catalog.pg_constraint k ON k.conrelid OPERATOR(pg_catalog.=) o.object_oid AND (k.contype OPERATOR(pg_catalog.=) 'p' OR k.contype OPERATOR(pg_catalog.=) 'u' OR k.contype OPERATOR(pg_catalog.=) 'f')
          LEFT JOIN LATERAL pg_catalog.generate_subscripts(k.conkey,1) positions(position) ON true
          LEFT JOIN cols visible ON visible.ordinal_position OPERATOR(pg_catalog.=) k.conkey[positions.position]
          LEFT JOIN pg_catalog.pg_class target ON target.oid OPERATOR(pg_catalog.=) k.confrelid
          LEFT JOIN pg_catalog.pg_namespace tn ON tn.oid OPERATOR(pg_catalog.=) target.relnamespace AND tn.nspname OPERATOR(pg_catalog.=) o.schema_name
          LEFT JOIN information_schema.columns targetcol ON targetcol.table_schema OPERATOR(pg_catalog.=) tn.nspname AND targetcol.table_name OPERATOR(pg_catalog.=) target.relname AND targetcol.ordinal_position OPERATOR(pg_catalog.=) k.confkey[positions.position]
        ) SELECT row_kind,object_token,object_kind,name,ordinal,type_name,type_schema,type_visibility,type_length,type_precision,type_scale,
          nullable,comment_text,constraint_token,constraint_name,key_kind,arity,validation,enforcement,deferrable,deferred,
          target_schema,target_name,target_column,target_visibility,target_token,length_unit,precision_radix,type_category,datetime_precision FROM facts ORDER BY section,constraint_token,ordinal
        """;
}
