package com.datacube.agent.catalog;

import com.datacube.spi.model.DbType;
import java.util.List;

/** Fixed private safety observations only. Never policy, view, expression or function source. */
final class PreviewPreflight {
    private PreviewPreflight(){}
    static List<String> setup(DbType type) {
        return type==DbType.POSTGRESQL?List.of("SET TRANSACTION READ ONLY","SET LOCAL search_path = pg_catalog"):List.of("SET TRANSACTION READ ONLY");
    }
    static String sql(DbType type){return type==DbType.POSTGRESQL?POSTGRES:ORACLE;}
    static final String POSTGRES="""
        SELECT c.oid AS object_id,c.relkind,c.relpersistence,c.relispartition,c.relrowsecurity,c.relforcerowsecurity,
          c.relhasrules,c.reloftype,am.amname,pg_catalog.current_setting('transaction_read_only') AS read_only,
          EXISTS (SELECT 1 FROM pg_catalog.pg_inherits i WHERE i.inhrelid OPERATOR(pg_catalog.=) c.oid OR i.inhparent OPERATOR(pg_catalog.=) c.oid) AS inheritance,
          EXISTS (SELECT 1 FROM pg_catalog.pg_policy p WHERE p.polrelid OPERATOR(pg_catalog.=) c.oid) AS policies,
          EXISTS (
            SELECT 1 FROM pg_catalog.pg_index x
            LEFT JOIN pg_catalog.pg_class ic ON ic.oid OPERATOR(pg_catalog.=) x.indexrelid
            LEFT JOIN pg_catalog.pg_am ia ON ia.oid OPERATOR(pg_catalog.=) ic.relam
            WHERE x.indrelid OPERATOR(pg_catalog.=) c.oid AND (
              x.indexprs IS NOT NULL OR x.indpred IS NOT NULL OR NOT x.indisvalid OR NOT x.indisready OR NOT x.indislive
              OR ia.oid IS NULL OR ia.oid OPERATOR(pg_catalog.<>) 403::pg_catalog.oid OR ia.amname OPERATOR(pg_catalog.<>) 'btree'
              OR EXISTS (
                SELECT 1 FROM pg_catalog.unnest(x.indclass::pg_catalog.oid[]) cl(opclass_id)
                LEFT JOIN pg_catalog.pg_opclass oc ON oc.oid OPERATOR(pg_catalog.=) cl.opclass_id
                LEFT JOIN pg_catalog.pg_namespace ons ON ons.oid OPERATOR(pg_catalog.=) oc.opcnamespace
                WHERE oc.oid IS NULL OR ons.nspname IS NULL OR ons.nspname OPERATOR(pg_catalog.<>) 'pg_catalog'
                  OR oc.opcmethod OPERATOR(pg_catalog.<>) 403::pg_catalog.oid OR NOT oc.opcdefault OR NOT (
                    oc.opcname OPERATOR(pg_catalog.=) 'int2_ops' OR oc.opcname OPERATOR(pg_catalog.=) 'int4_ops'
                    OR oc.opcname OPERATOR(pg_catalog.=) 'int8_ops' OR oc.opcname OPERATOR(pg_catalog.=) 'numeric_ops'
                    OR oc.opcname OPERATOR(pg_catalog.=) 'text_ops' OR oc.opcname OPERATOR(pg_catalog.=) 'date_ops'
                    OR oc.opcname OPERATOR(pg_catalog.=) 'timestamp_ops' OR oc.opcname OPERATOR(pg_catalog.=) 'bool_ops')))) AS unsupported_index,
          a.attnum AS ordinal,a.attgenerated AS generated,a.attname AS column_name,
          v.data_type AS type_name,v.udt_schema AS type_schema,v.domain_name,
          v.character_maximum_length AS type_length,v.numeric_precision AS type_precision,v.numeric_precision_radix AS precision_radix,
          v.numeric_scale AS type_scale,v.datetime_precision,v.is_nullable
        FROM pg_catalog.pg_namespace n JOIN pg_catalog.pg_class c ON c.relnamespace OPERATOR(pg_catalog.=) n.oid
        LEFT JOIN pg_catalog.pg_am am ON am.oid OPERATOR(pg_catalog.=) c.relam
        LEFT JOIN pg_catalog.pg_attribute a ON a.attrelid OPERATOR(pg_catalog.=) c.oid AND a.attnum OPERATOR(pg_catalog.>) 0 AND NOT a.attisdropped
        LEFT JOIN information_schema.columns v ON v.table_schema OPERATOR(pg_catalog.=) n.nspname AND v.table_name OPERATOR(pg_catalog.=) c.relname AND v.ordinal_position OPERATOR(pg_catalog.=) a.attnum
        WHERE n.nspname OPERATOR(pg_catalog.=) ? AND c.relname OPERATOR(pg_catalog.=) ?
        ORDER BY a.attnum LIMIT 514
        """;
    static final String ORACLE="""
        SELECT o.OBJECT_ID AS object_id,USER AS session_user,t.TEMPORARY,t.PARTITIONED,t.NESTED,t.SECONDARY,t.IOT_TYPE,t.CLUSTER_NAME,
          CASE WHEN EXISTS (SELECT 1 FROM SYS.ALL_EXTERNAL_TABLES e WHERE e.OWNER=o.OWNER AND e.TABLE_NAME=o.OBJECT_NAME) THEN 1 ELSE 0 END AS external_table,
          CASE WHEN EXISTS (SELECT 1 FROM SYS.ALL_OBJECT_TABLES e WHERE e.OWNER=o.OWNER AND e.TABLE_NAME=o.OBJECT_NAME) THEN 1 ELSE 0 END AS object_table,
          CASE WHEN EXISTS (SELECT 1 FROM SYS.ALL_POLICIES p WHERE p.OBJECT_OWNER=o.OWNER AND p.OBJECT_NAME=o.OBJECT_NAME) THEN 1 ELSE 0 END AS policies,
          CASE WHEN EXISTS (SELECT 1 FROM SYS.ALL_INDEXES i WHERE i.TABLE_OWNER=o.OWNER AND i.TABLE_NAME=o.OBJECT_NAME AND (i.INDEX_TYPE IS NULL OR i.INDEX_TYPE NOT IN ('NORMAL','NORMAL/REV'))) THEN 1 ELSE 0 END AS unsupported_index,
          c.COLUMN_ID AS ordinal,c.VIRTUAL_COLUMN,c.HIDDEN_COLUMN,c.COLUMN_NAME AS column_name,c.DATA_TYPE AS type_name,c.DATA_TYPE_OWNER AS type_schema,
          c.DATA_LENGTH AS type_length,c.DATA_PRECISION AS type_precision,c.DATA_SCALE AS type_scale,c.NULLABLE AS is_nullable,
          CASE c.DATA_TYPE WHEN 'NUMBER' THEN 10 WHEN 'FLOAT' THEN 2 ELSE NULL END AS precision_radix,
          CASE WHEN c.DATA_TYPE='DATE' THEN 0 WHEN c.DATA_TYPE LIKE 'TIMESTAMP%' THEN c.DATA_SCALE END AS datetime_precision
        FROM SYS.ALL_OBJECTS o JOIN SYS.ALL_TABLES t ON t.OWNER=o.OWNER AND t.TABLE_NAME=o.OBJECT_NAME
        LEFT JOIN SYS.ALL_TAB_COLS c ON c.OWNER=o.OWNER AND c.TABLE_NAME=o.OBJECT_NAME
        WHERE o.OWNER=? AND o.OBJECT_NAME=? AND o.OBJECT_TYPE='TABLE' AND o.SUBOBJECT_NAME IS NULL
        ORDER BY c.INTERNAL_COLUMN_ID FETCH FIRST 514 ROWS ONLY
        """;
}
